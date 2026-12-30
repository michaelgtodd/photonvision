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

import io.avaje.jsonb.Json;
import io.avaje.jsonb.Jsonb;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDateTime;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.LongSupplier;
import java.util.function.Supplier;
import org.opencv.core.Mat;
import org.opencv.core.MatOfByte;
import org.opencv.core.MatOfInt;
import org.opencv.core.Size;
import org.opencv.imgcodecs.Imgcodecs;
import org.opencv.imgproc.Imgproc;
import org.photonvision.BuildInfo;
import org.photonvision.PhotonVersion;
import org.photonvision.common.configuration.ConfigProvider;
import org.photonvision.common.configuration.PathManager;
import org.photonvision.common.dataflow.networktables.NetworkTablesManager;
import org.photonvision.common.dataflow.structures.Packet;
import org.photonvision.common.logging.LogGroup;
import org.photonvision.common.logging.Logger;
import org.photonvision.common.networktables.RecorderTopics;
import org.photonvision.targeting.PhotonPipelineResult;
import org.photonvision.vision.frame.Frame;
import org.photonvision.vision.frame.FrameStaticProperties;
import org.photonvision.vision.pipeline.result.CVPipelineResult;
import org.wpilib.fields.Field;
import org.wpilib.hardware.hal.ControlWord;
import org.wpilib.networktables.BooleanPublisher;
import org.wpilib.networktables.BooleanSubscriber;
import org.wpilib.networktables.IntegerPublisher;
import org.wpilib.networktables.IntegerSubscriber;
import org.wpilib.networktables.NetworkTableInstance;
import org.wpilib.networktables.NetworkTablesJNI;
import org.wpilib.networktables.PubSubOption;
import org.wpilib.networktables.StringPublisher;
import org.wpilib.networktables.StringSubscriber;
import org.wpilib.networktables.StructSubscriber;

/**
 * Records what the cameras saw in a match as a .wpilog: the pictures, what was detected in them,
 * and what helps to explain it. See docs/source/docs/additional-resources/match-recorder.md.
 *
 * <p>While the robot is disabled, the last seconds are only kept in memory. Pictures wait there as
 * JPEGs outside of the Java heap, which is small on the camera board.
 *
 * <p>Detection never waits for this. Pictures are compressed in the cameras' stream threads, and
 * left out if the disk can't keep up.
 */
public final class MatchRecorder implements AutoCloseable {
    /** What is recorded of the pictures. */
    enum Mode {
        NORMAL(15, 2),
        ANALYSIS(30, 1);

        final int fps;
        final int divisor;

        Mode(int fps, int divisor) {
            this.fps = fps;
            this.divisor = divisor;
        }
    }

    /** What the settings page shows. */
    @Json
    public record Status(
            boolean recordMatches,
            boolean analysisMode,
            String state,
            String file,
            double fileMegabytes,
            double memoryMegabytes,
            long skippedPictures,
            double encodeMillis,
            String problem,
            String folder) {}

    private static final Logger logger = new Logger(MatchRecorder.class, LogGroup.General);

    private static final long SECOND = 1_000_000_000L;
    static final long BEFORE = 15 * SECOND;
    static final long AFTER = 15 * SECOND;
    static final long LONGEST_LOST = 60 * SECOND;
    private static final long MOST_IN_MEMORY = 900_000_000;
    private static final long LEAVE_MEMORY_FREE = 600_000_000;
    private static final long MOST_ON_DISK = 200_000_000_000L;
    private static final long LEAVE_DISK_FREE = 20_000_000_000L;
    private static final int JPEG_QUALITY = 75;

    /**
     * For each value of a detection: ID, hamming, decision margin, accepted, x and y of 4 corners.
     */
    private static final int DETECTION_VALUES = 12;

    private static MatchRecorder instance;

    /** Something to be recorded. A picture's bytes are in native memory, everything else's here. */
    private record Item(
            long time, String name, String type, byte[] data, MatOfByte picture, boolean state) {
        long size() {
            return picture != null ? picture.total() : data.length;
        }

        byte[] bytes() {
            return picture != null ? picture.toArray() : data;
        }

        void release() {
            if (picture != null) picture.release();
        }
    }

    private static final class Camera {
        long nextPicture;
        final Mat small = new Mat();
        FrameStaticProperties lens;
        long nextSettings;
        long nextFps;
        long nextExposure;
        boolean hadDetections;
    }

