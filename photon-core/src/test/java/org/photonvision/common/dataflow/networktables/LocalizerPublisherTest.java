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

package org.photonvision.common.dataflow.networktables;

import static org.junit.jupiter.api.Assertions.*;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.OptionalLong;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.opencv.core.Size;
import org.photonvision.common.LoadJNI;
import org.photonvision.targeting.PhotonPipelineResult;
import org.photonvision.targeting.PhotonTrackedTarget;
import org.photonvision.targeting.TargetCorner;
import org.photonvision.vision.calibration.CameraCalibrationCoefficients;
import org.photonvision.vision.calibration.CameraLensModel;
import org.photonvision.vision.calibration.JsonMatOfDouble;
import org.photonvision.vision.frame.Frame;
import org.photonvision.vision.frame.FrameStaticProperties;
import org.photonvision.vision.frame.FrameThresholdType;
import org.photonvision.vision.opencv.CVMat;
import org.photonvision.vision.pipeline.result.CVPipelineResult;
import org.wpilib.math.geometry.Transform3d;
import org.wpilib.networktables.NetworkTableInstance;
import org.wpilib.networktables.PubSubOption;

class LocalizerPublisherTest {
    private static final double[] INTRINSICS = {1370, 0, 958, 0, 1375, 587, 0, 0, 1};
    private static final double[] DISTORTION = {-0.3, 0.1, -0.0, 0.0001, 0.08};

    @BeforeAll
    static void load() {
        LoadJNI.loadLibraries();
    }

    private static PhotonTrackedTarget tag(int id, double area, double... corners) {
        var list = new ArrayList<TargetCorner>();
        for (int i = 0; i < corners.length; i += 2)
            list.add(new TargetCorner(corners[i], corners[i + 1]));
        var rectangle = Collections.nCopies(4, new TargetCorner());
        return new PhotonTrackedTarget(
                0,
                0,
                area,
                0,
                id,
                -1,
                -1,
                new Transform3d(),
                new Transform3d(),
                0,
                rectangle,
                list);
    }

    private static ByteBuffer read(byte[] message) {
        return ByteBuffer.wrap(message).order(ByteOrder.LITTLE_ENDIAN);
    }

    @Test
    void cornersAreMovedByHalfAPixelAndTheTimeToTheMiddleOfTheExposure() {
        var out =
                read(
                        LocalizerPublisher.encodeCorners(
                                10_000_000,
                                77,
                                3,
                                42,
                                2000,
                                List.of(tag(7, 1, 10.5, 20.5, 30.5, 21, 31, 5, 11, 4))));
        assertEquals(64 + 56, out.capacity());
        assertEquals(9_000_000, out.getLong(8));
        assertEquals(77, out.getLong(16));
        assertEquals(42, out.getInt(24));
        assertEquals(2000, out.getInt(28));
        assertEquals(0, out.getInt(32));
        assertEquals(3, out.getShort(36));
        assertEquals(1, out.getShort(40));
        assertEquals(7, out.getShort(64));
        float[] expected = {10, 20, 30, 20.5f, 30.5f, 4.5f, 10.5f, 3.5f};
        for (int i = 0; i < 8; i++) assertEquals(expected[i], out.getFloat(72 + 4 * i));
    }

    @Test
    void withoutAnExposureTheTimeStaysAndSaysSo() {
        var out = read(LocalizerPublisher.encodeCorners(10_000_000, 77, 3, 42, 0, List.of()));
        assertEquals(64, out.capacity());
        assertEquals(10_000_000, out.getLong(8));
        assertEquals(1, out.getInt(32));
        assertEquals(0, LocalizerPublisher.exposureMicros(null));
        assertEquals(0, LocalizerPublisher.exposureMicros(Map.of("exposureUs", -1.0)));
        assertEquals(1234, LocalizerPublisher.exposureMicros(Map.of("exposureUs", 1234.0)));
    }

    @Test
    void onlyTagsAndTheBiggestIfThereAreTooMany() {
        var targets = new ArrayList<PhotonTrackedTarget>();
        targets.add(tag(-1, 99, 1, 1, 2, 1, 2, 2, 1, 2)); // a colored shape
        targets.add(tag(5, 99, 1, 1, 2, 1, 2, 2)); // three corners
        for (int i = 0; i < 20; i++) targets.add(tag(i, i, 1, 1, 2, 1, 2, 2, 1, 2));
        var out = read(LocalizerPublisher.encodeCorners(1, 1, 0, 1, 0, targets));
        assertEquals(16, out.getShort(40));
        assertEquals(19, out.getShort(64));
        assertEquals(4, out.getShort(64 + 15 * 56));
    }

