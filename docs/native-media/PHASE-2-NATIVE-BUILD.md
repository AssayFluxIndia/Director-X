# Director X Native FFmpeg Runtime

**Status:** Standalone FFmpeg C runtime is retained as locked native ABI payloads; complete build reproducibility and device validation remain separate gates.  
**Source lock:** `third_party/ffmpeg/native-lock.json`  
**Artifact manifest:** `third_party/ffmpeg/LOCKED_ABI_ARTIFACTS.json`  
**Android NDK:** `27.3.13750724`

## Runtime boundary

Director X integrates FFmpeg through its C libraries and the application's C++/JNI media engine. The Android application does not depend on an AAR-based command adapter, Java execution wrapper, or wrapper JNI library.

The native runtime package contains FFmpeg C shared libraries, public headers, license material, and the ABI manifest. The immutable artifact IDs and SHA-256 digests are recorded in the locked artifact manifest. The native supply-chain verifier checks the source lock, security patch, advisory coverage, component inventory, and emits deterministic CycloneDX and SPDX inventories.

## Supported packaging ABIs

- `arm64-v8a`
- `armeabi-v7a`
- `x86`
- `x86_64`

The lock also records the NEON ARMv7 build variant used for the packaged ARMv7 payload. Do not replace the immutable artifacts or silently rebuild them.

## Security and licensing

The native lock preserves the reviewed disabled-format security profile, advisory decisions, source revision, patch digest, and component licenses. The LGPL source-offer and notices must remain available with distributed builds. Review the lock and its security horizon before release.

## Phase gates

- Native C/C++ runtime integration and ABI packaging are distinct from the four deferred operations.
- Reverse clip, subtitle burn-in, loudness normalization, and image-sequence encoding remain explicitly deferred until their native implementations and parity validation are complete.
- A successful source audit or generated SBOM does not prove device loading, ABI compatibility, or media-operation correctness.
