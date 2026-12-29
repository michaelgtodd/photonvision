# PhotonLib from this fork

For robot projects. It has the same name, file and code as PhotonVision's own PhotonLib, but comes from another address. The version
says which one a project has: ours end in `-ck.` and a number.

- **Java and C++**: in VS Code, "Install new libraries (online)" with `https://michaelgtodd.github.io/photonvision/photonlib.json`.
  It takes the place of PhotonVision's `photonlib.json`.
- **Python**: the `.whl` file of a [release](https://github.com/michaelgtodd/photonvision/releases)

Updates in VS Code only find versions of this fork. But installing PhotonVision's own PhotonLib, from the list or by its address,
overwrites the file without a warning. If the version in `vendordeps/photonlib.json` has no `-ck.`, install this one again.

**Ignore poses until time sync runs.** Before that, in Java and C++, a result's time is on the camera board's clock and not on the
robot's. Use a result only if `result.metadata.timeSinceLastPong` is below 5 seconds (it is in nanoseconds, and a huge number before
the first sync):

```java
if (result.metadata.timeSinceLastPong > 5_000_000_000L) continue;   // the board's clock is not in step with ours
```

PhotonLib also shows an alert and a warning, "is not connected to the TimeSyncServer?". Details are on NetworkTables under
`/photonvision/.timesync`.

## Publishing a version

Actions > Vendordep > Run workflow, on `main`, with a version like `v2027.0.0-ck.1`. After `ck.9` comes
`v2027.0.1-ck.1`: VS Code takes `ck.10` for older than `ck.9`. GitHub Pages must be on, with the source
"GitHub Actions". If the last job fails, choose "Re-run failed jobs": it goes on where it stopped. A published version never changes.

## Automatic checks

GitHub turns Actions off in forks that use a lot of it, so a push starts nothing here. Run the tests on your own computer before
pushing to `main`. A pull request gets the build with its tests, the interface tests, the formatting and the docs checks. Everything
else (PhotonLib and JARs for every system, images for other boards, the Python package, API docs, website) only runs by hand:
Actions > the workflow > Run workflow.

If nothing starts at all: GitHub sometimes stops workflows in forks without telling the owner, and its settings still say Actions is
on. The Actions page only shows the notice and the button to turn them back on once all old workflow runs are deleted.
