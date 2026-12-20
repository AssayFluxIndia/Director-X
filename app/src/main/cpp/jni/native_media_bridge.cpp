#include <jni.h>
#include <atomic>
#include <algorithm>
#include <cstring>
#include <cerrno>
#include <cstdint>
#include <cstdio>
#include <utility>
#include <sys/types.h>
#include <memory>
#include <mutex>
#include <string>
#include <unordered_map>
#include <vector>
#include <unistd.h>
#ifndef DIRECTORX_FFMPEG_AVAILABLE
#define DIRECTORX_FFMPEG_AVAILABLE 0
#endif
#if DIRECTORX_FFMPEG_AVAILABLE
#include <sys/stat.h>
extern "C" {
#include <libavcodec/avcodec.h>
#include <libavfilter/avfilter.h>
#include <libavformat/avformat.h>
#include <libavformat/avio.h>
#include <libavutil/error.h>
#include <libavutil/channel_layout.h>
#include <libavutil/samplefmt.h>
#include <libswresample/swresample.h>
#include <libswscale/swscale.h>
}
#endif

namespace {
struct JobState { std::atomic<bool> cancelled{false}; };
std::mutex g_jobs_mutex;
std::unordered_map<jlong, std::shared_ptr<JobState>> g_jobs;
std::atomic<jlong> g_next_job_id{1};

void throwIllegalArgument(JNIEnv* env, const char* message) {
    jclass cls = env->FindClass("java/lang/IllegalArgumentException");
    if (cls != nullptr) env->ThrowNew(cls, message);
}
std::shared_ptr<JobState> findJob(JNIEnv* env, jlong id) {
    std::lock_guard<std::mutex> lock(g_jobs_mutex);
    const auto it = g_jobs.find(id);
    if (it == g_jobs.end()) {
        throwIllegalArgument(env, "Unknown native media job");
        return {};
    }
    return it->second;
}
#if DIRECTORX_FFMPEG_AVAILABLE
int interruptJob(void* opaque) {
    const auto* state = static_cast<JobState*>(opaque);
    return state != nullptr && state->cancelled.load(std::memory_order_acquire) ? 1 : 0;
}
std::string failureResult(int code) {
    return "{\"success\":false,\"errorCode\":" + std::to_string(code) + "}";
}
std::string probeResult(AVFormatContext* format) {
    const int vi = av_find_best_stream(format, AVMEDIA_TYPE_VIDEO, -1, -1, nullptr, 0);
    const int ai = av_find_best_stream(format, AVMEDIA_TYPE_AUDIO, -1, -1, nullptr, 0);
    int width = 0, height = 0;
    if (vi >= 0) {
        const AVCodecParameters* p = format->streams[vi]->codecpar;
        width = p->width;
        height = p->height;
    }
    const int64_t duration = format->duration == AV_NOPTS_VALUE ? -1 :
        av_rescale_q(format->duration, AV_TIME_BASE_Q, AVRational{1, 1000});
    return "{\"success\":true,\"durationMs\":" + std::to_string(duration) +
        ",\"width\":" + std::to_string(width) + ",\"height\":" + std::to_string(height) +
        ",\"hasVideo\":" + (vi >= 0 ? "true" : "false") +
        ",\"hasAudio\":" + (ai >= 0 ? "true" : "false") + "}";
}
std::string probePath(const std::string& path, const std::shared_ptr<JobState>& job) {
    if (interruptJob(job.get())) return failureResult(AVERROR_EXIT);
    AVFormatContext* format = avformat_alloc_context();
    if (format == nullptr) return failureResult(AVERROR(ENOMEM));
    format->interrupt_callback.callback = interruptJob;
    format->interrupt_callback.opaque = job.get();
    int status = avformat_open_input(&format, path.c_str(), nullptr, nullptr);
    if (status >= 0) status = avformat_find_stream_info(format, nullptr);
    const std::string result = status < 0 ? failureResult(status) : probeResult(format);
    if (format != nullptr) avformat_close_input(&format);
    return result;
}
struct DescriptorIo {
    int fd;
    int64_t length;
    int64_t position;
    JobState* job;
};
int readDescriptor(void* opaque, uint8_t* buffer, int buffer_size) {
    auto* io = static_cast<DescriptorIo*>(opaque);
    if (interruptJob(io->job)) return AVERROR_EXIT;
    if (buffer_size <= 0) return AVERROR(EINVAL);
    ssize_t count;
    do {
        count = pread(io->fd, buffer, static_cast<size_t>(buffer_size),
                      static_cast<off_t>(io->position));
    } while (count < 0 && errno == EINTR && !interruptJob(io->job));
    if (count == 0) return AVERROR_EOF;
    if (count < 0) return (errno == EINTR && interruptJob(io->job)) ? AVERROR_EXIT : AVERROR(errno);
    io->position += count;
    return static_cast<int>(count);
}
int64_t seekDescriptor(void* opaque, int64_t offset, int whence) {
    auto* io = static_cast<DescriptorIo*>(opaque);
    if (interruptJob(io->job)) return AVERROR_EXIT;
    if ((whence & AVSEEK_SIZE) != 0) return io->length;
    const int origin = whence & ~AVSEEK_FORCE;
    int64_t next = 0;
    if (origin == SEEK_SET) next = offset;
    else if (origin == SEEK_CUR) next = io->position + offset;
    else if (origin == SEEK_END) next = io->length + offset;
    else return AVERROR(EINVAL);
    if (next < 0 || next > io->length) return AVERROR(EINVAL);
    io->position = next;
    return next;
}
std::string probeDescriptor(int borrowed_fd, const std::shared_ptr<JobState>& job) {
    if (interruptJob(job.get())) return failureResult(AVERROR_EXIT);
    const int owned_fd = dup(borrowed_fd);
    if (owned_fd < 0) return failureResult(AVERROR(errno));
    struct stat metadata {};
    if (fstat(owned_fd, &metadata) != 0 || !S_ISREG(metadata.st_mode)) {
        close(owned_fd);
        return failureResult(AVERROR(ESPIPE));
    }
    DescriptorIo io{owned_fd, static_cast<int64_t>(metadata.st_size), 0, job.get()};
    constexpr int kBufferSize = 32 * 1024;
    auto* buffer = static_cast<unsigned char*>(av_malloc(kBufferSize));
    if (buffer == nullptr) {
        close(owned_fd);
        return failureResult(AVERROR(ENOMEM));
    }
    AVIOContext* avio = avio_alloc_context(buffer, kBufferSize, 0, &io,
                                           readDescriptor, nullptr, seekDescriptor);
    if (avio == nullptr) {
        av_free(buffer);
        close(owned_fd);
        return failureResult(AVERROR(ENOMEM));
    }
    AVFormatContext* format = avformat_alloc_context();
    if (format == nullptr) {
        avio_context_free(&avio);
        close(owned_fd);
        return failureResult(AVERROR(ENOMEM));
    }
    format->pb = avio;
    format->flags |= AVFMT_FLAG_CUSTOM_IO;
    format->interrupt_callback.callback = interruptJob;
    format->interrupt_callback.opaque = job.get();
    int status = avformat_open_input(&format, nullptr, nullptr, nullptr);
    if (status >= 0) status = avformat_find_stream_info(format, nullptr);
    const std::string result = status < 0 ? failureResult(status) : probeResult(format);
    if (format != nullptr) avformat_close_input(&format);
    avio_context_free(&avio);
    close(owned_fd);
    return result;
}
int streamCopyTrim(const std::string& input_path, const std::string& output_path,
                   int64_t start_ms, int64_t end_ms,
                   const std::shared_ptr<JobState>& job) {
    if (start_ms < 0 || end_ms <= start_ms) return AVERROR(EINVAL);
    AVFormatContext* input = avformat_alloc_context();
    AVFormatContext* output = nullptr;
    AVPacket* packet = nullptr;
    std::vector<int> stream_map;
    bool seek_succeeded = false;
    uint64_t packets_written = 0;
    if (input == nullptr) return AVERROR(ENOMEM);
    input->interrupt_callback.callback = interruptJob;
    input->interrupt_callback.opaque = job.get();
    int status = avformat_open_input(&input, input_path.c_str(), nullptr, nullptr);
    if (status < 0) goto cleanup;
    status = avformat_find_stream_info(input, nullptr);
    if (status < 0) goto cleanup;
    status = avformat_alloc_output_context2(&output, nullptr, nullptr, output_path.c_str());
    if (status < 0 || output == nullptr) {
        if (status >= 0) status = AVERROR(EINVAL);
        goto cleanup;
    }
    output->avoid_negative_ts = AVFMT_AVOID_NEG_TS_MAKE_ZERO;
    output->interrupt_callback.callback = interruptJob;
    output->interrupt_callback.opaque = job.get();
    stream_map.assign(input->nb_streams, -1);
    for (unsigned int i = 0; i < input->nb_streams; ++i) {
        AVStream* in_stream = input->streams[i];
        if (in_stream->codecpar->codec_type == AVMEDIA_TYPE_ATTACHMENT ||
            in_stream->codecpar->codec_type == AVMEDIA_TYPE_DATA) continue;
        AVStream* out_stream = avformat_new_stream(output, nullptr);
        if (out_stream == nullptr) { status = AVERROR(ENOMEM); goto cleanup; }
        status = avcodec_parameters_copy(out_stream->codecpar, in_stream->codecpar);
        if (status < 0) goto cleanup;
        out_stream->codecpar->codec_tag = 0;
        out_stream->time_base = in_stream->time_base;
        stream_map[i] = out_stream->index;
    }
    if (!(output->oformat->flags & AVFMT_NOFILE)) {
        status = avio_open(&output->pb, output_path.c_str(), AVIO_FLAG_WRITE);
        if (status < 0) goto cleanup;
    }
    av_dict_copy(&output->metadata, input->metadata, 0);
    status = avformat_write_header(output, nullptr);
    if (status < 0) goto cleanup;
    {
        const int64_t input_origin = input->start_time == AV_NOPTS_VALUE ? 0 : input->start_time;
        const int64_t relative_start = av_rescale_q(start_ms, AVRational{1, 1000}, AV_TIME_BASE_Q);
        const int64_t seek_ts = input_origin + relative_start;
        status = avformat_seek_file(input, -1, INT64_MIN, seek_ts, seek_ts, AVSEEK_FLAG_BACKWARD);
        if (status < 0) {
            // Some non-indexed formats cannot seek. Restart from the beginning and
            // discard packets before the requested range instead of failing silently.
            avformat_flush(input);
            status = 0;
        } else {
            seek_succeeded = true;
            avformat_flush(input);
        }
    }
    packet = av_packet_alloc();
    if (packet == nullptr) { status = AVERROR(ENOMEM); goto cleanup; }
    while (!interruptJob(job.get())) {
        status = av_read_frame(input, packet);
        if (status == AVERROR_EOF) { status = 0; break; }
        if (status < 0) break;
        const int source_index = packet->stream_index;
        if (source_index < 0 || static_cast<unsigned int>(source_index) >= input->nb_streams ||
            stream_map[source_index] < 0) {
            av_packet_unref(packet);
            continue;
        }
        AVStream* in_stream = input->streams[source_index];
        AVStream* out_stream = output->streams[stream_map[source_index]];
        const int64_t timestamp = packet->dts != AV_NOPTS_VALUE ? packet->dts : packet->pts;
        const int64_t stream_origin = in_stream->start_time != AV_NOPTS_VALUE
            ? in_stream->start_time
            : av_rescale_q(input->start_time == AV_NOPTS_VALUE ? 0 : input->start_time,
                           AV_TIME_BASE_Q, in_stream->time_base);
        const int64_t start_ts = stream_origin +
            av_rescale_q(start_ms, AVRational{1, 1000}, in_stream->time_base);
        const int64_t end_ts = stream_origin +
            av_rescale_q(end_ms, AVRational{1, 1000}, in_stream->time_base);
        if (timestamp != AV_NOPTS_VALUE && timestamp >= end_ts) {
            av_packet_unref(packet);
            continue;
        }
        // Preserve the preceding video keyframe when seeking backward. It gives
        // stream-copy outputs a decodable GOP boundary, matching FFmpeg's -c copy
        // trim behavior; audio packets before the requested in-point are dropped.
        const bool video_preroll = seek_succeeded &&
                                   in_stream->codecpar->codec_type == AVMEDIA_TYPE_VIDEO &&
                                   timestamp != AV_NOPTS_VALUE && timestamp < start_ts;
        if (timestamp != AV_NOPTS_VALUE && timestamp < start_ts && !video_preroll) {
            av_packet_unref(packet);
            continue;
        }
        packet->stream_index = out_stream->index;
        packet->pos = -1;
        if (packet->pts != AV_NOPTS_VALUE) packet->pts -= start_ts;
        if (packet->dts != AV_NOPTS_VALUE) packet->dts -= start_ts;
        av_packet_rescale_ts(packet, in_stream->time_base, out_stream->time_base);
        status = av_interleaved_write_frame(output, packet);
        av_packet_unref(packet);
        if (status < 0) break;
        ++packets_written;
    }
    if (interruptJob(job.get())) status = AVERROR_EXIT;
    if (status >= 0 && packets_written == 0) status = AVERROR_INVALIDDATA;
    if (status >= 0) status = av_write_trailer(output);
cleanup:
    if (packet != nullptr) av_packet_free(&packet);
    if (output != nullptr && output->oformat != nullptr && !(output->oformat->flags & AVFMT_NOFILE) && output->pb != nullptr)
        avio_closep(&output->pb);
    if (output != nullptr) avformat_free_context(output);
    if (input != nullptr) avformat_close_input(&input);
    if (status < 0) std::remove(output_path.c_str());
    return status;
}


int extractSubtitleTrack(const std::string& input_path, const std::string& output_path,
                         int stream_index, const std::shared_ptr<JobState>& job) {
    AVFormatContext* input = nullptr;
    AVFormatContext* output = nullptr;
    AVPacket* packet = nullptr;
    int status = avformat_open_input(&input, input_path.c_str(), nullptr, nullptr);
    if (status < 0) return status;
    input->interrupt_callback.callback = interruptJob;
    input->interrupt_callback.opaque = job.get();
    status = avformat_find_stream_info(input, nullptr);
    if (status < 0) goto cleanup_subtitle;
    if (stream_index < 0) {
        stream_index = av_find_best_stream(input, AVMEDIA_TYPE_SUBTITLE, -1, -1, nullptr, 0);
    }
    if (stream_index < 0 || static_cast<unsigned int>(stream_index) >= input->nb_streams ||
        input->streams[stream_index]->codecpar->codec_type != AVMEDIA_TYPE_SUBTITLE) {
        status = AVERROR_STREAM_NOT_FOUND;
        goto cleanup_subtitle;
    }
    status = avformat_alloc_output_context2(&output, nullptr, nullptr, output_path.c_str());
    if (status < 0 || output == nullptr) {
        if (status >= 0) status = AVERROR(EINVAL);
        goto cleanup_subtitle;
    }
    {
        AVStream* out_stream = avformat_new_stream(output, nullptr);
        if (out_stream == nullptr) { status = AVERROR(ENOMEM); goto cleanup_subtitle; }
        status = avcodec_parameters_copy(out_stream->codecpar, input->streams[stream_index]->codecpar);
        if (status < 0) goto cleanup_subtitle;
        out_stream->codecpar->codec_tag = 0;
        out_stream->time_base = input->streams[stream_index]->time_base;
    }
    av_dict_copy(&output->metadata, input->metadata, 0);
    if (!(output->oformat->flags & AVFMT_NOFILE)) {
        status = avio_open(&output->pb, output_path.c_str(), AVIO_FLAG_WRITE);
        if (status < 0) goto cleanup_subtitle;
    }
    status = avformat_write_header(output, nullptr);
    if (status < 0) goto cleanup_subtitle;
    packet = av_packet_alloc();
    if (packet == nullptr) { status = AVERROR(ENOMEM); goto cleanup_subtitle; }
    {
        uint64_t written = 0;
        while (!interruptJob(job.get())) {
            status = av_read_frame(input, packet);
            if (status == AVERROR_EOF) { status = 0; break; }
            if (status < 0) break;
            if (packet->stream_index != stream_index) {
                av_packet_unref(packet);
                continue;
            }
            av_packet_rescale_ts(packet, input->streams[stream_index]->time_base,
                                 output->streams[0]->time_base);
            packet->stream_index = 0;
            packet->pos = -1;
            status = av_interleaved_write_frame(output, packet);
            av_packet_unref(packet);
            if (status < 0) break;
            ++written;
        }
        if (interruptJob(job.get())) status = AVERROR_EXIT;
        if (status >= 0 && written == 0) status = AVERROR_INVALIDDATA;
    }
    if (status >= 0) status = av_write_trailer(output);
cleanup_subtitle:
    if (packet != nullptr) av_packet_free(&packet);
    if (output != nullptr && output->oformat != nullptr &&
        !(output->oformat->flags & AVFMT_NOFILE) && output->pb != nullptr) avio_closep(&output->pb);
    if (output != nullptr) avformat_free_context(output);
    if (input != nullptr) avformat_close_input(&input);
    if (status < 0) std::remove(output_path.c_str());
    return status;
}


bool compatibleStream(const AVCodecParameters* a, const AVCodecParameters* b) {
    if (a->codec_type != b->codec_type || a->codec_id != b->codec_id ||
        a->profile != b->profile || a->level != b->level ||
        a->format != b->format || a->width != b->width || a->height != b->height ||
        a->sample_rate != b->sample_rate || a->bits_per_raw_sample != b->bits_per_raw_sample ||
        a->extradata_size != b->extradata_size) return false;
    if (a->codec_type == AVMEDIA_TYPE_AUDIO &&
        av_channel_layout_compare(&a->ch_layout, &b->ch_layout) != 0) return false;
    if (a->extradata_size > 0 &&
        std::memcmp(a->extradata, b->extradata, static_cast<size_t>(a->extradata_size)) != 0) return false;
    return true;
}
int concatenateInputs(const std::vector<std::string>& input_paths, const std::string& output_path,
                      const std::shared_ptr<JobState>& job) {
    if (input_paths.size() < 2) return AVERROR(EINVAL);
    AVFormatContext* output = nullptr;
    AVPacket* packet = av_packet_alloc();
    if (packet == nullptr) return AVERROR(ENOMEM);
    int status = 0;
    int stream_count = -1;
    std::vector<int> stream_map;
    int64_t global_offset_us = 0;
    uint64_t packets_written = 0;
    for (const std::string& path : input_paths) {
        if (interruptJob(job.get())) { status = AVERROR_EXIT; break; }
        AVFormatContext* input = avformat_alloc_context();
        if (input == nullptr) { status = AVERROR(ENOMEM); break; }
        input->interrupt_callback.callback = interruptJob;
        input->interrupt_callback.opaque = job.get();
        status = avformat_open_input(&input, path.c_str(), nullptr, nullptr);
        if (status >= 0) status = avformat_find_stream_info(input, nullptr);
        if (status < 0) {
            if (input != nullptr) avformat_close_input(&input);
            break;
        }
        if (stream_count < 0) {
            stream_count = static_cast<int>(input->nb_streams);
            status = avformat_alloc_output_context2(&output, nullptr, nullptr, output_path.c_str());
            if (status < 0 || output == nullptr) {
                if (status >= 0) status = AVERROR(EINVAL);
                avformat_close_input(&input);
                break;
            }
            stream_map.assign(input->nb_streams, -1);
            for (unsigned int i = 0; i < input->nb_streams; ++i) {
                AVStream* in_stream = input->streams[i];
                if (in_stream->codecpar->codec_type != AVMEDIA_TYPE_VIDEO &&
                    in_stream->codecpar->codec_type != AVMEDIA_TYPE_AUDIO &&
                    in_stream->codecpar->codec_type != AVMEDIA_TYPE_SUBTITLE) continue;
                AVStream* out_stream = avformat_new_stream(output, nullptr);
                if (out_stream == nullptr) { status = AVERROR(ENOMEM); break; }
                status = avcodec_parameters_copy(out_stream->codecpar, in_stream->codecpar);
                if (status < 0) break;
                out_stream->codecpar->codec_tag = 0;
                out_stream->time_base = in_stream->time_base;
                stream_map[i] = out_stream->index;
            }
            if (status >= 0 && !(output->oformat->flags & AVFMT_NOFILE))
                status = avio_open(&output->pb, output_path.c_str(), AVIO_FLAG_WRITE);
            if (status >= 0) status = avformat_write_header(output, nullptr);
        } else {
            if (static_cast<int>(input->nb_streams) != stream_count) status = AVERROR_INVALIDDATA;
            for (int i = 0; status >= 0 && i < stream_count; ++i) {
                if (stream_map[static_cast<size_t>(i)] < 0) continue;
                if (!compatibleStream(input->streams[i]->codecpar,
                                      output->streams[stream_map[static_cast<size_t>(i)]]->codecpar))
                    status = AVERROR_INVALIDDATA;
            }
        }
        if (status >= 0) {
            int64_t input_origin_us = input->start_time == AV_NOPTS_VALUE ? 0 : input->start_time;
            int64_t file_duration_us = input->duration == AV_NOPTS_VALUE ? 0 : input->duration;
            while (!interruptJob(job.get())) {
                status = av_read_frame(input, packet);
                if (status == AVERROR_EOF) { status = 0; break; }
                if (status < 0) break;
                const int index = packet->stream_index;
                if (index < 0 || static_cast<size_t>(index) >= stream_map.size() ||
                    stream_map[static_cast<size_t>(index)] < 0) {
                    av_packet_unref(packet);
                    continue;
                }
                AVStream* in_stream = input->streams[index];
                AVStream* out_stream = output->streams[stream_map[static_cast<size_t>(index)]];
                const int64_t stream_origin = in_stream->start_time == AV_NOPTS_VALUE ? 0 : in_stream->start_time;
                if (packet->pts != AV_NOPTS_VALUE) {
                    const int64_t pts_us = av_rescale_q(packet->pts - stream_origin, in_stream->time_base, AV_TIME_BASE_Q) + global_offset_us;
                    packet->pts = av_rescale_q(pts_us, AV_TIME_BASE_Q, out_stream->time_base);
                }
                if (packet->dts != AV_NOPTS_VALUE) {
                    const int64_t dts_us = av_rescale_q(packet->dts - stream_origin, in_stream->time_base, AV_TIME_BASE_Q) + global_offset_us;
                    packet->dts = av_rescale_q(dts_us, AV_TIME_BASE_Q, out_stream->time_base);
                }
                if (packet->duration > 0) {
                    const int64_t duration_us = av_rescale_q(packet->duration, in_stream->time_base, AV_TIME_BASE_Q);
                    packet->duration = av_rescale_q(duration_us, AV_TIME_BASE_Q, out_stream->time_base);
                }
                packet->stream_index = out_stream->index;
                packet->pos = -1;
                status = av_interleaved_write_frame(output, packet);
                av_packet_unref(packet);
                if (status < 0) break;
                ++packets_written;
            }
            if (interruptJob(job.get())) status = AVERROR_EXIT;
            if (file_duration_us <= 0) {
                for (unsigned int i = 0; i < input->nb_streams; ++i) {
                    AVStream* stream = input->streams[i];
                    if (stream->duration != AV_NOPTS_VALUE) {
                        const int64_t end_us = av_rescale_q(stream->start_time == AV_NOPTS_VALUE ? stream->duration : stream->start_time + stream->duration,
                                                           stream->time_base, AV_TIME_BASE_Q);
                        file_duration_us = std::max(file_duration_us, end_us - input_origin_us);
                    }
                }
            }
            if (file_duration_us <= 0 && status >= 0) status = AVERROR_INVALIDDATA;
            if (status >= 0) global_offset_us += file_duration_us;
        }
        avformat_close_input(&input);
        if (status < 0) break;
    }
    if (status >= 0 && packets_written == 0) status = AVERROR_INVALIDDATA;
    if (status >= 0 && output != nullptr) status = av_write_trailer(output);
    if (packet != nullptr) av_packet_free(&packet);
    if (output != nullptr && output->oformat != nullptr &&
        !(output->oformat->flags & AVFMT_NOFILE) && output->pb != nullptr) avio_closep(&output->pb);
    if (output != nullptr) avformat_free_context(output);
    if (status < 0) std::remove(output_path.c_str());
    return status;
}


int extractAudioPcm(const std::string& input_path, const std::string& output_path,
                    int sample_rate, int channels, bool raw_pcm,
                    const std::shared_ptr<JobState>& job) {
    if (sample_rate != 0 && (sample_rate < 8000 || sample_rate > 192000)) return AVERROR(EINVAL);
    if (channels != 0 && (channels < 1 || channels > 8)) return AVERROR(EINVAL);
    AVFormatContext* input = nullptr;
    AVFormatContext* output = nullptr;
    AVCodecContext* decoder = nullptr;
    AVCodecContext* encoder = nullptr;
    SwrContext* resampler = nullptr;
    AVPacket* packet = nullptr;
    AVPacket* encoded_packet = nullptr;
    AVFrame* decoded_frame = nullptr;
    AVFrame* converted_frame = nullptr;
    int audio_index = -1;
    input = avformat_alloc_context();
    if (input == nullptr) return AVERROR(ENOMEM);
    input->interrupt_callback.callback = interruptJob;
    input->interrupt_callback.opaque = job.get();
    int status = avformat_open_input(&input, input_path.c_str(), nullptr, nullptr);
    if (status < 0) goto cleanup_audio;
    status = avformat_find_stream_info(input, nullptr);
    if (status < 0) goto cleanup_audio;
    audio_index = av_find_best_stream(input, AVMEDIA_TYPE_AUDIO, -1, -1, nullptr, 0);
    if (audio_index < 0) { status = audio_index; goto cleanup_audio; }
    {
        const AVCodec* codec = avcodec_find_decoder(input->streams[audio_index]->codecpar->codec_id);
        if (codec == nullptr) { status = AVERROR_DECODER_NOT_FOUND; goto cleanup_audio; }
        decoder = avcodec_alloc_context3(codec);
        if (decoder == nullptr) { status = AVERROR(ENOMEM); goto cleanup_audio; }
        status = avcodec_parameters_to_context(decoder, input->streams[audio_index]->codecpar);
        if (status < 0) goto cleanup_audio;
        status = avcodec_open2(decoder, codec, nullptr);
        if (status < 0) goto cleanup_audio;
    }
    {
        const AVCodec* codec = avcodec_find_encoder(AV_CODEC_ID_PCM_S16LE);
        if (codec == nullptr) { status = AVERROR_ENCODER_NOT_FOUND; goto cleanup_audio; }
        encoder = avcodec_alloc_context3(codec);
        if (encoder == nullptr) { status = AVERROR(ENOMEM); goto cleanup_audio; }
        encoder->sample_rate = sample_rate > 0 ? sample_rate : decoder->sample_rate;
        if (encoder->sample_rate < 8000 || encoder->sample_rate > 192000) { status = AVERROR(EINVAL); goto cleanup_audio; }
        encoder->sample_fmt = AV_SAMPLE_FMT_S16;
        encoder->time_base = AVRational{1, encoder->sample_rate};
        if (channels > 0) av_channel_layout_default(&encoder->ch_layout, channels);
        else if (decoder->ch_layout.nb_channels > 0)
            status = av_channel_layout_copy(&encoder->ch_layout, &decoder->ch_layout);
        else {
            av_channel_layout_default(&decoder->ch_layout, 2);
            status = av_channel_layout_copy(&encoder->ch_layout, &decoder->ch_layout);
        }
        if (status < 0) goto cleanup_audio;
        status = avcodec_open2(encoder, codec, nullptr);
        if (status < 0) goto cleanup_audio;
    }
    status = avformat_alloc_output_context2(&output, nullptr, raw_pcm ? "s16le" : nullptr, output_path.c_str());
    if (status < 0 || output == nullptr) {
        if (status >= 0) status = AVERROR(EINVAL);
        goto cleanup_audio;
    }
    output->interrupt_callback.callback = interruptJob;
    output->interrupt_callback.opaque = job.get();
    av_dict_copy(&output->metadata, input->metadata, 0);
    {
        AVStream* out_stream = avformat_new_stream(output, nullptr);
        if (out_stream == nullptr) { status = AVERROR(ENOMEM); goto cleanup_audio; }
        status = avcodec_parameters_from_context(out_stream->codecpar, encoder);
        if (status < 0) goto cleanup_audio;
        out_stream->time_base = encoder->time_base;
    }
    if (!(output->oformat->flags & AVFMT_NOFILE)) {
        status = avio_open(&output->pb, output_path.c_str(), AVIO_FLAG_WRITE);
        if (status < 0) goto cleanup_audio;
    }
    status = avformat_write_header(output, nullptr);
    if (status < 0) goto cleanup_audio;
    status = swr_alloc_set_opts2(&resampler, &encoder->ch_layout, encoder->sample_fmt,
                                 encoder->sample_rate, &decoder->ch_layout,
                                 decoder->sample_fmt, decoder->sample_rate, 0, nullptr);
    if (status < 0 || resampler == nullptr) {
        if (status >= 0) status = AVERROR(ENOMEM);
        goto cleanup_audio;
    }
    status = swr_init(resampler);
    if (status < 0) goto cleanup_audio;
    packet = av_packet_alloc();
    encoded_packet = av_packet_alloc();
    decoded_frame = av_frame_alloc();
    converted_frame = av_frame_alloc();
    if (packet == nullptr || encoded_packet == nullptr || decoded_frame == nullptr || converted_frame == nullptr) {
        status = AVERROR(ENOMEM);
        goto cleanup_audio;
    }
    {
        auto drain_encoder = [&]() -> int {
            while (true) {
                int ret = avcodec_receive_packet(encoder, encoded_packet);
                if (ret == AVERROR(EAGAIN) || ret == AVERROR_EOF) return 0;
                if (ret < 0) return ret;
                av_packet_rescale_ts(encoded_packet, encoder->time_base, output->streams[0]->time_base);
                encoded_packet->stream_index = 0;
                ret = av_interleaved_write_frame(output, encoded_packet);
                av_packet_unref(encoded_packet);
                if (ret < 0) return ret;
            }
        };
        int64_t next_pts = 0;
        auto convert_and_encode = [&](AVFrame* source_frame) -> int {
            const int output_samples = av_rescale_rnd(
                swr_get_delay(resampler, decoder->sample_rate) + source_frame->nb_samples,
                encoder->sample_rate, decoder->sample_rate, AV_ROUND_UP);
            av_frame_unref(converted_frame);
            converted_frame->format = encoder->sample_fmt;
            converted_frame->sample_rate = encoder->sample_rate;
            converted_frame->nb_samples = output_samples;
            int ret = av_channel_layout_copy(&converted_frame->ch_layout, &encoder->ch_layout);
            if (ret < 0) return ret;
            ret = av_frame_get_buffer(converted_frame, 0);
            if (ret < 0) return ret;
            ret = swr_convert(resampler, converted_frame->data, output_samples,
                              const_cast<const uint8_t**>(source_frame->extended_data),
                              source_frame->nb_samples);
            if (ret < 0) return ret;
            converted_frame->nb_samples = ret;
            converted_frame->pts = next_pts;
            next_pts += ret;
            if (ret == 0) return 0;
            ret = avcodec_send_frame(encoder, converted_frame);
            if (ret < 0) return ret;
            return drain_encoder();
        };
        auto drain_decoder = [&]() -> int {
            while (true) {
                int ret = avcodec_receive_frame(decoder, decoded_frame);
                if (ret == AVERROR(EAGAIN) || ret == AVERROR_EOF) return 0;
                if (ret < 0) return ret;
                ret = convert_and_encode(decoded_frame);
                av_frame_unref(decoded_frame);
                if (ret < 0) return ret;
            }
        };
        while (!interruptJob(job.get())) {
            status = av_read_frame(input, packet);
            if (status == AVERROR_EOF) { status = 0; break; }
            if (status < 0) break;
            if (packet->stream_index == audio_index) {
                status = avcodec_send_packet(decoder, packet);
                av_packet_unref(packet);
                if (status >= 0) status = drain_decoder();
                if (status < 0) break;
            } else {
                av_packet_unref(packet);
            }
        }
        if (interruptJob(job.get())) status = AVERROR_EXIT;
        if (status >= 0) {
            status = avcodec_send_packet(decoder, nullptr);
            if (status >= 0 || status == AVERROR_EOF) status = drain_decoder();
        }
        if (status >= 0) {
            while (swr_get_delay(resampler, decoder->sample_rate) > 0) {
                const int pending = swr_get_out_samples(resampler, 0);
                if (pending <= 0) break;
                av_frame_unref(converted_frame);
                converted_frame->format = encoder->sample_fmt;
                converted_frame->sample_rate = encoder->sample_rate;
                converted_frame->nb_samples = pending;
                status = av_channel_layout_copy(&converted_frame->ch_layout, &encoder->ch_layout);
                if (status < 0) break;
                status = av_frame_get_buffer(converted_frame, 0);
                if (status < 0) break;
                const int samples = swr_convert(resampler, converted_frame->data, pending, nullptr, 0);
                if (samples < 0) { status = samples; break; }
                if (samples == 0) break;
                converted_frame->nb_samples = samples;
                converted_frame->pts = next_pts;
                next_pts += samples;
                status = avcodec_send_frame(encoder, converted_frame);
                if (status < 0) break;
                status = drain_encoder();
                if (status < 0) break;
            }
        }
        if (status >= 0) {
            status = avcodec_send_frame(encoder, nullptr);
            if (status >= 0 || status == AVERROR_EOF) status = drain_encoder();
        }
    }
    if (status >= 0) status = av_write_trailer(output);
cleanup_audio:
    if (packet != nullptr) av_packet_free(&packet);
    if (encoded_packet != nullptr) av_packet_free(&encoded_packet);
    if (decoded_frame != nullptr) av_frame_free(&decoded_frame);
    if (converted_frame != nullptr) av_frame_free(&converted_frame);
    if (resampler != nullptr) swr_free(&resampler);
    if (decoder != nullptr) avcodec_free_context(&decoder);
    if (encoder != nullptr) avcodec_free_context(&encoder);
    if (output != nullptr && output->oformat != nullptr &&
        !(output->oformat->flags & AVFMT_NOFILE) && output->pb != nullptr) avio_closep(&output->pb);
    if (output != nullptr) avformat_free_context(output);
    if (input != nullptr) avformat_close_input(&input);
    if (status < 0) std::remove(output_path.c_str());
    return status;
}


int encodePcm16leToM4a(const std::string& input_path, const std::string& output_path,
                    int sample_rate, int channels, int bitrate,
                    const std::shared_ptr<JobState>& job) {
    if (sample_rate < 8000 || sample_rate > 192000) return AVERROR(EINVAL);
    if (channels < 1 || channels > 8) return AVERROR(EINVAL);
    AVFormatContext* input = nullptr;
    AVFormatContext* output = nullptr;
    AVCodecContext* decoder = nullptr;
    AVCodecContext* encoder = nullptr;
    SwrContext* resampler = nullptr;
    AVPacket* packet = nullptr;
    AVPacket* encoded_packet = nullptr;
    AVFrame* decoded_frame = nullptr;
    AVFrame* converted_frame = nullptr;
    AVFrame* chunk_frame = nullptr;
    int audio_index = -1;
    AVDictionary* input_options = nullptr;
    const AVInputFormat* raw_input_format = av_find_input_format("s16le");
    if (raw_input_format == nullptr) return AVERROR_DEMUXER_NOT_FOUND;
    input = avformat_alloc_context();
    if (input == nullptr) return AVERROR(ENOMEM);
    input->interrupt_callback.callback = interruptJob;
    input->interrupt_callback.opaque = job.get();
    av_dict_set_int(&input_options, "sample_rate", sample_rate, 0);
    av_dict_set_int(&input_options, "channels", channels, 0);
    int status = avformat_open_input(&input, input_path.c_str(), raw_input_format, &input_options);
    av_dict_free(&input_options);
    if (status < 0) goto cleanup_pcm_m4a;
    status = avformat_find_stream_info(input, nullptr);
    if (status < 0) goto cleanup_pcm_m4a;
    audio_index = av_find_best_stream(input, AVMEDIA_TYPE_AUDIO, -1, -1, nullptr, 0);
    if (audio_index < 0) { status = audio_index; goto cleanup_pcm_m4a; }
    {
        const AVCodec* codec = avcodec_find_decoder(input->streams[audio_index]->codecpar->codec_id);
        if (codec == nullptr) { status = AVERROR_DECODER_NOT_FOUND; goto cleanup_pcm_m4a; }
        decoder = avcodec_alloc_context3(codec);
        if (decoder == nullptr) { status = AVERROR(ENOMEM); goto cleanup_pcm_m4a; }
        status = avcodec_parameters_to_context(decoder, input->streams[audio_index]->codecpar);
        if (status < 0) goto cleanup_pcm_m4a;
        status = avcodec_open2(decoder, codec, nullptr);
        if (status < 0) goto cleanup_pcm_m4a;
    }
    {
        const AVCodec* codec = avcodec_find_encoder(AV_CODEC_ID_AAC);
        if (codec == nullptr) { status = AVERROR_ENCODER_NOT_FOUND; goto cleanup_pcm_m4a; }
        encoder = avcodec_alloc_context3(codec);
        if (encoder == nullptr) { status = AVERROR(ENOMEM); goto cleanup_pcm_m4a; }
        encoder->sample_rate = sample_rate > 0 ? sample_rate : decoder->sample_rate;
        if (encoder->sample_rate < 8000 || encoder->sample_rate > 192000) { status = AVERROR(EINVAL); goto cleanup_pcm_m4a; }
        // FFmpeg 8+ keeps encoder format capabilities out of AVCodec's public struct.
        // The native AAC encoder used by this runtime accepts planar float PCM.
        encoder->sample_fmt = AV_SAMPLE_FMT_FLTP;
        encoder->bit_rate = bitrate > 0 ? bitrate : 128000;
        encoder->flags |= AV_CODEC_FLAG_GLOBAL_HEADER;
        encoder->time_base = AVRational{1, encoder->sample_rate};
        if (channels > 0) av_channel_layout_default(&encoder->ch_layout, channels);
        else if (decoder->ch_layout.nb_channels > 0)
            status = av_channel_layout_copy(&encoder->ch_layout, &decoder->ch_layout);
        else {
            av_channel_layout_default(&decoder->ch_layout, 2);
            status = av_channel_layout_copy(&encoder->ch_layout, &decoder->ch_layout);
        }
        if (status < 0) goto cleanup_pcm_m4a;
        status = avcodec_open2(encoder, codec, nullptr);
        if (status < 0) goto cleanup_pcm_m4a;
    }
    status = avformat_alloc_output_context2(&output, nullptr, "ipod", output_path.c_str());
    if (status < 0 || output == nullptr) {
        if (status >= 0) status = AVERROR(EINVAL);
        goto cleanup_pcm_m4a;
    }
    output->interrupt_callback.callback = interruptJob;
    output->interrupt_callback.opaque = job.get();

    {
        AVStream* out_stream = avformat_new_stream(output, nullptr);
        if (out_stream == nullptr) { status = AVERROR(ENOMEM); goto cleanup_pcm_m4a; }
        status = avcodec_parameters_from_context(out_stream->codecpar, encoder);
        if (status < 0) goto cleanup_pcm_m4a;
        out_stream->time_base = encoder->time_base;
    }
    if (!(output->oformat->flags & AVFMT_NOFILE)) {
        status = avio_open(&output->pb, output_path.c_str(), AVIO_FLAG_WRITE);
        if (status < 0) goto cleanup_pcm_m4a;
    }
    status = avformat_write_header(output, nullptr);
    if (status < 0) goto cleanup_pcm_m4a;
    status = swr_alloc_set_opts2(&resampler, &encoder->ch_layout, encoder->sample_fmt,
                                 encoder->sample_rate, &decoder->ch_layout,
                                 decoder->sample_fmt, decoder->sample_rate, 0, nullptr);
    if (status < 0 || resampler == nullptr) {
        if (status >= 0) status = AVERROR(ENOMEM);
        goto cleanup_pcm_m4a;
    }
    status = swr_init(resampler);
    if (status < 0) goto cleanup_pcm_m4a;
    packet = av_packet_alloc();
    encoded_packet = av_packet_alloc();
    decoded_frame = av_frame_alloc();
    converted_frame = av_frame_alloc();
    chunk_frame = av_frame_alloc();
    if (packet == nullptr || encoded_packet == nullptr || decoded_frame == nullptr || converted_frame == nullptr || chunk_frame == nullptr) {
        status = AVERROR(ENOMEM);
        goto cleanup_pcm_m4a;
    }
    {
        auto drain_encoder = [&]() -> int {
            while (true) {
                int ret = avcodec_receive_packet(encoder, encoded_packet);
                if (ret == AVERROR(EAGAIN) || ret == AVERROR_EOF) return 0;
                if (ret < 0) return ret;
                av_packet_rescale_ts(encoded_packet, encoder->time_base, output->streams[0]->time_base);
                encoded_packet->stream_index = 0;
                ret = av_interleaved_write_frame(output, encoded_packet);
                av_packet_unref(encoded_packet);
                if (ret < 0) return ret;
            }
        };
        int64_t next_pts = 0;
        auto send_converted = [&](int samples) -> int {
            const int frame_limit = encoder->frame_size > 0 ? encoder->frame_size : samples;
            for (int offset = 0; offset < samples; offset += frame_limit) {
                const int count = std::min(frame_limit, samples - offset);
                av_frame_unref(chunk_frame);
                chunk_frame->format = encoder->sample_fmt;
                chunk_frame->sample_rate = encoder->sample_rate;
                chunk_frame->nb_samples = count;
                int ret = av_channel_layout_copy(&chunk_frame->ch_layout, &encoder->ch_layout);
                if (ret < 0) return ret;
                ret = av_frame_get_buffer(chunk_frame, 0);
                if (ret < 0) return ret;
                ret = av_samples_copy(chunk_frame->extended_data, converted_frame->extended_data,
                                      0, offset, count, encoder->ch_layout.nb_channels,
                                      encoder->sample_fmt);
                if (ret < 0) return ret;
                chunk_frame->pts = next_pts;
                next_pts += count;
                ret = avcodec_send_frame(encoder, chunk_frame);
                if (ret < 0) return ret;
                ret = drain_encoder();
                if (ret < 0) return ret;
            }
            return 0;
        };
        auto convert_and_encode = [&](AVFrame* source_frame) -> int {
            const int output_samples = av_rescale_rnd(
                swr_get_delay(resampler, decoder->sample_rate) + source_frame->nb_samples,
                encoder->sample_rate, decoder->sample_rate, AV_ROUND_UP);
            av_frame_unref(converted_frame);
            converted_frame->format = encoder->sample_fmt;
            converted_frame->sample_rate = encoder->sample_rate;
            converted_frame->nb_samples = output_samples;
            int ret = av_channel_layout_copy(&converted_frame->ch_layout, &encoder->ch_layout);
            if (ret < 0) return ret;
            ret = av_frame_get_buffer(converted_frame, 0);
            if (ret < 0) return ret;
            ret = swr_convert(resampler, converted_frame->data, output_samples,
                              const_cast<const uint8_t**>(source_frame->extended_data),
                              source_frame->nb_samples);
            if (ret < 0) return ret;
            converted_frame->nb_samples = ret;
            if (ret == 0) return 0;
            return send_converted(ret);
        };
        auto drain_decoder = [&]() -> int {
            while (true) {
                int ret = avcodec_receive_frame(decoder, decoded_frame);
                if (ret == AVERROR(EAGAIN) || ret == AVERROR_EOF) return 0;
                if (ret < 0) return ret;
                ret = convert_and_encode(decoded_frame);
                av_frame_unref(decoded_frame);
                if (ret < 0) return ret;
            }
        };
        while (!interruptJob(job.get())) {
            status = av_read_frame(input, packet);
            if (status == AVERROR_EOF) { status = 0; break; }
            if (status < 0) break;
            if (packet->stream_index == audio_index) {
                status = avcodec_send_packet(decoder, packet);
                av_packet_unref(packet);
                if (status >= 0) status = drain_decoder();
                if (status < 0) break;
            } else {
                av_packet_unref(packet);
            }
        }
        if (interruptJob(job.get())) status = AVERROR_EXIT;
        if (status >= 0) {
            status = avcodec_send_packet(decoder, nullptr);
            if (status >= 0 || status == AVERROR_EOF) status = drain_decoder();
        }
        if (status >= 0) {
            while (swr_get_delay(resampler, decoder->sample_rate) > 0) {
                const int pending = swr_get_out_samples(resampler, 0);
                if (pending <= 0) break;
                av_frame_unref(converted_frame);
                converted_frame->format = encoder->sample_fmt;
                converted_frame->sample_rate = encoder->sample_rate;
                converted_frame->nb_samples = pending;
                status = av_channel_layout_copy(&converted_frame->ch_layout, &encoder->ch_layout);
                if (status < 0) break;
                status = av_frame_get_buffer(converted_frame, 0);
                if (status < 0) break;
                const int samples = swr_convert(resampler, converted_frame->data, pending, nullptr, 0);
                if (samples < 0) { status = samples; break; }
                if (samples == 0) break;
                converted_frame->nb_samples = samples;
                status = send_converted(samples);
                if (status < 0) break;
            }
        }
        if (status >= 0) {
            status = avcodec_send_frame(encoder, nullptr);
            if (status >= 0 || status == AVERROR_EOF) status = drain_encoder();
        }
    }
    if (status >= 0) status = av_write_trailer(output);
cleanup_pcm_m4a:
    if (packet != nullptr) av_packet_free(&packet);
    if (encoded_packet != nullptr) av_packet_free(&encoded_packet);
    if (decoded_frame != nullptr) av_frame_free(&decoded_frame);
    if (converted_frame != nullptr) av_frame_free(&converted_frame);
    if (chunk_frame != nullptr) av_frame_free(&chunk_frame);
    if (resampler != nullptr) swr_free(&resampler);
    if (decoder != nullptr) avcodec_free_context(&decoder);
    if (encoder != nullptr) avcodec_free_context(&encoder);
    if (output != nullptr && output->oformat != nullptr &&
        !(output->oformat->flags & AVFMT_NOFILE) && output->pb != nullptr) avio_closep(&output->pb);
    if (output != nullptr) avformat_free_context(output);
    av_dict_free(&input_options);
    if (input != nullptr) avformat_close_input(&input);
    if (status < 0) std::remove(output_path.c_str());
    return status;
}



int transcodeVideo(const std::string& input_path, const std::string& output_path,
                   int target_height, int target_fps, const std::shared_ptr<JobState>& job) {
    if (target_height < 0 || target_height > 2160 || (target_height > 0 && target_height < 144) ||
        target_fps < 1 || target_fps > 120) return AVERROR(EINVAL);
    AVFormatContext* input = nullptr;
    AVFormatContext* output = nullptr;
    AVCodecContext* decoder = nullptr;
    AVCodecContext* encoder = nullptr;
    SwsContext* scaler = nullptr;
    AVPacket* packet = nullptr;
    AVPacket* encoded = nullptr;
    AVFrame* decoded = nullptr;
    AVFrame* scaled = nullptr;
    AVFrame* last_scaled = nullptr;
    int video_index = -1;
    std::vector<int> stream_map;
    int status = 0;
    uint64_t encoded_frames = 0;
    input = avformat_alloc_context();
    if (input == nullptr) return AVERROR(ENOMEM);
    input->interrupt_callback.callback = interruptJob;
    input->interrupt_callback.opaque = job.get();
    status = avformat_open_input(&input, input_path.c_str(), nullptr, nullptr);
    if (status < 0) goto cleanup_transcode;
    status = avformat_find_stream_info(input, nullptr);
    if (status < 0) goto cleanup_transcode;
    video_index = av_find_best_stream(input, AVMEDIA_TYPE_VIDEO, -1, -1, nullptr, 0);
    if (video_index < 0) { status = video_index; goto cleanup_transcode; }
    {
        const AVCodec* codec = avcodec_find_decoder(input->streams[video_index]->codecpar->codec_id);
        if (codec == nullptr) { status = AVERROR_DECODER_NOT_FOUND; goto cleanup_transcode; }
        decoder = avcodec_alloc_context3(codec);
        if (decoder == nullptr) { status = AVERROR(ENOMEM); goto cleanup_transcode; }
        status = avcodec_parameters_to_context(decoder, input->streams[video_index]->codecpar);
        if (status < 0) goto cleanup_transcode;
        status = avcodec_open2(decoder, codec, nullptr);
        if (status < 0) goto cleanup_transcode;
    }
    {
        const AVCodec* codec = avcodec_find_encoder(AV_CODEC_ID_MPEG4);
        if (codec == nullptr) { status = AVERROR_ENCODER_NOT_FOUND; goto cleanup_transcode; }
        encoder = avcodec_alloc_context3(codec);
        if (encoder == nullptr) { status = AVERROR(ENOMEM); goto cleanup_transcode; }
        int height = target_height > 0 ? std::max(144, std::min(2160, target_height)) : decoder->height;
        height = std::max(2, (height / 2) * 2);
        int width = (decoder->width * height / std::max(1, decoder->height) / 2) * 2;
        encoder->width = std::max(2, width);
        encoder->height = height;
        encoder->pix_fmt = AV_PIX_FMT_YUV420P;
        encoder->time_base = AVRational{1, target_fps};
        encoder->framerate = AVRational{target_fps, 1};
        encoder->bit_rate = 12000000;
        encoder->gop_size = target_fps * 2;
        encoder->max_b_frames = 0;
        status = avcodec_open2(encoder, codec, nullptr);
        if (status < 0) goto cleanup_transcode;
    }
    status = avformat_alloc_output_context2(&output, nullptr, nullptr, output_path.c_str());
    if (status < 0 || output == nullptr) {
        if (status >= 0) status = AVERROR(EINVAL);
        goto cleanup_transcode;
    }
    output->interrupt_callback.callback = interruptJob;
    output->interrupt_callback.opaque = job.get();
    av_dict_copy(&output->metadata, input->metadata, 0);
    stream_map.assign(input->nb_streams, -1);
    for (unsigned int i = 0; i < input->nb_streams; ++i) {
        AVStream* in_stream = input->streams[i];
        if (static_cast<int>(i) != video_index &&
            in_stream->codecpar->codec_type != AVMEDIA_TYPE_AUDIO) continue;
        AVStream* out_stream = avformat_new_stream(output, nullptr);
        if (out_stream == nullptr) { status = AVERROR(ENOMEM); goto cleanup_transcode; }
        if (static_cast<int>(i) == video_index) {
            status = avcodec_parameters_from_context(out_stream->codecpar, encoder);
            if (status < 0) goto cleanup_transcode;
            out_stream->time_base = encoder->time_base;
        } else if (in_stream->codecpar->codec_type == AVMEDIA_TYPE_AUDIO) {
            status = avcodec_parameters_copy(out_stream->codecpar, in_stream->codecpar);
            if (status < 0) goto cleanup_transcode;
            out_stream->codecpar->codec_tag = 0;
            out_stream->time_base = in_stream->time_base;
        } else {
            avformat_free_context(output);
            output = nullptr;
            status = AVERROR(EINVAL);
            goto cleanup_transcode;
        }
        stream_map[i] = out_stream->index;
    }
    if (!(output->oformat->flags & AVFMT_NOFILE)) {
        status = avio_open(&output->pb, output_path.c_str(), AVIO_FLAG_WRITE);
        if (status < 0) goto cleanup_transcode;
    }
    status = avformat_write_header(output, nullptr);
    if (status < 0) goto cleanup_transcode;
    scaler = sws_getContext(decoder->width, decoder->height, decoder->pix_fmt,
                            encoder->width, encoder->height, encoder->pix_fmt,
                            SWS_BICUBIC, nullptr, nullptr, nullptr);
    if (scaler == nullptr) { status = AVERROR(ENOMEM); goto cleanup_transcode; }
    packet = av_packet_alloc();
    encoded = av_packet_alloc();
    decoded = av_frame_alloc();
    scaled = av_frame_alloc();
    if (packet == nullptr || encoded == nullptr || decoded == nullptr || scaled == nullptr) {
        status = AVERROR(ENOMEM);
        goto cleanup_transcode;
    }
    scaled->format = encoder->pix_fmt;
    scaled->width = encoder->width;
    scaled->height = encoder->height;
    status = av_frame_get_buffer(scaled, 32);
    if (status < 0) goto cleanup_transcode;
    {
        int64_t last_pts = AV_NOPTS_VALUE;
        auto drain_encoder = [&]() -> int {
            while (true) {
                int ret = avcodec_receive_packet(encoder, encoded);
                if (ret == AVERROR(EAGAIN) || ret == AVERROR_EOF) return 0;
                if (ret < 0) return ret;
                av_packet_rescale_ts(encoded, encoder->time_base, output->streams[stream_map[video_index]]->time_base);
                encoded->stream_index = stream_map[video_index];
                ret = av_interleaved_write_frame(output, encoded);
                av_packet_unref(encoded);
                if (ret < 0) return ret;
            }
        };
        auto encode_scaled = [&](AVFrame* frame) -> int {
            int ret = avcodec_send_frame(encoder, frame);
            if (ret < 0) return ret;
            ret = drain_encoder();
            if (ret >= 0) ++encoded_frames;
            return ret;
        };
        auto process_decoded = [&]() -> int {
            while (true) {
                int ret = avcodec_receive_frame(decoder, decoded);
                if (ret == AVERROR(EAGAIN) || ret == AVERROR_EOF) return 0;
                if (ret < 0) return ret;
                ret = av_frame_make_writable(scaled);
                if (ret < 0) { av_frame_unref(decoded); return ret; }
                sws_scale(scaler, decoded->data, decoded->linesize, 0, decoder->height,
                          scaled->data, scaled->linesize);
                const int64_t source_pts = decoded->best_effort_timestamp != AV_NOPTS_VALUE
                    ? decoded->best_effort_timestamp : decoded->pts;
                int64_t target_pts = last_pts == AV_NOPTS_VALUE ? 0 : last_pts + 1;
                if (source_pts != AV_NOPTS_VALUE) {
                    const int64_t origin = input->streams[video_index]->start_time == AV_NOPTS_VALUE
                        ? 0 : input->streams[video_index]->start_time;
                    target_pts = av_rescale_q(source_pts - origin,
                                              input->streams[video_index]->time_base, encoder->time_base);
                }
                if (last_pts != AV_NOPTS_VALUE && target_pts <= last_pts) {
                    av_frame_unref(decoded);
                    continue;
                }
                if (last_pts != AV_NOPTS_VALUE && target_pts - last_pts > 1 && last_scaled != nullptr) {
                    while (target_pts - last_pts > 1) {
                        AVFrame* duplicate = av_frame_clone(last_scaled);
                        if (duplicate == nullptr) { av_frame_unref(decoded); return AVERROR(ENOMEM); }
                        duplicate->pts = last_pts + 1;
                        ret = encode_scaled(duplicate);
                        av_frame_free(&duplicate);
                        if (ret < 0) { av_frame_unref(decoded); return ret; }
                        ++last_pts;
                    }
                }
                scaled->pts = target_pts;
                ret = encode_scaled(scaled);
                if (ret < 0) { av_frame_unref(decoded); return ret; }
                last_pts = target_pts;
                if (last_scaled == nullptr) last_scaled = av_frame_clone(scaled);
                else {
                    av_frame_unref(last_scaled);
                    av_frame_ref(last_scaled, scaled);
                }
                av_frame_unref(decoded);
                if (ret < 0) return ret;
            }
        };
        while (!interruptJob(job.get())) {
            status = av_read_frame(input, packet);
            if (status == AVERROR_EOF) { status = 0; break; }
            if (status < 0) break;
            if (packet->stream_index == video_index) {
                status = avcodec_send_packet(decoder, packet);
                av_packet_unref(packet);
                if (status >= 0) status = process_decoded();
                if (status < 0) break;
            } else if (packet->stream_index >= 0 &&
                       static_cast<size_t>(packet->stream_index) < stream_map.size() &&
                       stream_map[static_cast<size_t>(packet->stream_index)] >= 0) {
                AVStream* in_stream = input->streams[packet->stream_index];
                AVStream* out_stream = output->streams[stream_map[packet->stream_index]];
                av_packet_rescale_ts(packet, in_stream->time_base, out_stream->time_base);
                packet->stream_index = out_stream->index;
                packet->pos = -1;
                status = av_interleaved_write_frame(output, packet);
                av_packet_unref(packet);
                if (status < 0) break;
            } else {
                av_packet_unref(packet);
            }
        }
        if (interruptJob(job.get())) status = AVERROR_EXIT;
        if (status >= 0) {
            status = avcodec_send_packet(decoder, nullptr);
            if (status >= 0 || status == AVERROR_EOF) status = process_decoded();
        }
        if (status >= 0) {
            status = avcodec_send_frame(encoder, nullptr);
            if (status >= 0 || status == AVERROR_EOF) status = drain_encoder();
        }
    }
    if (status >= 0 && encoded_frames == 0) status = AVERROR_INVALIDDATA;
    if (status >= 0) status = av_write_trailer(output);
cleanup_transcode:
    if (packet != nullptr) av_packet_free(&packet);
    if (encoded != nullptr) av_packet_free(&encoded);
    if (decoded != nullptr) av_frame_free(&decoded);
    if (scaled != nullptr) av_frame_free(&scaled);
    if (last_scaled != nullptr) av_frame_free(&last_scaled);
    if (scaler != nullptr) sws_freeContext(scaler);
    if (decoder != nullptr) avcodec_free_context(&decoder);
    if (encoder != nullptr) avcodec_free_context(&encoder);
    if (output != nullptr && output->oformat != nullptr &&
        !(output->oformat->flags & AVFMT_NOFILE) && output->pb != nullptr) avio_closep(&output->pb);
    if (output != nullptr) avformat_free_context(output);
    if (input != nullptr) avformat_close_input(&input);
    if (status < 0) std::remove(output_path.c_str());
    return status;
}

#endif
} // namespace

