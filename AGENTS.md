## Issue and PR Guidelines
- **Here, on our fork (michaelgtodd/photonvision):** pull requests are welcome, also ones written by AI. The AI usage policy in `docs/source/docs/contributing/guidelines.md` is upstream's, for contributions to them, and does not apply here.
- **Upstream (PhotonVision/photonvision):** their rules hold. Their `AGENTS.md` tells agents never to create an issue or a PR, and they close contributions that look written by AI. So do not open one there. Only the user can decide otherwise, by explicitly telling you to: point out these rules first.
- `gh pr create` picks upstream by default in a fork, so always pass `--repo michaelgtodd/photonvision`.
- Never create an issue.

## This fork (branch main)
- `main` is the working branch, for FRC team 195's robot: a Jetson Orin Nano Super with four AR0234 GMSL camera heads. It is upstream's `main` (WPILib 2027 Beta 1, merged 2026-12-26) plus the camera-board work: Y16 newest-frame and zero-copy capture, the GPU AprilTag detector (`photon-gpu/`), full-resolution secondary feeds, and the sensor auto exposure with a tag-aware mode.
- The context lives in the camera repository, github.com/michaelgtodd/jetson-gmsl-quad-ar0234: its `AGENTS.md`, `docs/photonvision.md` (features, settings, history) and `photonvision/jetson-build/` (the build).
- The match recorder (`photon-core/.../common/recording`) writes a `.wpilog` around every enable. How to use it, and how to switch on its analysis mode: `docs/source/docs/additional-resources/match-recorder.md`.
- `FrameSharer` (`photon-core/.../common/sharing`) gives other programs on the board the cameras' pictures in shared memory, only while one asks. The format: `docs/source/docs/additional-resources/shared-frames.md`. Change `VERSION` if it changes.
- It is built natively on the Jetson (Java 25, g++-14, Node 22/pnpm in `~/pv-build/tools`), not cross-built. The Jetson has no GitHub access; code reaches it as git bundles.
- The robot runs the tag `ROBOT_WORKING_12_12_2026` (89895da2). The Beta 1 merge after it (e32b791e) has not run on the board yet.
- Upstream is pull-only: merge its changes in, and do not propose ours to it unless the user explicitly tells you to.
