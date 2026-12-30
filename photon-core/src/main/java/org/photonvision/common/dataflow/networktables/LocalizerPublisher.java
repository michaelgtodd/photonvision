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

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.OptionalLong;
import org.photonvision.targeting.PhotonPipelineResult;
import org.photonvision.targeting.PhotonTrackedTarget;
import org.photonvision.targeting.TargetCorner;
import org.photonvision.vision.frame.FrameStaticProperties;
import org.photonvision.vision.pipeline.result.CVPipelineResult;
import org.wpilib.networktables.IntegerSubscriber;
import org.wpilib.networktables.NetworkTableInstance;
import org.wpilib.networktables.PubSubOption;
import org.wpilib.networktables.RawPublisher;

/**
 * Sends the corners of AprilTags straight to a gtsam-localizer on the robot, in its own format, so
 * that no other program has to pass them on. One of these belongs to one camera or secondary feed.
 *
 * <p>The localizer knows cameras by numbers. The robot says which number a camera has, in the
 * integer topic {@code /Localizer/cameraIds/<camera's name>}, from 0 to 15. A camera and its
 * secondary feeds need the same number, as they are the same sensor. Without a number, nothing is
 * sent.
 */
class LocalizerPublisher implements AutoCloseable {
    static final String CORNERS_TYPE = "t195loc.corners";
    static final String CALIBRATION_TYPE = "t195loc.calibration";

    private static final int VERSION = 1;
    private static final int HEADER_SIZE = 64;
    private static final int TAG_SIZE = 56;
    private static final int CALIBRATION_SIZE = 120;
    private static final int MAX_CAMERA = 15;
    private static final int MAX_TAGS = 16;
    private static final int MAX_TAG_ID = 1023;

    /** Flag: the time is not the middle of the exposure. */
    private static final int MIDPOINT_UNKNOWN = 1;

    /**
     * The detector has the center of the first pixel at 0.5, and lens calibrations have it at 0.
     */
    private static final double HALF_PIXEL = 0.5;

    private static final PubSubOption[] EVERY_MESSAGE = {
        PubSubOption.periodic(0.005), PubSubOption.SEND_ALL, PubSubOption.KEEP_DUPLICATES
    };

    private final NetworkTableInstance inst;
    private final IntegerSubscriber cameraId;
    private final PublishTimes cornerTimes;
    private RawPublisher corners;
    private RawPublisher calibration;
    private int calibrationCamera = -1;
    private byte[] sentCalibration;

    /**
     * @param cornerTimes the same for all cameras, as they publish to the same topic
     */
    LocalizerPublisher(NetworkTableInstance inst, String cameraName, PublishTimes cornerTimes) {
        this.inst = inst;
        this.cornerTimes = cornerTimes;
        cameraId = inst.getIntegerTopic("/Localizer/cameraIds/" + cameraName).subscribe(-1);
    }

    /**
     * Sends one result.
     *
     * @param result what PhotonLib gets, with its times on the robot's clock
     * @param source the same result, for what PhotonLib does not get
     * @param time when to say it was published
     * @param tablesOffset NetworkTables' offset to the server's time, if it is connected
     */
    void accept(
            PhotonPipelineResult result,
            CVPipelineResult source,
            long time,
            OptionalLong tablesOffset) {
        long camera = cameraId.get();
        if (camera < 0 || camera > MAX_CAMERA) {
            closePublishers();
            return;
        }
        long sincePong = result.metadata.timeSinceLastPong;
        if (sincePong < 0 || sincePong > PublishTimes.LONGEST_WITHOUT_PONG_NS) return;

        byte[] lens =
                source.inputAndOutputFrame == null
                        ? null
                        : encodeCalibration(
                                (int) camera, source.inputAndOutputFrame.frameStaticProperties);
        if (lens == null) return; // corners say nothing without it
        if (calibration == null || calibrationCamera != camera) {
            if (calibration != null) calibration.close();
            calibration =
                    inst.getRawTopic("/Localizer/camera/" + camera + "/calibration")
                            .publish(CALIBRATION_TYPE);
            calibrationCamera = (int) camera;
            sentCalibration = null;
        }
        if (!Arrays.equals(lens, sentCalibration)) {
            calibration.set(lens);
            sentCalibration = lens;
        }
        if (corners == null) {
            corners = inst.getRawTopic("/Localizer/corners").publish(CORNERS_TYPE, EVERY_MESSAGE);
        }
        var message =
                encodeCorners(
                        result.metadata.captureTimestampNanos,
                        source.getImageCaptureTimestampNanos(),
                        (int) camera,
                        calibrationId(lens),
                        exposureMicros(source.autoExposureStatus),
                        result.targets);
        // Another camera can have published a newer result already. Both must get there.
        synchronized (cornerTimes) {
            corners.set(message, cornerTimes.next(time, tablesOffset));
        }
    }