extern "C" JNIEXPORT jstring JNICALL
Java_com_directorx_editor_nativeengine_NativeMediaBridge_nativeBuildInfo(JNIEnv* env, jobject) {
#if DIRECTORX_FFMPEG_AVAILABLE
    return env->NewStringUTF("DirectorXNativeMedia/0.3.2;phase=3;jni=ready;ffmpeg=c-api-linked;saf=fd-avio;cancel=interrupt");
#else
    return env->NewStringUTF("DirectorXNativeMedia/0.3.2;phase=3;jni=ready;ffmpeg=runtime-not-installed");
#endif
}
extern "C" JNIEXPORT jstring JNICALL
Java_com_directorx_editor_nativeengine_NativeMediaBridge_nativeFilterCapabilities(JNIEnv* env, jobject) {
#if DIRECTORX_FFMPEG_AVAILABLE
    const bool reverse = avfilter_get_by_name("reverse") != nullptr;
    const bool areverse = avfilter_get_by_name("areverse") != nullptr;
    const bool subtitles = avfilter_get_by_name("subtitles") != nullptr;
    const bool loudnorm = avfilter_get_by_name("loudnorm") != nullptr;
    const std::string result = std::string("{\\"reverse\\":") + (reverse ? "true" : "false") +
        ",\\"areverse\\":" + (areverse ? "true" : "false") +
        ",\\"subtitles\\":" + (subtitles ? "true" : "false") +
        ",\\"loudnorm\\":" + (loudnorm ? "true" : "false") + "}";
    return env->NewStringUTF(result.c_str());
#else
    return env->NewStringUTF("{\\"reverse\\":false,\\"areverse\\":false,\\"subtitles\\":false,\\"loudnorm\\":false}");
#endif
}
extern "C" JNIEXPORT jlong JNICALL
Java_com_directorx_editor_nativeengine_NativeMediaBridge_nativeCreateJob(JNIEnv*, jobject) {
    const jlong id = g_next_job_id.fetch_add(1, std::memory_order_relaxed);
    auto state = std::make_shared<JobState>();
    std::lock_guard<std::mutex> lock(g_jobs_mutex);
    g_jobs.emplace(id, std::move(state));
    return id;
}
extern "C" JNIEXPORT jboolean JNICALL
Java_com_directorx_editor_nativeengine_NativeMediaBridge_nativeCancelJob(JNIEnv* env, jobject, jlong id) {
    auto state = findJob(env, id);
    if (!state) return JNI_FALSE;
    state->cancelled.store(true, std::memory_order_release);
    return JNI_TRUE;
}
extern "C" JNIEXPORT jboolean JNICALL
Java_com_directorx_editor_nativeengine_NativeMediaBridge_nativeReleaseJob(JNIEnv* env, jobject, jlong id) {
    std::lock_guard<std::mutex> lock(g_jobs_mutex);
    const auto it = g_jobs.find(id);
    if (it == g_jobs.end()) {
        throwIllegalArgument(env, "Unknown native media job");
        return JNI_FALSE;
    }
    g_jobs.erase(it);
    return JNI_TRUE;
}
extern "C" JNIEXPORT jstring JNICALL
Java_com_directorx_editor_nativeengine_NativeMediaBridge_nativeProbeFile(JNIEnv* env, jobject, jlong job_id, jstring java_path) {
    if (java_path == nullptr) {
        throwIllegalArgument(env, "Media path must not be null");
        return nullptr;
    }
    auto job = findJob(env, job_id);
    if (!job) return nullptr;
    const char* chars = env->GetStringUTFChars(java_path, nullptr);
    if (chars == nullptr) return nullptr;
    const std::string path(chars);
    env->ReleaseStringUTFChars(java_path, chars);
#if DIRECTORX_FFMPEG_AVAILABLE
    const std::string result = probePath(path, job);
    return env->NewStringUTF(result.c_str());
#else
    return env->NewStringUTF("{\"success\":false,\"errorCode\":-1}");
#endif
}
extern "C" JNIEXPORT jstring JNICALL
Java_com_directorx_editor_nativeengine_NativeMediaBridge_nativeProbeFd(JNIEnv* env, jobject, jlong job_id, jint fd) {
    if (fd < 0) {
        throwIllegalArgument(env, "Input descriptor must be valid");
        return nullptr;
    }
    auto job = findJob(env, job_id);
    if (!job) return nullptr;
#if DIRECTORX_FFMPEG_AVAILABLE
    const std::string result = probeDescriptor(fd, job);
    return env->NewStringUTF(result.c_str());
#else
    return env->NewStringUTF("{\"success\":false,\"errorCode\":-1}");
#endif
}

