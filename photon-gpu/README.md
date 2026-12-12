# photon-gpu

Team 971's CUDA AprilTag detector as a JNI library for PhotonVision on NVIDIA
Jetson (Orin, JetPack 7 / CUDA 13). It is loaded by
`org.photonvision.jni.GpuAprilTagJNI` from
`/opt/photonvision/lib/libphotongpu.so`. `AprilTagDetectionGpuPipe` uses it
when an AprilTag pipeline has "GPU detector" enabled.

**Decimation.** By default, quad finding runs at decimate 2. Decode and
corner refinement use the full-resolution image.
- The pipeline's `gpuFullResolution` runs quad finding at decimate 1.
- The packed point keys (11-bit coordinates, dense 19-bit blob ids) allow up
  to 2048x2048, so 1920x1200 works.
- `GpuDetector::SetMinBlobSize` comes from the pipeline's `gpuMinBlobSize`,
  default 971's fixed 25. About 100 and a `gpuMinWhiteBlackDiff` of 20 suit
  full resolution on the AR0234 heads.

**Zero-copy capture.** `src/GpuCapture.{h,cu}` is a table of functions handed
to `V4l2LatestFrame` in photon-targeting, which does not link CUDA:
- It pins host memory.
- It registers the driver's mmap'd Y16 capture buffer with CUDA, and narrows
  it to 8 bits on the GPU into a pinned buffer.
- `DetectGrayDirect()` then detects on that buffer in place.

Offline on an Orin Nano Super at 1920x1200 and decimate 2 (2026-09-11): about
7 ms per frame for one camera, and about 200 fps in total across four in
parallel. Rates on the robot are in the camera repository's
`docs/photonvision.md`.

**Building.** On the robot the library is built with the camera repository's
`photonvision/jetson-build/build-gpu-sm87.sh`
(github.com/michaelgtodd/jetson-gmsl-quad-ar0234). It builds for the Orin's
sm_87 and runs the self-tests, but does not install. `build.sh` here also
installs into `/opt/photonvision`. With CMake 3.28, though, the
`CMakeLists.txt` default architecture (87) never applies, so `build.sh`
builds sm_75 code that the driver JIT-compiles at load (about 11 s of CPU on
a cold cache). Use the sm_87 script.

| Directory | Origin | License |
|---|---|---|
| `third_party/frc971` | Team 971's `frc971/orin`, via Team 4143's `GpuDetectorJNI` (adds grey input and the decimate parameter), plus a random-access iterator fix for CCCL 3 | Apache-2.0 |
| `third_party/apriltag` | AprilRobotics apriltag, Team 4143's copy (exports `quad_decode_index`) | BSD-2-Clause |
| `compat/` | CUDA 13 / CCCL 3 replacements for two removed CUB iterators | this repository |

Local modifications to the vendored 971 sources (all marked `photon-gpu:` in
the code):
- `transform_output_iterator.h`: random access for CCCL 3.
- `971apriltag.cu`, `DetectGrayHost()`: decodes from the caller's host image
  instead of copying the grey image back from the device.
- `971apriltag.cu`, `DetectGrayDirect()`: detects on a pinned image the GPU
  reads in place.
- `points.h` and `971apriltag.{h,cu}`, for full resolution (the camera
  repository's `experiments/apriltag-rate/compat/fullres.patch`):
  - 11-bit point coordinates;
  - dense 19-bit blob ids from an exclusive scan;
  - a 16-bit blob index;
  - the half-pixel line-fit fix;
  - `SetMinBlobSize()`.
- `line_fit_filter.cu`, `FitLines()`/`FitQuads()`: skip the launch when there
  are no blob points or candidate blobs. A 0-block grid is a launch error,
  which the next CUDA call reported as "invalid device ordinal" on every frame
  without something tag-like in view.
- `cuda.h`/`cuda.cc`, `CHECK_CUDA`: counts failures instead of printing each
  one.
- `apriltag_detect.cu`, `QuadDecodeTask()`: frees the homographies that
  `quad_decode_index()` computes on its stack quad. The CPU detector frees
  them with its quad list. Here they leaked ~13 KB per frame, 4 GB an hour on
  four cameras, which rebooted the Jetson hourly.

## Health

- `build.sh` (and the sm_87 build script) runs `photongpu-selftest` on the freshly built library (300
  frames of a tagless synthetic frame, and `PHOTONGPU_SELFTEST_FRAME=<raw
  grey 1920x1200>` for a frame with tags; `PHOTONGPU_SELFTEST_DECIMATE`
  picks 1 or 2) and installs only if no CUDA call
  fails and the malloc heap does not grow with the frame count. The
  installed copy is `/opt/photonvision/bin/photongpu-selftest [w h
  [frame.raw|- [frames]]]`.
- `GpuAprilTagJNI.detect()` returns null for a frame during which a CUDA
  call failed (`AprilTagDetectionGpuPipe` drops the frame and logs, without
  flooding); `GpuAprilTagJNI.cudaFailures()` is the process-wide count.
- `PHOTONGPU_SYNC=1` in the environment synchronises and checks after every
  stage (the upstream `--sync` flag), naming the failing stage. Slow.
