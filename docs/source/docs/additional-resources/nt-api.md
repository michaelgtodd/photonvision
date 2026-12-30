# NetworkTables API

## Usage

:::{warning}
PhotonVision's NetworkTables API is not designed for robot consumption, only internal at-a-glance debugging.**
:::

**Use PhotonLib instead, as the NetworkTables API is not supported for robot consumption.**



## API

The tables below contain the the name of the key for each entry that PhotonVision sends over the network and a short description of the key. The entries should be extracted from a subtable with your camera's nickname (visible in the PhotonVision UI) under the main `photonvision` table.

### Getting Target Information

| Key             | Type       | Description                                                              |
| --------------- | ---------- | ------------------------------------------------------------------------ |
| `rawBytes`      | `byte[]`   | A byte-packed string that contains target info from the same timestamp.  |
| `latencyMillis` | `double`   | The latency of the pipeline in milliseconds.                             |
| `hasTarget`     | `boolean`  | Whether the pipeline is detecting targets or not.                        |
| `targetPitch`   | `double`   | The pitch of the target in degrees (positive up).                        |
| `targetYaw`     | `double`   | The yaw of the target in degrees (positive right).                       |
| `targetArea`    | `double`   | The area (percent of bounding box in screen) as a percent (0-100).       |
| `targetSkew`    | `double`   | The skew of the target in degrees (counter-clockwise positive).          |
| `targetPose`    | `double[]` | The pose of the target relative to the robot (x, y, z, qw, qx, qy, qz)   |
| `targetPixelsX` | `double`   | The target crosshair location horizontally, in pixels (origin top-right) |
| `targetPixelsY` | `double`   | The target crosshair location vertically, in pixels (origin top-right)   |

### Changing Settings

| Key             | Type      | Description                 |
| --------------- | --------- | --------------------------- |
| `pipelineIndex` | `int`     | Changes the pipeline index. |
| `driverMode`    | `boolean` | Toggles driver mode.        |

### Saving Images

PhotonVision can save images to file on command. The image is saved when PhotonVision detects the command went from `false` to `true`.

PhotonVision will automatically set these back to `false` after 500ms.

Be careful saving images rapidly - it will slow vision processing performance and take up disk space very quickly.

Images are returned as part of the .zip package from the "Export" operation in the Settings tab.

| Key                | Type      | Description                                       |
| ------------------ | --------- | ------------------------------------------------- |
| `inputSaveImgCmd`  | `boolean` | Triggers saving the current input image to file.  |
| `outputSaveImgCmd` | `boolean` | Triggers saving the current output image to file. |

:::{warning}
If you manage to make calls to these commands faster than 500ms (between calls), additional photos will not be captured.
:::

### Global Entries

These entries are global, meaning that they should be called on the main `photonvision` table.

| Key       | Type  | Description                                              |
| --------- | ----- | -------------------------------------------------------- |
| `ledMode` | `int` | Sets the LED Mode (-1: default, 0: off, 1: on, 2: blink) |

### Which Build Is Running

:::{note}
Only our fork of PhotonVision has this.
:::

These entries are in the subtable `.build/<hostname>` of the main `photonvision` table, all of type `string`. PhotonVision publishes them once when it starts. They stay after it disconnects, so every log of NetworkTables has them. PhotonVision's own log has the same at its start.

| Key                                     | Description                                                                                                       |
| --------------------------------------- | ----------------------------------------------------------------------------------------------------------------- |
| `Version`, `Commit`, `Branch`           | The code that was built.                                                                                          |
| `CommitTime`, `BuildTime`               | In UTC. Building the same code again in the same folder keeps the first time.                                     |
| `Dirty`                                 | `true` if files were different from the commit, `false` if not, `unknown` if git could not tell.                  |
| `ChangeCount`, `Changes`, `ChangesHash` | How many files that is, their names (at most 50), and a hash of what was in them: the same hash is the same code. |
| `BuiltBy`                               | The address of the CI run, or `local build`.                                                                      |
| `Platform`, `JavaVersion`, `Libraries`  | What it was built for, the Java it runs on, and the versions of its native libraries.                             |
| `Note`                                  | Why something is `unknown`. Otherwise empty.                                                                      |
| `Json`                                  | Everything as JSON.                                                                                               |