extern "C" JNIEXPORT jstring JNICALL
Java_com_directorx_editor_nativeengine_NativeMediaBridge_nativeStreamCopyTrim(
    JNIEnv* env, jobject, jlong job_id, jstring java_input, jstring java_output,
    jlong start_ms, jlong end_ms) {
    if (java_input == nullptr || java_output == nullptr) {
        throwIllegalArgument(env, "Input and output paths must not be null");
        return nullptr;
    }
    auto job = findJob(env, job_id);
    if (!job) return nullptr;
    const char* input_chars = env->GetStringUTFChars(java_input, nullptr);
    if (input_chars == nullptr) return nullptr;
    const std::string input_path(input_chars);
    env->ReleaseStringUTFChars(java_input, input_chars);
    const char* output_chars = env->GetStringUTFChars(java_output, nullptr);
    if (output_chars == nullptr) return nullptr;
    const std::string output_path(output_chars);
    env->ReleaseStringUTFChars(java_output, output_chars);
#if DIRECTORX_FFMPEG_AVAILABLE
    const int status = streamCopyTrim(input_path, output_path, start_ms, end_ms, job);
    const std::string result = status < 0 ? failureResult(status) : "{\"success\":true}";
    return env->NewStringUTF(result.c_str());
#else
    (void)start_ms;
    (void)end_ms;
    return env->NewStringUTF("{\"success\":false,\"errorCode\":-1}");
#endif
}

