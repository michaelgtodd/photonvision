/*
 * Copyright (C) Photon Vision.
 *
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * This program is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU General Public License for more details.
 *
 * You should have received a copy of the GNU General Public License
 * along with this program.  If not, see <https://www.gnu.org/licenses/>.
 */

package org.photonvision.common.recording;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.opencv.core.CvType;
import org.opencv.core.Mat;
import org.opencv.core.MatOfByte;
import org.opencv.core.Scalar;
import org.opencv.imgcodecs.Imgcodecs;
import org.photonvision.BuildInfo;
import org.photonvision.common.LoadJNI;
import org.photonvision.common.configuration.ConfigProvider;
import org.photonvision.common.hardware.metrics.DeviceMetrics;
import org.photonvision.targeting.PhotonPipelineResult;
import org.photonvision.vision.frame.Frame;
import org.photonvision.vision.frame.FrameStaticProperties;
import org.photonvision.vision.frame.FrameThresholdType;
import org.photonvision.vision.opencv.CVMat;
import org.photonvision.vision.pipeline.AprilTagPipelineSettings;
import org.photonvision.vision.pipeline.CVPipelineSettings;
import org.photonvision.vision.pipeline.result.CVPipelineResult;
import org.wpilib.datalog.DataLogReader;
import org.wpilib.hardware.hal.ControlWord;
import org.wpilib.hardware.hal.RobotMode;
import org.wpilib.networktables.NetworkTableInstance;
import org.wpilib.networktables.StructPublisher;

/** Plays a robot and a camera of 100 fps to the recorder, and reads the files that it makes. */
class MatchRecorderTest {
    private static final long SECOND = 1_000_000_000L;
    private static final long ROBOT_OFFSET = 1000 * SECOND;
    private static final String CAMERA = "/photonvision/front/";
    private static final FrameStaticProperties LENS = new FrameStaticProperties(640, 400, 70, null);

    @TempDir Path folder;
    private NetworkTableInstance nt;
    private StructPublisher<ControlWord> robot;
    private MatchRecorder recorder;
    private long now = 100 * SECOND;

    private record Entry(double seconds, byte[] data, DataLogReaderValue value) {}

    private interface DataLogReaderValue {
        Object get();
    }

    @BeforeAll
    static void load() {
        assertTrue(LoadJNI.loadLibraries());
    }

    @BeforeEach
    void start() {
        ConfigProvider.getInstance().load();
        nt = NetworkTableInstance.create();
        robot =
                nt.getTable("DriverStation")
                        .getStructTopic("ControlWord", ControlWord.struct)
                        .publish();
        recorder = new MatchRecorder(nt, folder, () -> now, () -> ROBOT_OFFSET, true);
    }

    @AfterEach
    void stop() {
        recorder.close();
        nt.close();
    }

    private void enable(boolean enabled) {
        var word = new ControlWord();
        word.update(0, RobotMode.AUTONOMOUS, enabled, false, false, true);
        robot.set(word);
    }

    private void play(double seconds) throws IOException {
        for (long end = now + (long) (seconds * SECOND); now < end; now += SECOND / 100) {
            var image = new Mat(400, 640, CvType.CV_8UC1, new Scalar(now / SECOND % 250));
            var frame =
                    new Frame(
                            now / 1000,
                            new CVMat(image),
                            new CVMat(),
                            FrameThresholdType.GREYSCALE,
                            now,
                            LENS);
            recorder.picture("front", frame);
            var result = new CVPipelineResult(1, 5e6, 100, List.of(), Optional.empty(), frame);
            result.setImageCaptureTimestampNanos(now);
            result.detections =
                    List.of(
                            new CVPipelineResult.Detection(
                                    7, 1, 20.5, false, new double[] {1, 2, 3, 4, 5, 6, 7, 8}));
            recorder.result(
                    "front",
                    new PhotonPipelineResult(1, now, now, 0, List.of(), Optional.empty()),
                    result);
            frame.release();
            recorder.cycle();
        }
    }

    private List<Path> files() throws IOException {
        try (var files = Files.list(folder)) {
            return files.sorted().toList();
        }
    }

    /** Everything in a file by its name. The times are in seconds since the test began. */
    private static Map<String, List<Entry>> read(Path file) throws IOException {
        var names = new HashMap<Integer, String>();
        var entries = new HashMap<String, List<Entry>>();
        for (var record : new DataLogReader(file.toString())) {
            if (record.isStart()) {
                var start = record.getStartData();
                names.put(start.entry, start.name);
                entries.put(start.name, new ArrayList<>());
            } else if (!record.isControl()) {
                double seconds = record.getTimestamp() / 1e9 - 1100;
                var entry = new Entry(seconds, record.getRaw(), record::getString);
                entries.get(names.get(record.getEntry())).add(entry);
            }
        }
        return entries;
    }