    private final LongSupplier clock;
    private final LongSupplier robotOffset;
    private final NetworkTableInstance nt;
    private final RecordingFolder folder;
    private final RecordingWindow window = new RecordingWindow(BEFORE, AFTER, LONGEST_LOST);
    private final MatOfInt jpegOptions = new MatOfInt(Imgcodecs.IMWRITE_JPEG_QUALITY, JPEG_QUALITY);

    private final StructSubscriber<ControlWord> controlWord;
    private final StringSubscriber eventName;
    private final IntegerSubscriber matchType;
    private final IntegerSubscriber matchNumber;
    private final BooleanSubscriber analysisRequest;
    private final BooleanPublisher analysisPublisher;
    private final BooleanPublisher recordingPublisher;
    private final StringPublisher filePublisher;
    private final IntegerPublisher skippedPublisher;

    // Guarded by this
    private final ArrayDeque<Item> items = new ArrayDeque<>();
    private final Map<String, Item> states = new LinkedHashMap<>(); // the last that left the queue
    private final Map<String, byte[]> newestStates = new HashMap<>();
    private long held;
    private long mostHeld = MOST_IN_MEMORY;

    private final Map<String, Camera> cameras = new ConcurrentHashMap<>(); // each by one thread
    private final Map<String, Camera> results = new ConcurrentHashMap<>();
    private final AtomicLong skipped = new AtomicLong();
    private volatile boolean on;
    private volatile Mode mode = Mode.NORMAL;
    private volatile RecordingWindow.State state = RecordingWindow.State.WAITING;
    private volatile double encodeMillis;
    private volatile String problem = "";
    private volatile String fileName = "";
    private volatile long fileBytes;
    private volatile boolean end;

    // Only used in the recorder's thread
    private RecordingFile file;
    private boolean enabled;
    private boolean lastRequest;
    private boolean gaveUp;
    private long nextSecond = Long.MIN_VALUE;
    private Field field;
    private final Thread thread = new Thread(this::run, "MatchRecorder");

    /** Starts recording matches. Until then, everything that is offered is ignored. */
    public static synchronized void start(boolean on) {
        if (instance != null) return;
        var networkTables = NetworkTablesManager.getInstance();
        var recorder =
                new MatchRecorder(
                        networkTables.getNTInst(),
                        PathManager.getInstance().getRootDir().resolve("photonvision_recordings"),
                        NetworkTablesJNI::now,
                        networkTables::getOffset,
                        on);
        recorder.thread.setDaemon(true);
        recorder.thread.start();
        Runtime.getRuntime().addShutdownHook(new Thread(recorder::close));
        Logger.setListener(recorder::message);
        instance = recorder;
    }

    /** The recorder, or null if it was not started. */
    public static synchronized MatchRecorder get() {
        return instance;
    }

    MatchRecorder(
            NetworkTableInstance nt,
            Path folder,
            LongSupplier clock,
            LongSupplier robotOffset,
            boolean on) {
        this.nt = nt;
        this.folder = new RecordingFolder(folder);
        this.clock = clock;
        this.robotOffset = robotOffset;
        this.on = on;

        var robot = nt.getTable("DriverStation");
        controlWord =
                robot.getStructTopic("ControlWord", ControlWord.struct)
                        .subscribe(new ControlWord(), PubSubOption.SEND_ALL);
        eventName = robot.getStringTopic("EventName").subscribe("");
        matchType = robot.getIntegerTopic("MatchType").subscribe(0);
        matchNumber = robot.getIntegerTopic("MatchNumber").subscribe(0);

        analysisRequest = RecorderTopics.analysisModeRequest(nt).subscribe(false);
        analysisPublisher = RecorderTopics.analysisMode(nt).publish();
        recordingPublisher = RecorderTopics.recording(nt).publish();
        filePublisher = RecorderTopics.file(nt).publish();
        skippedPublisher = RecorderTopics.skippedPictures(nt).publish();

        state("/photonvision/version", "string", PhotonVersion.versionString);
        state("/photonvision/build", "json", BuildInfo.json());
        publishMode();
    }

    // What the settings page and the robot can do

    public void setRecordMatches(boolean on) {
        if (this.on == on) return;
        this.on = on;
        logger.info("Recording matches is " + (on ? "on" : "off"));
    }

    /** Full size at 30 fps instead of half size at 15. It lasts until PhotonVision restarts. */
    public void setAnalysisMode(boolean analysis) {
        var wanted = analysis ? Mode.ANALYSIS : Mode.NORMAL;
        if (mode == wanted) return;
        mode = wanted;
        logger.info("Analysis mode of the match recorder is " + (analysis ? "on" : "off"));
        publishMode();
    }

    public boolean isAnalysisMode() {
        return mode == Mode.ANALYSIS;
    }

