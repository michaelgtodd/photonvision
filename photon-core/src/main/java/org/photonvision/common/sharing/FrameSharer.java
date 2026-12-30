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

package org.photonvision.common.sharing;

import java.io.IOException;
import java.lang.foreign.Arena;
import java.lang.foreign.MemorySegment;
import java.lang.foreign.ValueLayout;
import java.lang.invoke.VarHandle;
import java.nio.ByteOrder;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.LongSupplier;
import org.opencv.core.CvType;
import org.opencv.core.Mat;
import org.opencv.core.Size;
import org.opencv.imgproc.Imgproc;
import org.photonvision.common.dataflow.networktables.NetworkTablesManager;
import org.photonvision.common.logging.LogGroup;
import org.photonvision.common.logging.Logger;
import org.photonvision.vision.calibration.CameraCalibrationCoefficients;
import org.photonvision.vision.frame.Frame;
import org.wpilib.networktables.NetworkTablesJNI;

/**
 * Gives other programs on this computer the cameras' newest pictures, in shared memory. Only one
 * program can open a camera, and that is PhotonVision. See
 * docs/source/docs/additional-resources/shared-frames.md, which also has the format.
 *
 * <p>Nothing is shared until a program asks for it, and never waits for one that reads.
 */
public final class FrameSharer {
    private static final Logger logger = new Logger(FrameSharer.class, LogGroup.General);

    static final int VERSION = 1;
    static final int SLOTS = 4;
    static final int DIVISOR = 2;
    static final int FPS = 15;
    static final int HEADER_SIZE = 4096;
    static final int SLOT_HEADER_SIZE = 64;
    static final int MAX_DISTORTION = 14;

    private static final long SECOND = 1_000_000_000L;
    private static final long PERIOD = SECOND / FPS;
    static final long CHECK_REQUEST_EVERY = SECOND / 4;
    static final long REQUEST_LASTS = 3 * SECOND;

    private static final ValueLayout.OfInt INT =
            ValueLayout.JAVA_INT.withOrder(ByteOrder.LITTLE_ENDIAN);
    private static final ValueLayout.OfLong LONG =
            ValueLayout.JAVA_LONG.withOrder(ByteOrder.LITTLE_ENDIAN);
    private static final ValueLayout.OfDouble DOUBLE =
            ValueLayout.JAVA_DOUBLE.withOrder(ByteOrder.LITTLE_ENDIAN);
    private static final VarHandle ATOMIC_LONG = LONG.varHandle();

    private static FrameSharer instance;

    /** A camera's file. Only used by the camera's own thread. */
    private static final class Camera {
        long nextPicture;
        CameraCalibrationCoefficients calibration;
        int width;
        int height;
        Arena arena;
        MemorySegment memory;
        long count;
        final Mat grey = new Mat();
    }

    private final Path folder;
    private final Path request;
    private final LongSupplier clock;
    private final LongSupplier robotOffset;
    private final Map<String, Camera> cameras = new ConcurrentHashMap<>();

    // Guarded by this
    private long nextCheck = Long.MIN_VALUE;
    private long wantedUntil = Long.MIN_VALUE;
    private long lastRequest;

    /** Starts listening for requests, on computers that have shared memory as files. */
    public static synchronized void start() {
        var memory = Path.of("/dev/shm");
        if (instance != null || !Files.isDirectory(memory)) return;
        try {
            instance =
                    new FrameSharer(
                            memory.resolve("photonvision"),
                            NetworkTablesJNI::now,
                            NetworkTablesManager.getInstance()::getOffset);
        } catch (IOException | UnsupportedOperationException e) {
            logger.error("Can't share pictures with other programs", e);
        }
    }

    /** The sharer, or null if there is none. */
    public static synchronized FrameSharer get() {
        return instance;
    }

    FrameSharer(Path folder, LongSupplier clock, LongSupplier robotOffset) throws IOException {
        this.folder = folder;
        this.clock = clock;
        this.robotOffset = robotOffset;
        request = folder.resolve("request");
        Files.createDirectories(folder);
        if (Files.notExists(request)) Files.createFile(request);
        // PhotonVision runs as root, and programs that read should not have to
        Files.setPosixFilePermissions(folder, PosixFilePermissions.fromString("rwxr-xr-x"));
        Files.setPosixFilePermissions(request, PosixFilePermissions.fromString("rw-rw-rw-"));
        lastRequest = Files.getLastModifiedTime(request).toMillis();
    }

    /**
     * Whether a program has touched the request file lately. Only a change counts, not the file's
     * time: this computer's clock jumps when it first reaches the internet.
     */
    private synchronized boolean isWanted(long now) {
        if (now >= nextCheck) {
            nextCheck = now + CHECK_REQUEST_EVERY;
            try {
                long touched = Files.getLastModifiedTime(request).toMillis();
                if (touched != lastRequest) wantedUntil = now + REQUEST_LASTS;
                lastRequest = touched;
            } catch (IOException e) {
                wantedUntil = Long.MIN_VALUE;
            }
        }
        return now < wantedUntil;
    }