extern "C" JNIEXPORT jstring JNICALL
Java_com_directorx_editor_nativeengine_NativeMediaBridge_nativeExtractSubtitleTrack(
    JNIEnv* env, jobject, jlong job_id, jstring java_input, jstring java_output, jint stream_index) {
    if (java_input == nullptr || java_output == nullptr) {
        throwIllegalArgument(env, "Input and output paths must not be null");
        return nullptr;
    }
    auto job = findJob(env, job_id);
    if (!job) return nullptr;
    const char* input_chars = env->GetStringUTFChars(java_input, nullptr);
    if (input_chars == nullptr) return nullptr;
    const std::string input_path(input_chars);
    env->ReleaseStringUTFChars(java_input, input_chars);
    const char* output_chars = env->GetStringUTFChars(java_output, nullptr);
    if (output_chars == nullptr) return nullptr;
    const std::string output_path(output_chars);
    env->ReleaseStringUTFChars(java_output, output_chars);

#if DIRECTORX_FFMPEG_AVAILABLE
    const int status = extractSubtitleTrack(input_path, output_path, stream_index, job);
    const std::string result = status < 0 ? failureResult(status) : "{\"success\":true}";
    return env->NewStringUTF(result.c_str());
#else
    (void)stream_index;
    return env->NewStringUTF("{\"success\":false,\"errorCode\":-1}");
#endif
}