    private void publishMode() {
        analysisPublisher.set(isAnalysisMode());
        state("/photonvision/analysisMode", "boolean", new byte[] {(byte) mode.ordinal()});
    }

    public Status status() {
        long memory;
        synchronized (this) {
            memory = held;
        }
        return new Status(
                on,
                isAnalysisMode(),
                !on ? "OFF" : state.name(),
                fileName,
                fileBytes / 1e6,
                memory / 1e6,
                skipped.get(),
                encodeMillis,
                problem,
                folder.path().toAbsolutePath().toString());
    }

    // What there is to record

    /**
     * A camera's picture, as it was given to the detector. Compresses it here if it is time for
     * one, so don't call this where the detector would have to wait.
     */
    public void picture(String cameraName, Frame frame) {
        if (!on || frame == null) return;
        Mat image = frame.colorImage.getMat();
        if (image == null || image.empty()) image = frame.processedImage.getMat();
        if (image == null || image.empty()) return;

        var camera = cameras.computeIfAbsent(cameraName, n -> new Camera());
        var mode = this.mode;
        long time = frame.timestampNanos;
        long period = SECOND / mode.fps;
        if (time < camera.nextPicture && camera.nextPicture - time <= period) return;
        boolean onTime = time - camera.nextPicture < period && time >= camera.nextPicture;
        camera.nextPicture = (onTime ? camera.nextPicture : time) + period;

        String prefix = "/photonvision/" + cameraName + "/";
        if (frame.frameStaticProperties != camera.lens) {
            camera.lens = frame.frameStaticProperties;
            state(prefix + "calibration", "json", calibration(image, camera.lens));
        }

        long start = System.nanoTime();
        var jpeg = new MatOfByte();
        if (mode.divisor == 1) {
            Imgcodecs.imencode(".jpg", image, jpeg, jpegOptions);
        } else {
            var size = new Size(image.width() / mode.divisor, image.height() / mode.divisor);
            Imgproc.resize(image, camera.small, size, 0, 0, Imgproc.INTER_AREA);
            Imgcodecs.imencode(".jpg", camera.small, jpeg, jpegOptions);
        }
        encodeMillis += ((System.nanoTime() - start) / 1e6 - encodeMillis) / 50;
        add(new Item(time, prefix + "image", "image/jpeg", null, jpeg, false));
    }

    /**
     * What a pipeline made of a picture.
     *
     * @param sent the result as robot code gets it
     * @param result the same, with what robot code does not get
     */
    public void result(String cameraName, PhotonPipelineResult sent, CVPipelineResult result) {
        if (!on) return;
        long time = result.getImageCaptureTimestampNanos();
        if (time <= 0) return; // there was no picture
        var camera = results.computeIfAbsent(cameraName, n -> new Camera());
        String prefix = "/photonvision/" + cameraName + "/";

        var type = PhotonPipelineResult.photonStruct;
        var packet = new Packet(1024);
        type.pack(packet, sent);
        // Named as in a log of NetworkTables, so that AdvantageScope knows what it is
        add(time, "NT:" + prefix + "rawBytes", type.getTypeString(), packet.getWrittenDataCopy());

        if (!result.detections.isEmpty() || camera.hadDetections) {
            add(time, prefix + "detections", "double[]", detections(result.detections));
            camera.hadDetections = !result.detections.isEmpty();
        }
        add(time, prefix + "processingMillis", "double", number(result.getProcessingMillis()));

        if (result.autoExposureStatus != null && time >= camera.nextExposure) {
            camera.nextExposure = time + SECOND / 15;
            add(time, prefix + "exposure", "json", text(json(result.autoExposureStatus)));
        }
        if (time >= camera.nextFps) {
            camera.nextFps = time + SECOND;
            add(time, prefix + "fps", "double", number(result.fps));
        }
    }

    /** A camera's settings as JSON. Only a change is recorded, and at most one a second. */
    public void settings(String cameraName, Supplier<String> settings) {
        if (!on) return;
        var camera = cameras.computeIfAbsent(cameraName, n -> new Camera());
        long now = clock.getAsLong();
        if (now < camera.nextSettings) return;
        camera.nextSettings = now + SECOND;
        state("/photonvision/" + cameraName + "/settings", "json", settings.get());
    }

    /** The computer's temperature, load and so on. */
    public void metrics(Object metrics) {
        if (on) add(clock.getAsLong(), "/photonvision/metrics", "json", text(json(metrics)));
    }

    /** A line of PhotonVision's own log. */
    private void message(String line) {
        if (on) add(clock.getAsLong(), "/photonvision/messages", "string", text(line));
    }

