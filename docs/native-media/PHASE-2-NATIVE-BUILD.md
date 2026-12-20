# Director X Native Media Engine — Phase 2 Native Runtime Build

**Status:** Phase 2 build infrastructure implemented; full ABI build verification pending  
**Pinned build source:** FFmpegKitNext source harness at the commit in `third_party/ffmpeg-kit-next/native-lock.json`  
**Packaged runtime:** FFmpeg C shared libraries only; FFmpegKit JNI wrapper excluded  
**Android NDK:** `27.3.13750724`  
**Minimum application Android API:** 31 (Android 12); no maximum Android API is declared  
**Packaged ABIs:** `arm64-v8a`, `armeabi-v7a`, `x86`, `x86_64`

## 1. Scope

Phase 2 provides a deterministic CI pipeline that produces an installable native FFmpeg runtime payload for the Phase 3 C++ engine. The source build currently uses the pinned FFmpegKitNext build scripts and pinned FFmpeg source/configuration recorded in the native lock. The AAR is treated only as a temporary build-output transport: the runtime packager extracts FFmpeg's C shared libraries and excludes `libffmpegkit.so` and all Java wrapper classes.

This phase does not yet remove the existing FFmpegKit application dependency. Existing Kotlin call sites still use it until Phase 3/4 have working C++ operations and parity tests. Do not remove the old integration before those gates pass.

## 2. Build graph

1. Verify the checked-in native lock, security patch, advisory inventory and existing source provenance.
2. Check out the exact FFmpegKitNext build-recipe commit recorded in the workflow.
3. Prepare the pinned FFmpeg source and apply the reviewed Director X security hardening.
4. Build five variants with the pinned Nix Android NDK r27d environment:
   - `arm-v7a`
   - `arm-v7a-neon`
   - `arm64-v8a`
   - `x86`
   - `x86-64`
5. Extract the six required FFmpeg C shared libraries for each build variant and copy the configured public headers plus generated `config.h`.
6. Validate ELF class and machine against the requested ABI; use `readelf -lW` to reject any PT_LOAD segment with alignment below 16 KB.
7. Merge the five build variants into four Android ABI folders, selecting the NEON build for the packaged ARMv7 directory while still requiring the baseline ARMv7 build to pass.
8. Emit a ZIP runtime artifact, a JSON manifest and SHA-256 checksums.

The packaging code never copies `libffmpegkit.so` into the runtime artifact. The six required FFmpeg libraries are `libavutil`, `libswresample`, `libswscale`, `libavcodec`, `libavformat` and `libavfilter`.

## 3. Runtime artifact layout

The CI artifact `directorx-ffmpeg-native-runtime` contains:

```
directorx-ffmpeg-native-runtime.zip
native-runtime-manifest.json
NATIVE-RUNTIME-SHA256SUMS
```

Inside the ZIP:

```
native-runtime/
  arm64-v8a/
    lib/
      libavutil.so
      libswresample.so
      libswscale.so
      libavcodec.so
      libavformat.so
      libavfilter.so
    include/
      config.h
      libavcodec/
      libavformat/
      libavfilter/
      libavutil/
      libswresample/
      libswscale/
    manifest.json
  armeabi-v7a/
  x86/
  x86_64/
native-runtime-manifest.json
```

The manifest records the pinned source provenance, build configuration, component inventory, selected ARMv7 variant, per-library hashes, ELF machine/class, load-segment alignments and header-set hash.

## 4. Install locally for the Android app

Download the successful `directorx-ffmpeg-native-runtime` artifact from the GitHub Actions run, verify the checksums, then extract the runtime ZIP at the repository root.

For the ABI folders that should be available in a local build, copy:

- `native-runtime/<abi>/lib/*.so` to `app/src/main/jniLibs/<abi>/`
- `native-runtime/<abi>/include/**` to `app/src/main/cpp/third_party/ffmpeg/<abi>/include/`

The generated binary/header directories are intentionally ignored by Git. Do not commit the generated runtime or architecture-specific generated headers.

CMake detects the six libraries and their matching include tree when installed. It declares imported targets for Phase 3, but does not link them into the JNI library until the C++ media implementation is ready.

## 5. Validation

The workflow runs the native runtime packaging tests and existing source-lock/provenance tests. Per-ABI packaging rejects:

- Missing FFmpeg core libraries or public headers.
- Non-ELF payloads or incorrect ELF class/machine for the requested ABI.
- PT_LOAD alignment below 16 KB.
- A missing configured FFmpeg `config.h`.

The assembly step rejects missing/duplicate ABI artifacts, invalid ABI manifests and unexpected library inventories. It preserves the existing rule that both ARMv7 variants must build, while only the NEON variant is packaged under Android's `armeabi-v7a` ABI name.

Local validation commands:

```bash
python3 -m unittest scripts/test_ffmpeg_native_runtime.py
python3 scripts/verify_native_supply_chain.py --self-test
./gradlew :app:externalNativeBuildDebug
```

## 6. Boundaries and outstanding release gates

- Room 3 + SQLite remains unchanged.
- Media3 remains responsible for its existing final composition/export responsibilities.
- The FFmpegKit AAR dependency and Kotlin FFmpegKit call sites remain temporarily in place. They are not considered migrated.
- No FFmpeg C API is called by the app yet. That is Phase 3.
- The workflow's successful five-variant build and uploaded standalone runtime artifact must be confirmed before declaring the Phase 2 build validated.
- The runtime artifact's licensing inventory and source offer must be reviewed against the exact native shared-library payload before production distribution.
- Device smoke tests must confirm that the libraries load on API 31+ devices and that the 16 KB page-size compatibility test passes.

## 7. Phase 2 acceptance checklist

- [x] CI workflow builds the five pinned Android variants on Alpha pushes or manual dispatch.
- [x] Runtime packager excludes the FFmpegKit JNI wrapper and emits FFmpeg C libraries plus public headers.
- [x] ELF ABI identity and 16 KB PT_LOAD alignment are checked.
- [x] Four-ABI runtime assembly selects NEON for packaged ARMv7.
- [x] Runtime manifest and SHA-256 checksums are emitted.
- [x] CMake declares imported FFmpeg targets when the runtime is installed.
- [x] NDK r27 linker flags request 16 KB alignment for `libdirectorx_media.so`.
- [ ] Successful five-variant CI build and artifact upload confirmed.
- [ ] Runtime loaded on a physical Android device and an API 26+ emulator.
- [ ] Final licensing/source-offer review completed.

Phase 2 is build-infrastructure complete after the repository changes land, but it is not release-validated until the final three unchecked gates pass.