extern "C" JNIEXPORT jstring JNICALL
Java_com_directorx_editor_nativeengine_NativeMediaBridge_nativeConcatenate(
    JNIEnv* env, jobject, jlong job_id, jobjectArray java_inputs, jstring java_output) {
    if (java_inputs == nullptr || java_output == nullptr) {
        throwIllegalArgument(env, "Input list and output path must not be null");
        return nullptr;
    }
    const jsize count = env->GetArrayLength(java_inputs);
    if (count < 2) {
        throwIllegalArgument(env, "Concatenation requires at least two inputs");
        return nullptr;
    }
    auto job = findJob(env, job_id);
    if (!job) return nullptr;
    std::vector<std::string> input_paths;
    input_paths.reserve(static_cast<size_t>(count));
    for (jsize i = 0; i < count; ++i) {
        auto item = static_cast<jstring>(env->GetObjectArrayElement(java_inputs, i));
        if (item == nullptr) {
            throwIllegalArgument(env, "Input paths must not contain null values");
            return nullptr;
        }
        const char* chars = env->GetStringUTFChars(item, nullptr);
        if (chars == nullptr) {
            env->DeleteLocalRef(item);
            return nullptr;
        }
        input_paths.emplace_back(chars);
        env->ReleaseStringUTFChars(item, chars);
        env->DeleteLocalRef(item);
    }
    const char* output_chars = env->GetStringUTFChars(java_output, nullptr);
    if (output_chars == nullptr) return nullptr;
    const std::string output_path(output_chars);
    env->ReleaseStringUTFChars(java_output, output_chars);
#if DIRECTORX_FFMPEG_AVAILABLE
    const int status = concatenateInputs(input_paths, output_path, job);
    const std::string result = status < 0 ? failureResult(status) : "{\"success\":true}";
    return env->NewStringUTF(result.c_str());
#else
    return env->NewStringUTF("{\"success\":false,\"errorCode\":-1}");
#endif
}