    private static byte[] detections(List<CVPipelineResult.Detection> detections) {
        var buffer = buffer(detections.size() * DETECTION_VALUES * Double.BYTES);
        for (var detection : detections) {
            buffer.putDouble(detection.id());
            buffer.putDouble(detection.hamming());
            buffer.putDouble(detection.decisionMargin());
            buffer.putDouble(detection.accepted() ? 1 : 0);
            for (double c : detection.corners()) buffer.putDouble(c);
        }
        return buffer.array();
    }

    private static String calibration(Mat image, FrameStaticProperties lens) {
        var values = new LinkedHashMap<String, Object>();
        values.put("width", image.width());
        values.put("height", image.height());
        if (lens != null && lens.cameraCalibration != null) {
            var calibration = lens.cameraCalibration;
            values.put("cameraMatrix", list(calibration.getIntrinsicsArr()));
            values.put("distortion", list(calibration.getDistCoeffsArr()));
        }
        return json(values);
    }

    private static List<Double> list(double[] values) {
        return Arrays.stream(values).boxed().toList();
    }

    private static String json(Object value) {
        try {
            return Jsonb.instance().toJson(value);
        } catch (RuntimeException e) { // it must not stop what it is called from
            return "null";
        }
    }

    private static byte[] text(String value) {
        return value.getBytes(StandardCharsets.UTF_8);
    }

    private static byte[] number(double value) {
        return buffer(Double.BYTES).putDouble(value).array();
    }

    private static ByteBuffer buffer(int size) {
        return ByteBuffer.allocate(size).order(ByteOrder.LITTLE_ENDIAN);
    }

    private void add(long time, String name, String type, byte[] data) {
        add(new Item(time, name, type, data, null, false));
    }

    /** Something that holds until it changes. Every file begins with what held then. */
    private void state(String name, String type, String value) {
        state(name, type, text(value));
    }

    private void state(String name, String type, byte[] value) {
        state(clock.getAsLong(), name, type, value);
    }

    private synchronized void state(long time, String name, String type, byte[] value) {
        if (Arrays.equals(newestStates.put(name, value), value)) return;
        add(new Item(time, name, type, value, null, true));
    }

    private synchronized void add(Item item) {
        // States are small and rare, and the rest is worth less without them
        if (!item.state && held + item.size() > mostHeld) {
            if (state == RecordingWindow.State.WRITING) {
                if (item.picture != null) skipped.incrementAndGet();
                item.release();
                return;
            }
            while (!items.isEmpty() && held + item.size() > mostHeld) forget(items.peek());
        }
        items.add(item);
        held += item.size();
    }

    /** Takes the oldest item out of the queue. */
    private Item take() {
        var item = items.remove();
        held -= item.size();
        if (item.state) states.put(item.name, item);
        return item;
    }

    private void forget(Item oldest) {
        take();
        oldest.release();
    }

    // The recorder's thread

    private void run() {
        while (!end) {
            long pause = 20;
            try {
                cycle();
            } catch (Exception e) {
                failed(e);
                pause = 1000;
            }
            try {
                Thread.sleep(pause);
            } catch (InterruptedException e) {
                return;
            }
        }
    }

    /** Looks at the robot, and writes or forgets what is due. */
    void cycle() throws IOException {
        long now = clock.getAsLong();
        boolean pulsed = false;
        for (var word : controlWord.readQueue()) {
            enabled = word.value.isEnabled();
            pulsed |= enabled;
            var data = buffer(ControlWord.struct.getSize());
            ControlWord.struct.pack(data, word.value);
            String type = ControlWord.struct.getTypeString();
            // The time it was sent is on the robot's clock, and by now can only be a little older
            state(now, "NT:/DriverStation/ControlWord", type, data.array());
        }
        boolean request = analysisRequest.get(lastRequest);
        if (request != lastRequest) { // only a change, so that the settings page can also switch it
            lastRequest = request;
            setAnalysisMode(request);
        }

        boolean server = nt.getNetworkMode().contains(NetworkTableInstance.NetworkMode.SERVER);
        var next = window.update(now, on && (enabled || pulsed), server || nt.isConnected());
        if (next == RecordingWindow.State.WAITING) gaveUp = false; // the next match is a new chance
        if (gaveUp) next = RecordingWindow.State.WAITING;
        state = next;

        switch (next) {
            case WRITING -> write(now);
            case HOLDING -> keep(now);
            case WAITING -> {
                if (file != null) closeFile();
                keep(now);
            }
        }
        if (now >= nextSecond) {
            nextSecond = now + SECOND;
            everySecond(now);
        }
    }