    @Test
    void aCameraWithoutACalibrationHasNone() {
        assertNull(LocalizerPublisher.encodeCalibration(1, null));
        assertNull(LocalizerPublisher.encodeCalibration(1, 1920, 1200, new double[0], DISTORTION));
        var lens = LocalizerPublisher.encodeCalibration(1, 1920, 1200, INTRINSICS, DISTORTION);
        assertEquals(120, lens.length);
        assertEquals(587, read(lens).getDouble(48));
        var other = LocalizerPublisher.encodeCalibration(2, 1920, 1200, INTRINSICS, DISTORTION);
        assertEquals(
                LocalizerPublisher.calibrationId(lens), LocalizerPublisher.calibrationId(other));
    }

    private static CVPipelineResult calibratedResult() {
        var frame =
                new Frame(
                        1,
                        new CVMat(),
                        new CVMat(),
                        FrameThresholdType.NONE,
                        new FrameStaticProperties(
                                1920,
                                1200,
                                70,
                                new CameraCalibrationCoefficients(
                                        new Size(1920, 1200),
                                        new JsonMatOfDouble(3, 3, INTRINSICS),
                                        new JsonMatOfDouble(1, 5, DISTORTION),
                                        new double[0],
                                        List.of(),
                                        new Size(),
                                        1,
                                        CameraLensModel.LENSMODEL_OPENCV,
                                        null)));
        return new CVPipelineResult(1, 0, 0, List.of(), frame);
    }

    @Test
    void sendsOnlyOnceTheRobotGivesTheCameraANumber() throws InterruptedException {
        var inst = NetworkTableInstance.create();
        var source = calibratedResult();
        try (var publisher = new LocalizerPublisher(inst, "front", new PublishTimes());
                var corners =
                        inst.getRawTopic("/Localizer/corners")
                                .subscribe(
                                        LocalizerPublisher.CORNERS_TYPE,
                                        new byte[0],
                                        PubSubOption.SEND_ALL,
                                        PubSubOption.KEEP_DUPLICATES);
                var lens =
                        inst.getRawTopic("/Localizer/camera/2/calibration")
                                .subscribe(LocalizerPublisher.CALIBRATION_TYPE, new byte[0]);
                var number = inst.getIntegerTopic("/Localizer/cameraIds/front").publish()) {
            var tags = List.of(tag(7, 1, 1, 1, 2, 1, 2, 2, 1, 2));
            var synced = new PhotonPipelineResult(1, 1000, 2000, 500_000_000L, tags);
            publisher.accept(synced, source, 5000, OptionalLong.empty());
            assertEquals(0, corners.readQueue().length);

            number.set(2);
            publisher.accept(
                    new PhotonPipelineResult(1, 1000, 2000, Long.MAX_VALUE, tags),
                    source,
                    5000,
                    OptionalLong.empty());
            assertEquals(
                    0, corners.readQueue().length, "the times are not on the robot's clock yet");

            publisher.accept(synced, source, 5000, OptionalLong.empty());
            publisher.accept(synced, source, 5000, OptionalLong.empty());
            assertEquals(2, corners.readQueue().length);
            assertEquals(120, lens.get().length);

            number.set(-1);
            publisher.accept(synced, source, 5000, OptionalLong.empty());
            assertEquals(0, corners.readQueue().length);
        } finally {
            inst.close();
        }
    }

    @Test
    void camerasThatOvertakeEachOtherLoseNothing() {
        var inst = NetworkTableInstance.create();
        var times = new PublishTimes();
        var source = calibratedResult();
        var result = new PhotonPipelineResult(1, 1000, 2000, 0, List.of());
        try (var front = new LocalizerPublisher(inst, "front", times);
                var rear = new LocalizerPublisher(inst, "rear", times);
                var corners =
                        inst.getRawTopic("/Localizer/corners")
                                .subscribe(
                                        LocalizerPublisher.CORNERS_TYPE,
                                        new byte[0],
                                        PubSubOption.SEND_ALL,
                                        PubSubOption.KEEP_DUPLICATES);
                var one = inst.getIntegerTopic("/Localizer/cameraIds/front").publish();
                var two = inst.getIntegerTopic("/Localizer/cameraIds/rear").publish()) {
            one.set(1);
            two.set(2);
            front.accept(result, source, 7000, OptionalLong.empty());
            rear.accept(result, source, 6000, OptionalLong.empty());
            assertEquals(2, corners.readQueue().length);
        } finally {
            inst.close();
        }
    }
}