extern "C" JNIEXPORT jstring JNICALL
Java_com_directorx_editor_nativeengine_NativeMediaBridge_nativeExtractAudioWav(
    JNIEnv* env, jobject, jlong job_id, jstring java_input, jstring java_output,
    jint sample_rate, jint channels) {
    if (java_input == nullptr || java_output == nullptr) {
        throwIllegalArgument(env, "Input and output paths must not be null");
        return nullptr;
    }
    auto job = findJob(env, job_id);
    if (!job) return nullptr;
    const char* input_chars = env->GetStringUTFChars(java_input, nullptr);
    if (input_chars == nullptr) return nullptr;
    const std::string input_path(input_chars);
    env->ReleaseStringUTFChars(java_input, input_chars);
    const char* output_chars = env->GetStringUTFChars(java_output, nullptr);
    if (output_chars == nullptr) return nullptr;
    const std::string output_path(output_chars);
    env->ReleaseStringUTFChars(java_output, output_chars);
#if DIRECTORX_FFMPEG_AVAILABLE
    const int status = extractAudioPcm(input_path, output_path, sample_rate, channels, false, job);
    const std::string result = status < 0 ? failureResult(status) : "{\"success\":true}";
    return env->NewStringUTF(result.c_str());
#else
    (void)sample_rate;
    (void)channels;
    return env->NewStringUTF("{\"success\":false,\"errorCode\":-1}");
#endif
}



