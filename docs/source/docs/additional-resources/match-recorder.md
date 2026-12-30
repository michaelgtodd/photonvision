# Match Recorder

:::{note}
Only our fork of PhotonVision has this.
:::

PhotonVision records what the cameras see around every time the robot is enabled, as a `.wpilog`. There is nothing to start: it is on by default.

- A recording begins **15 seconds before** the robot is enabled and ends **15 seconds after** it is disabled.
- If the robot is enabled again within 30 seconds, it stays one file. So autonomous, the pause and teleop are together.
- If the connection to the robot breaks off while it is enabled, recording goes on for a minute.
- It writes to disk every second. If the power goes off, about the last second is missing.

## Normal and Analysis Mode

| Mode     | Pictures              | A match with four cameras | Use                                                                  |
| -------- | --------------------- | ------------------------- | -------------------------------------------------------------------- |
| Normal   | half size, 15 fps     | about 0.6 GB              | Every match                                                          |
| Analysis | **full size, 30 fps** | about 5 GB                | Running detection again on the pictures, also for tags that are far away |

Measured on our camera board with four 1920x1200 cameras in the shop: brighter places make larger pictures. The cameras stay at 117 fps in both modes. Normal mode takes about 0.1 of a processor core, analysis mode about 0.8.

### Turning Analysis Mode On

It can be switched at any time, also while recording. Nothing has to restart.

**On the settings page:** open PhotonVision, go to **Settings**, and switch on **Analysis Mode** under **Match Recorder**.

**In robot code,** with PhotonLib from our fork:

```java
import org.photonvision.PhotonRecorder;

private final PhotonRecorder recorder = new PhotonRecorder();

recorder.setAnalysisMode(true);  // full size, 30 fps
recorder.setAnalysisMode(false); // back to normal
```

`recorder.isAnalysisMode()` is what PhotonVision is really doing, `recorder.isRecording()` tells whether it is writing, and `recorder.getFileName()` is the newest file. Keep the `PhotonRecorder` in a field: its request ends when it is closed.

**From a dashboard:** set the boolean `/photonvision/recorder/analysisModeRequest`. The mode that is on is in `/photonvision/recorder/analysisMode`.

### Turning It Off

Switch it off in the same way. It is also off after PhotonVision or the camera computer restarts, unless robot code still asks for it. PhotonVision acts when a request *changes*, so the last one to switch it wins, robot code or settings page.

## Getting the Recordings

They are in `photonvision_recordings`, next to `photonvision_config`. On our camera board that is `/opt/photonvision/photonvision_recordings`. The settings page shows the folder and the newest file.

```bash
scp "<user>@<camera board>:/opt/photonvision/photonvision_recordings/0012_*" .
```

Names begin with a number that goes up, then the date, and the event and match if there is one: `0012_2027-03-06_14-05-09_NECMP_Q12.wpilog`. Go by the number: the date can be wrong when the board has had no internet since it was powered on.

The oldest recordings are deleted when all of them take more than 200 GB. Nothing is recorded with less than 20 GB free.

## Looking at Them

`devTools/recording_to_video.py` needs Python and [ffmpeg](https://ffmpeg.org).

```bash
# One video per camera
python3 devTools/recording_to_video.py 0012_2027-03-06_14-05-09_NECMP_Q12.wpilog

# The original JPEGs, for running detection again. Their names are the time in microseconds.
python3 devTools/recording_to_video.py --pictures 0012_2027-03-06_14-05-09_NECMP_Q12.wpilog

# A small copy without the pictures, for AdvantageScope if the recording is over 2 GB
python3 devTools/recording_to_video.py --without-pictures 0012_2027-03-06_14-05-09_NECMP_Q12.wpilog
```

A normal recording opens directly in AdvantageScope. Its desktop app can't open files over 2 GB, so make the small copy of a match in analysis mode first. Either can be merged with the robot's own log: both have the robot's clock.

AdvantageScope lists the pictures but can't show them. Its Video tab can play the videos. All of them begin at the same time, which the tool prints.

## What Is in Them

`<camera>` is the camera's name.

| Entry                                  | What                                                                                                                                                                            |
| -------------------------------------- | ------------------------------------------------------------------------------------------------------------------------------------------------------------------------------- |
| `/photonvision/<camera>/image`         | The pictures that were given to the detector, as JPEG                                                                                                                           |
| `NT:/photonvision/<camera>/rawBytes`   | Every result, also those between the pictures: tags with corners in full-size pixels, poses, multi-tag, and when it was taken and sent                                         |
| `/photonvision/<camera>/detections`    | Every tag the detector read, **also those that were rejected**. 12 numbers each: ID, wrong bits, decision margin, 1 if accepted or 0, and x and y of the four corners |
| `/photonvision/<camera>/exposure`      | Exposure, gain and what auto exposure is doing, 15 times a second                                                                                                               |
| `/photonvision/<camera>/processingMillis`, `fps` | How long detection took, and how fast the camera ran                                                                                                                  |
| `/photonvision/<camera>/settings`, `calibration` | The pipeline's settings, and the lens calibration for full-size pictures                                                                                              |
| `/photonvision/metrics`                | Temperature, processor, memory and disk, every second                                                                                                                           |
| `/photonvision/messages`               | PhotonVision's own log, with camera dropouts                                                                                                                                    |
| `/photonvision/fieldLayout`, `version`, `analysisMode` | The field map, the software's version and the mode                                                                                                              |
| `/photonvision/build`                  | Which build of PhotonVision this was, as JSON, with the same values as [on NetworkTables](nt-api.md)                                                                             |
| `/photonvision/skippedPictures`        | Pictures left out because the disk was too slow                                                                                                                                 |
| `/photonvision/robotClockOffset`       | Nanoseconds from the board's clock to the robot's, for checking. The file already has the robot's                                                                               |
| `NT:/DriverStation/ControlWord`        | Enabled, autonomous, teleop                                                                                                                                                     |

Secondary feeds have no pictures of their own, as they are their camera's. Driver mode and calibration are not recorded as pictures.