    /**
     * Shares a camera's picture if a program wants it and it is time for one. Call this from one
     * thread per camera, before anything is drawn on the picture.
     */
    public void picture(String cameraName, Frame frame) {
        if (frame == null || !isWanted(clock.getAsLong())) return;
        Mat image = frame.colorImage.getMat();
        if (image == null || image.empty()) image = frame.processedImage.getMat();
        if (image == null || image.empty() || image.depth() != CvType.CV_8U) return;

        var camera = cameras.computeIfAbsent(cameraName, n -> new Camera());
        long time = frame.timestampNanos;
        if (time < camera.nextPicture && camera.nextPicture - time <= PERIOD) return;
        boolean onTime = time >= camera.nextPicture && time - camera.nextPicture < PERIOD;
        camera.nextPicture = (onTime ? camera.nextPicture : time) + PERIOD;

        int width = image.width() / DIVISOR;
        int height = image.height() / DIVISOR;
        var lens = frame.frameStaticProperties;
        var calibration = lens == null ? null : lens.cameraCalibration;
        if (camera.memory == null
                || camera.width != width
                || camera.height != height
                || camera.calibration != calibration) {
            try {
                open(cameraName, camera, width, height, image, calibration);
            } catch (IOException e) {
                logger.error("Can't share the pictures of " + cameraName, e);
                return;
            }
        }

        if (image.channels() == 3) {
            Imgproc.cvtColor(image, camera.grey, Imgproc.COLOR_BGR2GRAY);
            image = camera.grey;
        }

        long count = camera.count + 1;
        long pixels = (long) width * height;
        long slot = HEADER_SIZE + (count % SLOTS) * slotSize(width, height);
        // Odd while it is written, so that a reader notices
        ATOMIC_LONG.setOpaque(camera.memory, slot, 2 * count - 1);
        VarHandle.fullFence();
        camera.memory.set(LONG, slot + 8, time);
        camera.memory.set(LONG, slot + 16, robotOffset.getAsLong());
        var target =
                new Mat(
                        height,
                        width,
                        CvType.CV_8UC1,
                        camera.memory.asSlice(slot + SLOT_HEADER_SIZE, pixels).asByteBuffer());
        Imgproc.resize(image, target, new Size(width, height), 0, 0, Imgproc.INTER_AREA);
        target.release();
        ATOMIC_LONG.setRelease(camera.memory, slot, 2 * count);
        ATOMIC_LONG.setRelease(camera.memory, 32L, count);
        camera.count = count;
    }

    /** With its header, and rounded up so that every slot's counter is aligned. */
    static long slotSize(int width, int height) {
        return (SLOT_HEADER_SIZE + (long) width * height + 63) / 64 * 64;
    }

    /** Makes a new file. A program that still has the old one sees no more pictures in it. */
    private void open(
            String name,
            Camera camera,
            int width,
            int height,
            Mat image,
            CameraCalibrationCoefficients calibration)
            throws IOException {
        long size = HEADER_SIZE + SLOTS * slotSize(width, height);
        var file = folder.resolve(name.replaceAll("[^A-Za-z0-9._-]", "_") + ".frames");
        var unfinished = folder.resolve(file.getFileName() + ".new");
        var arena = Arena.ofShared();
        MemorySegment memory;
        try (var channel =
                FileChannel.open(
                        unfinished,
                        StandardOpenOption.CREATE,
                        StandardOpenOption.TRUNCATE_EXISTING,
                        StandardOpenOption.READ,
                        StandardOpenOption.WRITE)) {
            memory = channel.map(FileChannel.MapMode.READ_WRITE, 0, size, arena);
        } catch (IOException e) {
            arena.close();
            throw e;
        }

        MemorySegment.copy(
                MemorySegment.ofArray("PVFRAMES".getBytes(StandardCharsets.US_ASCII)),
                0,
                memory,
                0,
                8);
        memory.set(INT, 8, VERSION);
        memory.set(INT, 12, SLOTS);
        memory.set(INT, 16, width);
        memory.set(INT, 20, height);
        memory.set(INT, 24, image.width());
        memory.set(INT, 28, image.height());
        if (calibration != null) {
            double[] matrix = calibration.getIntrinsicsArr();
            double[] distortion = calibration.getDistCoeffsArr();
            int terms = Math.min(distortion.length, MAX_DISTORTION);
            memory.set(INT, 40, terms);
            for (int i = 0; i < 9; i++) memory.set(DOUBLE, 48 + 8L * i, matrix[i]);
            for (int i = 0; i < terms; i++) memory.set(DOUBLE, 120 + 8L * i, distortion[i]);
        }

        Files.setPosixFilePermissions(unfinished, PosixFilePermissions.fromString("rw-r--r--"));
        Files.move(
                unfinished,
                file,
                StandardCopyOption.ATOMIC_MOVE,
                StandardCopyOption.REPLACE_EXISTING);

        if (camera.arena != null) camera.arena.close();
        camera.arena = arena;
        camera.memory = memory;
        camera.count = 0;
        camera.calibration = calibration;
        camera.width = width;
        camera.height = height;
        logger.info("Sharing pictures of " + name + " in " + file);
    }
}