extern "C" JNIEXPORT jstring JNICALL
Java_com_directorx_editor_nativeengine_NativeMediaBridge_nativeExtractAudioPcm16le(
    JNIEnv* env, jobject, jlong job_id, jstring java_input, jstring java_output,
    jint sample_rate, jint channels) {
    if (java_input == nullptr || java_output == nullptr) {
        throwIllegalArgument(env, "Input and output paths must not be null");
        return nullptr;
    }
    auto job = findJob(env, job_id);
    if (!job) return nullptr;
    const char* input_chars = env->GetStringUTFChars(java_input, nullptr);
    if (input_chars == nullptr) return nullptr;
    const std::string input_path(input_chars);
    env->ReleaseStringUTFChars(java_input, input_chars);
    const char* output_chars = env->GetStringUTFChars(java_output, nullptr);
    if (output_chars == nullptr) return nullptr;
    const std::string output_path(output_chars);
    env->ReleaseStringUTFChars(java_output, output_chars);
#if DIRECTORX_FFMPEG_AVAILABLE
    const int status = extractAudioPcm(input_path, output_path, sample_rate, channels, true, job);
    const std::string result = status < 0 ? failureResult(status) : "{\"success\":true}";
    return env->NewStringUTF(result.c_str());
#else
    (void)sample_rate;
    (void)channels;
    return env->NewStringUTF("{\"success\":false,\"errorCode\":-1}");
#endif
}