    /** How long the picture was exposed, 0 if that is not known. */
    static int exposureMicros(Map<String, Object> autoExposureStatus) {
        if (autoExposureStatus == null
                || !(autoExposureStatus.get("exposureUs") instanceof Number exposure)) return 0;
        double us = exposure.doubleValue();
        return us > 0 && us < 1e6 ? (int) Math.round(us) : 0;
    }

    /**
     * @param captured when the picture was taken, on the robot's clock. The camera's stamp is the
     *     start of the readout, which is the end of the exposure with a global shutter.
     * @param exposureId a number that only this exposure has, and all feeds of the camera give it
     */
    static byte[] encodeCorners(
            long captured,
            long exposureId,
            int camera,
            int calibrationId,
            int exposureMicros,
            List<PhotonTrackedTarget> targets) {
        var tags =
                targets.stream()
                        .filter(LocalizerPublisher::isUsable)
                        .sorted(Comparator.comparingDouble((PhotonTrackedTarget t) -> -t.area))
                        .limit(MAX_TAGS)
                        .toList();
        var out =
                ByteBuffer.allocate(HEADER_SIZE + TAG_SIZE * tags.size())
                        .order(ByteOrder.LITTLE_ENDIAN);
        out.put(new byte[] {'T', '5', 'C', 'F'});
        out.putShort((short) VERSION).putShort((short) HEADER_SIZE);
        out.putLong(captured - exposureMicros * 500L);
        out.putLong(exposureId);
        out.putInt(calibrationId);
        out.putInt(exposureMicros);
        out.putInt(exposureMicros > 0 ? 0 : MIDPOINT_UNKNOWN);
        out.putShort((short) camera)
                .putShort((short) 0); // the feed, which is only for people to read
        out.putShort((short) tags.size()).putShort((short) TAG_SIZE);
        out.position(HEADER_SIZE);
        for (var tag : tags) {
            int end = out.position() + TAG_SIZE;
            out.putShort((short) tag.fiducialId).putShort((short) 0); // no noise of its own
            out.putFloat(Float.NaN); // the detector's margin does not get this far
            // As the detector found them: distorted, from the bottom left one on, counterclockwise.
            for (TargetCorner c : tag.detectedCorners) {
                out.putFloat((float) (c.x - HALF_PIXEL)).putFloat((float) (c.y - HALF_PIXEL));
            }
            out.position(end);
        }
        return out.array();
    }

    private static boolean isUsable(PhotonTrackedTarget t) {
        return t.fiducialId >= 0
                && t.fiducialId <= MAX_TAG_ID
                && t.detectedCorners.size() == 4
                && t.detectedCorners.stream()
                        .allMatch(c -> Math.abs(c.x) < 1e5 && Math.abs(c.y) < 1e5);
    }

    /** Null if the camera is not calibrated. */
    static byte[] encodeCalibration(int camera, FrameStaticProperties frame) {
        if (frame == null || frame.cameraCalibration == null) return null;
        return encodeCalibration(
                camera,
                frame.imageWidth,
                frame.imageHeight,
                frame.cameraCalibration.getIntrinsicsArr(),
                frame.cameraCalibration.getDistCoeffsArr());
    }

    /** Null if the numbers make no sense. intrinsics: 3x3, row by row. */
    static byte[] encodeCalibration(
            int camera, int width, int height, double[] intrinsics, double[] distortion) {
        if (intrinsics.length != 9 || distortion.length > 8) return null;
        if (!(intrinsics[0] > 1 && intrinsics[4] > 1)) return null;
        if (!Arrays.stream(intrinsics).allMatch(Double::isFinite)
                || !Arrays.stream(distortion).allMatch(Double::isFinite)) return null;
        var out = ByteBuffer.allocate(CALIBRATION_SIZE).order(ByteOrder.LITTLE_ENDIAN);
        out.put(new byte[] {'T', '5', 'C', 'C'});
        out.putShort((short) VERSION).putShort((short) CALIBRATION_SIZE);
        out.putShort((short) camera).putShort((short) 0);
        out.putInt(0); // the id, once the rest is there
        out.putInt(width).putInt(height);
        for (int i : new int[] {0, 4, 2, 5}) out.putDouble(intrinsics[i] + 0.0); // never -0
        for (double d : distortion) out.putDouble(d + 0.0);
        byte[] message = out.array();
        out.putInt(12, hash(message));
        return message;
    }

    static int calibrationId(byte[] calibrationMessage) {
        return ByteBuffer.wrap(calibrationMessage).order(ByteOrder.LITTLE_ENDIAN).getInt(12);
    }

    /** FNV-1a of what describes the lens. 0 would mean that there is none. */
    private static int hash(byte[] message) {
        int h = 0x811c9dc5;
        for (int i = 16; i < message.length; i++) h = (h ^ (message[i] & 0xff)) * 0x01000193;
        return h == 0 ? 1 : h;
    }

    private void closePublishers() {
        if (corners != null) corners.close();
        if (calibration != null) calibration.close();
        corners = null;
        calibration = null;
    }

    @Override
    public void close() {
        closePublishers();
        cameraId.close();
    }
}
