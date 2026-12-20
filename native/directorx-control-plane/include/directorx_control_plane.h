#ifndef DIRECTORX_CONTROL_PLANE_H
#define DIRECTORX_CONTROL_PLANE_H
#include <stddef.h>
#include <stdint.h>
#ifdef __cplusplus
extern "C" {
#endif
#define DX_CONTROL_PLANE_ABI_VERSION 0x00010000u
typedef enum dx_status {
    DX_STATUS_OK = 0, DX_STATUS_INVALID_ARGUMENT = 1, DX_STATUS_INVALID_REQUEST = 2,
    DX_STATUS_UNSUPPORTED_OPERATION = 3, DX_STATUS_NOT_FOUND = 4, DX_STATUS_INTERNAL = 5
} dx_status;
typedef enum dx_job_state {
    DX_JOB_QUEUED = 1, DX_JOB_RUNNING = 2, DX_JOB_COMMITTING = 3,
    DX_JOB_SUCCEEDED = 4, DX_JOB_FAILED = 5, DX_JOB_CANCELLED = 6, DX_JOB_INTERRUPTED = 7
} dx_job_state;
typedef struct dx_job_event {
    uint32_t struct_size;
    uint32_t state;
    uint32_t error_code;
    uint32_t progress_milli;
} dx_job_event;
uint32_t dx_runtime_abi_version(void);
uint32_t dx_job_create(const uint8_t *request, size_t request_len, uint64_t *out_handle);
uint32_t dx_job_poll(uint64_t handle, dx_job_event *out_event);
uint32_t dx_job_cancel(uint64_t handle);
uint32_t dx_job_release(uint64_t handle);
#ifdef __cplusplus
}
#endif
#endif