extern "C" JNIEXPORT jstring JNICALL
Java_com_directorx_editor_nativeengine_NativeMediaBridge_nativeEncodePcm16leToM4a(
    JNIEnv* env, jobject, jlong job_id, jstring java_input, jstring java_output,
    jint sample_rate, jint channels, jint bitrate) {
    if (java_input == nullptr || java_output == nullptr) {
        throwIllegalArgument(env, "Input and output paths must not be null");
        return nullptr;
    }
    auto job = findJob(env, job_id);
    if (!job) return nullptr;
    const char* input_chars = env->GetStringUTFChars(java_input, nullptr);
    if (input_chars == nullptr) return nullptr;
    const std::string input_path(input_chars);
    env->ReleaseStringUTFChars(java_input, input_chars);
    const char* output_chars = env->GetStringUTFChars(java_output, nullptr);
    if (output_chars == nullptr) return nullptr;
    const std::string output_path(output_chars);
    env->ReleaseStringUTFChars(java_output, output_chars);
#if DIRECTORX_FFMPEG_AVAILABLE
    const int status = encodePcm16leToM4a(input_path, output_path, sample_rate, channels, bitrate, job);
    const std::string result = status < 0 ? failureResult(status) : "{\"success\":true}";
    return env->NewStringUTF(result.c_str());
#else
    (void)sample_rate;
    (void)channels;
    (void)bitrate;
    return env->NewStringUTF("{\"success\":false,\"errorCode\":-1}");
#endif
}

extern "C" JNIEXPORT jstring JNICALL
Java_com_directorx_editor_nativeengine_NativeMediaBridge_nativeTranscodeVideo(
    JNIEnv* env, jobject, jlong job_id, jstring java_input, jstring java_output,
    jint target_height, jint target_fps) {
    if (java_input == nullptr || java_output == nullptr) {
        throwIllegalArgument(env, "Input and output paths must not be null");
        return nullptr;
    }
    auto job = findJob(env, job_id);
    if (!job) return nullptr;
    const char* input_chars = env->GetStringUTFChars(java_input, nullptr);
    if (input_chars == nullptr) return nullptr;
    const std::string input_path(input_chars);
    env->ReleaseStringUTFChars(java_input, input_chars);
    const char* output_chars = env->GetStringUTFChars(java_output, nullptr);
    if (output_chars == nullptr) return nullptr;
    const std::string output_path(output_chars);
    env->ReleaseStringUTFChars(java_output, output_chars);
#if DIRECTORX_FFMPEG_AVAILABLE
    const int status = transcodeVideo(input_path, output_path, target_height, target_fps, job);
    const std::string result = status < 0 ? failureResult(status) : "{\"success\":true}";
    return env->NewStringUTF(result.c_str());
#else
    (void)target_height;
    (void)target_fps;
    return env->NewStringUTF("{\"success\":false,\"errorCode\":-1}");
#endif
}