    private void keep(long now) {
        long from = on ? window.keepFrom(now) : Long.MAX_VALUE;
        synchronized (this) {
            while (!items.isEmpty() && items.peek().time < from) forget(items.peek());
        }
    }

    private void write(long now) throws IOException {
        if (file == null) {
            openFile(now);
        }
        // What was kept can take a while to write. Look at the robot in between.
        for (long written = 0; written < 50_000_000; ) {
            Item item;
            synchronized (this) {
                if (items.isEmpty()) break;
                item = take();
            }
            try {
                file.write(item.name, item.type, item.time, item.bytes());
            } finally {
                item.release();
            }
            written += item.size();
        }
        fileBytes = file.bytes();
    }

    private void openFile(long now) throws IOException {
        if (folder.freeBytes() < LEAVE_DISK_FREE) {
            throw new IOException("Less than " + LEAVE_DISK_FREE / 1_000_000_000 + " GB is free");
        }
        problem = "";
        skipped.set(0);
        file =
                new RecordingFile(
                        folder.next(LocalDateTime.now(), match()), robotOffset.getAsLong());
        fileName = file.path().getFileName().toString();
        logger.info("Recording to " + file.path());

        long begin = now;
        var first = new ArrayList<Item>();
        synchronized (this) {
            if (!items.isEmpty()) begin = Math.min(begin, items.peek().time);
            first.addAll(states.values());
        }
        for (var item : first) file.write(item.name, item.type, begin, item.data);
        // The name and type by which AdvantageScope finds the date
        long date = System.currentTimeMillis() * 1_000_000;
        file.write("systemTime", "int64", now, buffer(Long.BYTES).putLong(date).array());
    }

    private String match() {
        String type =
                switch ((int) matchType.get()) {
                    case 1 -> "P";
                    case 2 -> "Q";
                    case 3 -> "E";
                    default -> "";
                };
        return eventName.get() + (type.isEmpty() ? "" : "_" + type + matchNumber.get());
    }

    private void everySecond(long now) throws IOException {
        var config = ConfigProvider.getInstance().getConfig();
        var layout = config == null ? null : config.getFieldLayout();
        if (layout != null && layout != field) {
            field = layout;
            state("/photonvision/fieldLayout", "json", json(layout));
        }
        if (on) {
            add(now, "/photonvision/skippedPictures", "int64", integer(skipped.get()));
            add(now, "/photonvision/robotClockOffset", "int64", integer(robotOffset.getAsLong()));
        }
        long free = freeMemory();
        synchronized (this) {
            mostHeld = Math.clamp(held + free - LEAVE_MEMORY_FREE, 0, MOST_IN_MEMORY);
        }
        recordingPublisher.set(state == RecordingWindow.State.WRITING && file != null);
        filePublisher.set(fileName);
        skippedPublisher.set(skipped.get());

        if (file != null) {
            file.sync();
            if (folder.freeBytes() < LEAVE_DISK_FREE) throw new IOException("The disk is full");
        }
    }

    private static byte[] integer(long value) {
        return buffer(Long.BYTES).putLong(value).array();
    }

    /** The memory that programs can still get, or a lot if that can't be told. */
    private static long freeMemory() {
        try (var lines = Files.lines(Path.of("/proc/meminfo"))) {
            return lines.filter(line -> line.startsWith("MemAvailable:"))
                    .mapToLong(line -> Long.parseLong(line.replaceAll("\\D", "")) * 1024)
                    .findFirst()
                    .orElse(Long.MAX_VALUE / 4);
        } catch (IOException | RuntimeException e) {
            return Long.MAX_VALUE / 4;
        }
    }

    private void closeFile() throws IOException {
        var closing = file;
        file = null;
        closing.close();
        logger.info(
                "Recorded %s, %.0f MB, %d pictures left out"
                        .formatted(closing.path(), closing.bytes() / 1e6, skipped.get()));
        folder.trim(MOST_ON_DISK);
    }

    private void failed(Exception e) {
        // Not again before the next match, or there would be a new file every moment
        gaveUp = true;
        problem = String.valueOf(e.getMessage());
        logger.error("The match recorder failed", e);
        var closing = file;
        file = null;
        if (closing != null) {
            try {
                closing.close();
            } catch (IOException again) {
                logger.error("Could not close the recording", again);
            }
        }
    }

    /** Ends the recording. */
    @Override
    public void close() {
        end = true;
        try {
            if (thread.isAlive()) thread.join(3000);
            if (!thread.isAlive() && file != null) closeFile();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } catch (IOException e) {
            logger.error("Could not close the recording", e);
        }
    }
}
