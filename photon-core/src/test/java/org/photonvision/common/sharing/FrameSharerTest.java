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

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.file.FileSystems;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.util.List;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.opencv.core.CvType;
import org.opencv.core.Mat;
import org.opencv.core.Scalar;
import org.opencv.core.Size;
import org.photonvision.common.LoadJNI;
import org.photonvision.vision.calibration.CameraCalibrationCoefficients;
import org.photonvision.vision.calibration.CameraLensModel;
import org.photonvision.vision.calibration.JsonMatOfDouble;
import org.photonvision.vision.frame.Frame;
import org.photonvision.vision.frame.FrameStaticProperties;
import org.photonvision.vision.frame.FrameThresholdType;
import org.photonvision.vision.opencv.CVMat;
import org.photonvision.vision.opencv.ImageRotationMode;

/** Reads the files as another program would, from their documented format. */
class FrameSharerTest {
    private static final long SECOND = 1_000_000_000L;
    private static final long ROBOT_OFFSET = 1234;
    private static final FrameStaticProperties LENS = new FrameStaticProperties(640, 400, 70, null);

    @TempDir Path folder;
    private FrameSharer sharer;
    private long now = 100 * SECOND;
    private int touches;

    @BeforeAll
    static void load() {
        assumeTrue(FileSystems.getDefault().supportedFileAttributeViews().contains("posix"));
        assertTrue(LoadJNI.loadLibraries());
    }

    @BeforeEach
    void start() throws IOException {
        sharer = new FrameSharer(folder, () -> now, () -> ROBOT_OFFSET);
    }

    private void touchRequest() throws IOException {
        Files.setLastModifiedTime(folder.resolve("request"), FileTime.fromMillis(1000 * ++touches));
    }

    private void picture(int type, Scalar colour, FrameStaticProperties lens) {
        var image = new Mat(400, 640, type, colour);
        var frame =
                new Frame(
                        1, new CVMat(image), new CVMat(), FrameThresholdType.GREYSCALE, now, lens);
        sharer.picture("front left", frame);
        frame.release();
    }

    /** A camera of 100 fps, with a program that asks for its pictures. */
    private void play(double seconds, FrameStaticProperties lens) throws IOException {
        for (long end = now + (long) (seconds * SECOND); now < end; now += SECOND / 100) {
            touchRequest();
            picture(CvType.CV_8UC1, new Scalar(77), lens);
        }
    }

    private Path file() {
        return folder.resolve("front_left.frames");
    }

    private ByteBuffer read() throws IOException {
        return ByteBuffer.wrap(Files.readAllBytes(file())).order(ByteOrder.LITTLE_ENDIAN);
    }

    private static int newestSlot(ByteBuffer file) {
        return 4096 + (int) (file.getLong(32) % 4) * ((64 + 320 * 200 + 63) / 64 * 64);
    }

    @Test
    void nothingWithoutARequest() {
        for (int i = 0; i < 100; i++, now += SECOND / 100) {
            picture(CvType.CV_8UC1, new Scalar(77), LENS);
        }
        assertFalse(Files.exists(file()));
    }

    @Test
    void sharesHalfSizeAt15Fps() throws IOException {
        play(4, LENS);
        var file = read();
        assertEquals("PVFRAMES", new String(file.array(), 0, 8));
        assertEquals(1, file.getInt(8));
        assertEquals(4, file.getInt(12));
        assertEquals(320, file.getInt(16));
        assertEquals(200, file.getInt(20));
        assertEquals(640, file.getInt(24));
        assertEquals(400, file.getInt(28));
        assertEquals(0, file.getInt(40), "no calibration");
        long count = file.getLong(32);
        assertEquals(60, count, 1);

        int slot = newestSlot(file);
        assertEquals(2 * count, file.getLong(slot));
        assertTrue(now - file.getLong(slot + 8) < SECOND / 10);
        assertEquals(ROBOT_OFFSET, file.getLong(slot + 16));
        for (int i = 0; i < 320 * 200; i++) assertEquals(77, file.get(slot + 64 + i));
    }

    @Test
    void stopsWhenNobodyAsksAnyMore() throws IOException {
        play(1, LENS);
        for (int i = 0; i < 400; i++, now += SECOND / 100) {
            picture(CvType.CV_8UC1, new Scalar(77), LENS);
        }
        long count = read().getLong(32);
        for (int i = 0; i < 100; i++, now += SECOND / 100) {
            picture(CvType.CV_8UC1, new Scalar(77), LENS);
        }
        assertEquals(count, read().getLong(32));
        play(1, LENS);
        assertTrue(read().getLong(32) > count, "and goes on in the same file");
    }

    @Test
    void colourBecomesGrey() throws IOException {
        touchRequest();
        picture(CvType.CV_8UC3, new Scalar(255, 0, 0), LENS);
        var file = read();
        assertEquals(29, file.get(newestSlot(file) + 64));
    }

    @Test
    void calibrationAndANewFileWhenItChanges() throws IOException {
        play(1, LENS);
        var before = Files.readAttributes(file(), "unix:ino").get("ino");
        double[] matrix = {500, 0, 320, 0, 501, 200, 0, 0, 1};
        double[] distortion = {-.3, .1, 0, 0, .05, 0, 0, 0};
        var calibration =
                new CameraCalibrationCoefficients(
                        new Size(640, 400),
                        new JsonMatOfDouble(3, 3, matrix),
                        new JsonMatOfDouble(1, 8, distortion),
                        new double[0],
                        List.of(),
                        new Size(),
                        0,
                        CameraLensModel.LENSMODEL_OPENCV,
                        null);
        play(1, new FrameStaticProperties(640, 400, 70, calibration));
        assertNotEquals(before, Files.readAttributes(file(), "unix:ino").get("ino"));
        var file = read();
        assertEquals(8, file.getInt(40));
        var read = new double[17];
        for (int i = 0; i < 9; i++) read[i] = file.getDouble(48 + 8 * i);
        for (int i = 0; i < 8; i++) read[9 + i] = file.getDouble(120 + 8 * i);
        var expected = new double[17];
        System.arraycopy(matrix, 0, expected, 0, 9);
        System.arraycopy(distortion, 0, expected, 9, 8);
        assertArrayEquals(expected, read);
    }

    @Test
    void rotatedCameraWithoutCalibrationKeepsItsFile() throws IOException {
        // Its lens is a new object in every frame
        play(.1, LENS.rotate(ImageRotationMode.DEG_180_CCW));
        var before = Files.readAttributes(file(), "unix:ino").get("ino");
        play(1, LENS.rotate(ImageRotationMode.DEG_180_CCW));
        assertEquals(before, Files.readAttributes(file(), "unix:ino").get("ino"));
        assertTrue(read().getLong(32) > 10);
    }

    @Test
    void anyUserMayAskButNotWritePictures() throws IOException {
        play(.1, LENS);
        var request = Files.getPosixFilePermissions(folder.resolve("request"));
        assertEquals(6, request.size());
        assertEquals(4, Files.getPosixFilePermissions(file()).size());
    }
}
