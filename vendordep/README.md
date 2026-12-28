# PhotonLibCK

PhotonLib from this fork, for robot projects. Robot code is the same as with PhotonVision's own PhotonLib. Use only one of the two.

- **Java and C++**: in VS Code, "Install new libraries (online)" with `https://michaelgtodd.github.io/photonvision/PhotonLibCK.json`
- **Python**: the `.whl` file of a [release](https://github.com/michaelgtodd/photonvision/releases)

**Ignore poses until time sync runs.** Before that, in Java and C++, a result's time is on the camera board's clock and not on the
robot's. Use a result only if `result.metadata.timeSinceLastPong` is below 5 seconds (it is in nanoseconds, and a huge number before
the first sync):

```java
if (result.metadata.timeSinceLastPong > 5_000_000_000L) continue;   // the board's clock is not in step with ours
```

PhotonLib also shows an alert and a warning, "is not connected to the TimeSyncServer?". Details are on NetworkTables under
`/photonvision/.timesync`.

## Publishing a version

Actions > Vendordep > Run workflow, on `main`, with a version like `v2027.0.0-ck.1`. GitHub Pages must be on, with the source
"GitHub Actions". If the last job fails, choose "Re-run failed jobs": it goes on where it stopped. A published version never changes.
