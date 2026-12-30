## Issue and PR Guidelines
- **Here, on our fork (michaelgtodd/photonvision):** pull requests are welcome, also ones written by AI. The AI usage policy in `docs/source/docs/contributing/guidelines.md` is upstream's, for contributions to them, and does not apply here.
- **Upstream (PhotonVision/photonvision):** their rules hold. Their `AGENTS.md` tells agents never to create an issue or a PR, and they close contributions that look written by AI. So do not open one there. Only the user can decide otherwise, by explicitly telling you to: point out these rules first.
- `gh pr create` picks upstream by default in a fork, so always pass `--repo michaelgtodd/photonvision`.
- Never create an issue.

## This fork (branch main)
- `main` is the working branch: upstream's `main` (WPILib 2027 Beta 1, merged 2026-12-26) plus our own work, such as newest-frame and zero-copy capture, a GPU AprilTag detector (`photon-gpu/`), full-resolution secondary feeds, and the sensor auto exposure with a tag-aware mode.
- Settings, history and the build for the robot are in the team's camera repository.
- The match recorder (`photon-core/.../common/recording`) writes a `.wpilog` around every enable. How to use it, and how to switch on its analysis mode: `docs/source/docs/additional-resources/match-recorder.md`.
- Upstream is pull-only: merge its changes in, and do not propose ours to it unless the user explicitly tells you to.