    @Test
    void oneMatchIsOneFile() throws IOException {
        enable(false);
        recorder.settings("front", () -> "{\"first\":1}");
        play(40);
        assertEquals(List.of(), files());
        enable(true);
        play(5);
        enable(false);
        play(5);
        enable(true);
        play(5);
        enable(false);
        play(31);
        assertEquals("WAITING", recorder.status().state());
        assertEquals(1, files().size());

        var log = read(files().get(0));
        var pictures = log.get(CAMERA + "image");
        // From 15 s before enabling at 40 to 15 s after disabling at 55
        assertEquals(25, pictures.get(0).seconds, 0.1);
        assertEquals(70, pictures.get(pictures.size() - 1).seconds, 0.1);
        assertEquals(45 * 15, pictures.size(), 3);
        for (int i = 1; i < pictures.size(); i++) {
            double gap = pictures.get(i).seconds - pictures.get(i - 1).seconds;
            assertTrue(gap > 0.05 && gap < 0.08, "gap of " + gap + " s");
        }
        Mat picture =
                Imgcodecs.imdecode(
                        new MatOfByte(pictures.get(300).data), Imgcodecs.IMREAD_UNCHANGED);
        assertEquals(320, picture.width());
        assertEquals(200, picture.height());
        // It is the picture of that time
        assertEquals(Math.floor(pictures.get(300).seconds) + 100, picture.get(9, 9)[0], 1);

        // The results are of every picture
        assertEquals(4500, log.get("NT:" + CAMERA + "rawBytes").size(), 5);
        assertEquals(12 * 8, log.get(CAMERA + "detections").get(0).data.length);
        // What held before the file began is at its beginning
        assertEquals("{\"first\":1}", log.get(CAMERA + "settings").get(0).value.get());
        assertEquals(25, log.get(CAMERA + "settings").get(0).seconds, 0.1);
        assertTrue(log.get(CAMERA + "calibration").get(0).value.get().toString().contains("640"));
        assertTrue(log.containsKey("/photonvision/fieldLayout"));
        assertTrue(log.containsKey("systemTime"));
        assertEquals(BuildInfo.json(), log.get("/photonvision/build").get(0).value.get());
        assertEquals(5, log.get("NT:/DriverStation/ControlWord").size());
        assertEquals(0, recorder.status().skippedPictures());
    }

    @Test
    void matchesFarApartAreTwoFiles() throws IOException {
        enable(true);
        play(1);
        enable(false);
        play(40);
        enable(true);
        play(1);
        enable(false);
        play(31);
        assertEquals(2, files().size());
        assertTrue(files().get(1).getFileName().toString().startsWith("0002_"));
        var second = read(files().get(1));
        assertEquals(26, second.get(CAMERA + "image").get(0).seconds, 0.1);
        assertTrue(second.containsKey(CAMERA + "calibration"));
    }

    @Test
    void gapOf20SecondsHasNoHole() throws IOException {
        enable(true);
        play(1);
        enable(false);
        play(20);
        enable(true);
        play(1);
        enable(false);
        play(31);
        assertEquals(1, files().size());
        var pictures = read(files().get(0)).get(CAMERA + "image");
        for (int i = 1; i < pictures.size(); i++) {
            double gap = pictures.get(i).seconds - pictures.get(i - 1).seconds;
            assertTrue(gap > 0.05 && gap < 0.08, "gap of " + gap + " s");
        }
    }

    @Test
    void analysisModeCanBeSwitchedWhileRecording() throws IOException {
        var request = nt.getBooleanTopic("/photonvision/recorder/analysisModeRequest").publish();
        var mode = nt.getBooleanTopic("/photonvision/recorder/analysisMode").subscribe(false);
        enable(true);
        play(2);
        request.set(true);
        play(2);
        assertTrue(mode.get());
        recorder.setAnalysisMode(false); // on the settings page. The robot still asks for true.
        play(2);
        assertFalse(mode.get());
        enable(false);
        play(31);

        int large = 0;
        int small = 0;
        for (var picture : read(files().get(0)).get(CAMERA + "image")) {
            var data = new MatOfByte(picture.data);
            if (Imgcodecs.imdecode(data, Imgcodecs.IMREAD_UNCHANGED).width() == 640) large++;
            else small++;
        }
        assertEquals(60, large, 2);
        assertEquals((4 + 15) * 15, small, 4);
    }

    @Test
    void nothingIsKeptWhenOff() throws IOException {
        recorder.setRecordMatches(false);
        enable(true);
        play(3);
        assertEquals(List.of(), files());
        assertEquals("OFF", recorder.status().state());
        assertEquals(0, recorder.status().memoryMegabytes(), 0.001);
    }

    @Test
    void largeRecordsArriveWhole() throws IOException {
        Path path = folder.resolve("large.wpilog");
        var data = new byte[30][];
        try (var file = new RecordingFile(path, 0)) {
            for (int i = 0; i < data.length; i++) {
                data[i] = new byte[1_500_000 + i];
                new java.util.Random(i).nextBytes(data[i]);
                file.write("large", "raw", i * SECOND, data[i]);
            }
        }
        var read = read(path).get("large");
        assertEquals(data.length, read.size());
        for (int i = 0; i < data.length; i++) assertArrayEquals(data[i], read.get(i).data);
    }

    @Test
    void realSettingsAndMetricsBecomeJson() throws IOException {
        enable(true);
        recorder.metrics(
                new DeviceMetrics(
                        61.5, 40, "", 7600, 3000, 0, 0, 20, 7e11, new double[0], "", 60, 1, 2));
        play(1);
        enable(false);
        play(31);
        var metrics = read(files().get(0)).get("/photonvision/metrics").get(0);
        assertTrue(metrics.value.get().toString().contains("61.5"));

        var settings = new AprilTagPipelineSettings();
        String json =
                io.avaje.jsonb.Jsonb.instance().type(CVPipelineSettings.class).toJson(settings);
        assertTrue(json.contains("decisionMargin"), json);
        var old =
                io.avaje.jsonb.Jsonb.instance()
                        .type(org.photonvision.common.configuration.HardwareSettings.class)
                        .fromJson("{\"ledBrightnessPercentage\":40}");
        assertTrue(old.recordMatches);
    }
}
