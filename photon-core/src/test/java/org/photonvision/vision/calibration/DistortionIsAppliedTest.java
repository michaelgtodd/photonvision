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

package org.photonvision.vision.calibration;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.opencv.core.Mat;
import org.opencv.core.MatOfPoint2f;
import org.opencv.core.MatOfPoint3f;
import org.opencv.core.Point;
import org.opencv.core.Point3;
import org.opencv.core.Size;
import org.photonvision.common.LoadJNI;
import org.photonvision.vision.frame.FrameStaticProperties;
import org.photonvision.vision.opencv.ImageRotationMode;
import org.photonvision.vision.pipe.CVPipe;
import org.photonvision.vision.pipe.impl.ArucoPoseEstimatorPipe;
import org.photonvision.vision.pipe.impl.Calibrate3dPipe;
import org.photonvision.vision.pipe.impl.FindBoardCornersPipe;
import org.photonvision.vision.pipe.impl.MultiTargetPNPPipe;
import org.photonvision.vision.pipe.impl.PoseEstimatorPipeParams;
import org.photonvision.vision.pipe.impl.SolvePNPPipe;
import org.photonvision.vision.pipe.impl.UmichPoseEstimatorPipe;
import org.photonvision.vision.target.TargetCalculations;
import org.photonvision.vision.target.TargetModel;
import org.photonvision.vision.target.TrackedTarget;
import org.wpilib.fields.Field;
import org.wpilib.fields.FieldTag;
import org.wpilib.math.geometry.Pose3d;
import org.wpilib.math.geometry.Rotation3d;
import org.wpilib.math.geometry.Translation3d;
import org.wpilib.vision.apriltag.AprilTagDetection;
import org.wpilib.vision.apriltag.AprilTagPoseEstimate;

/**
 * Everything computed from a calibration must use its lens distortion. Calibrations are saved with
 * the coefficients as one row; WPILib's OpenCV 4.13 solvePnP and projectPoints silently ignore a
 * row.
 *
 * <p>The image points come from the distortion formula written out here, not from OpenCV.
 */
public class DistortionIsAppliedTest {
    private static final double FX = 1371, FY = 1374, CX = 981, CY = 640;
    // A real calibration of one of our AR0234 heads
    private static final double[] OPENCV8 = {
        -0.3175, 0.1357, -0.0001, -0.0002, 0.0345, 0.0632, -0.0677, 0.1275
    };
    private static final double[] OPENCV5 = {-0.38, 0.2, -0.0007, 0.0004, -0.06};
    private static final double TAG = 0.1651;

    @BeforeAll
    public static void init() throws IOException {
        LoadJNI.loadLibraries();
        LoadJNI.forceLoad(LoadJNI.JNITypes.MRCAL);
    }

    private static CameraCalibrationCoefficients calibration(double[] d) {
        return new CameraCalibrationCoefficients(
                new Size(1920, 1200),
                new JsonMatOfDouble(3, 3, new double[] {FX, 0, CX, 0, FY, CY, 0, 0, 1}),
                new JsonMatOfDouble(1, d.length, d),
                new double[0],
                List.of(),
                new Size(7, 7),
                0.025,
                CameraLensModel.LENSMODEL_OPENCV,
                null);
    }

    /** Pixel of a point in the camera's frame (x right, y down, z forward). */
    private static Point project(double[] d, double x, double y, double z) {
        double a = x / z, b = y / z, r2 = a * a + b * b;
        double k4 = d.length == 8 ? d[5] : 0, k5 = d.length == 8 ? d[6] : 0;
        double k6 = d.length == 8 ? d[7] : 0;
        double radial =
                (1 + r2 * (d[0] + r2 * (d[1] + r2 * d[4]))) / (1 + r2 * (k4 + r2 * (k5 + r2 * k6)));
        double u = a * radial + 2 * d[2] * a * b + d[3] * (r2 + 2 * a * a);
        double v = b * radial + d[2] * (r2 + 2 * b * b) + 2 * d[3] * a * b;
        return new Point(u * FX + CX, v * FY + CY);
    }

    private enum Lens {
        OPENCV5(DistortionIsAppliedTest.OPENCV5),
        OPENCV8(DistortionIsAppliedTest.OPENCV8);
        final double[] d;

        Lens(double[] d) {
            this.d = d;
        }
    }

    // A tag near the corner of the image
    private static final double X = 0.6, Y = 0.3, Z = 1.1;

    private static void checkSingleTag(
            CVPipe<AprilTagDetection, AprilTagPoseEstimate, PoseEstimatorPipeParams> pipe,
            Lens lens) {
        double h = TAG / 2;
        double[] corners = new double[8];
        double[][] offsets = {{-h, h}, {h, h}, {h, -h}, {-h, -h}}; // BL BR TR TL
        for (int i = 0; i < 4; i++) {
            var p = project(lens.d, X + offsets[i][0], Y + offsets[i][1], Z);
            corners[2 * i] = p.x;
            corners[2 * i + 1] = p.y;
        }
        var c = project(lens.d, X, Y, Z);
        // Tag square to the camera, before distortion: only a starting point for the estimator
        double[] homography = {FX * h, 0, FX * X + CX * Z, 0, FY * h, FY * Y + CY * Z, 0, 0, Z};
        var detection = new AprilTagDetection("tag36h11", 1, 0, 100, homography, c.x, c.y, corners);
        pipe.setParams(new PoseEstimatorPipeParams(calibration(lens.d), TAG, 50));
        var estimate = pipe.run(detection).output;
        double expected = Math.sqrt(X * X + Y * Y + Z * Z);
        // Either solution of the flat target's ambiguity is at the tag's distance
        assertEquals(expected, estimate.pose1.getTranslation().getNorm(), 0.01);
    }

    @ParameterizedTest
    @EnumSource(Lens.class)
    public void singleTagUmich(Lens lens) {
        checkSingleTag(new UmichPoseEstimatorPipe(), lens);
    }

    @ParameterizedTest
    @EnumSource(Lens.class)
    public void singleTagAruco(Lens lens) {
        checkSingleTag(new ArucoPoseEstimatorPipe(), lens);
    }

    @ParameterizedTest
    @EnumSource(Lens.class)
    public void solvePnp(Lens lens) {
        var model = TargetModel.kAprilTag6p5in_36h11;
        var corners = new ArrayList<Point>();
        for (var p : model.getRealWorldTargetCoordinates().toList()) {
            corners.add(project(lens.d, X + p.x, Y + p.y, Z + p.z));
        }
        var target = new TrackedTarget(corners);
        var pipe = new SolvePNPPipe();
        pipe.setParams(new SolvePNPPipe.SolvePNPPipeParams(calibration(lens.d), model));
        pipe.run(List.of(target));
        var t = target.getBestCameraToTarget3d().getTranslation();
        assertEquals(Z, t.getX(), 0.005);
        assertEquals(-X, t.getY(), 0.005);
        assertEquals(-Y, t.getZ(), 0.005);
    }

    @ParameterizedTest
    @EnumSource(Lens.class)
    public void multiTag(Lens lens) {
        // The camera is at the field's origin looking along +x; both tags face it
        var tagModel = org.photonvision.estimation.TargetModel.kAprilTag36h11;
        var tags = new ArrayList<FieldTag>();
        var targets = new ArrayList<TrackedTarget>();
        var poses =
                List.of(
                        new Pose3d(2.0, 1.1, 0.5, new Rotation3d(0, 0, Math.PI)),
                        new Pose3d(2.4, -1.3, -0.6, new Rotation3d(0, 0, Math.PI)));
        for (int i = 0; i < poses.size(); i++) {
            tags.add(new FieldTag(i + 1, poses.get(i)));
            var corners = new ArrayList<Point>();
            for (Translation3d v : tagModel.getFieldVertices(poses.get(i))) {
                corners.add(project(lens.d, -v.getY(), -v.getZ(), v.getX()));
            }
            var target = new TrackedTarget(corners);
            target.setFiducialId(i + 1);
            targets.add(target);
        }
        var field = new Field("test", "", "", null, 10, 10, "FRC", tags);
        var pipe = new MultiTargetPNPPipe();
        pipe.setParams(
                new MultiTargetPNPPipe.MultiTargetPNPPipeParams(
                        calibration(lens.d), field, tagModel));
        var result = pipe.run(targets).output;
        assertTrue(result.isPresent());
        var best = result.get().estimatedPose.best;
        assertEquals(0, best.getTranslation().getNorm(), 0.01);
        assertEquals(0, Math.toDegrees(best.getRotation().getAngle()), 0.2);
    }

    /** Yaw and pitch, which are reported without 3D mode too. */
    @ParameterizedTest
    @EnumSource(Lens.class)
    public void yawAndPitch(Lens lens) {
        var p = project(lens.d, X, Y, Z);
        var angles =
                TargetCalculations.calculateYawPitch(CX, p.x, FX, CY, p.y, FY, calibration(lens.d));
        assertEquals(Math.toDegrees(Math.atan2(X, Z)), angles.getFirst(), 0.02);
        assertEquals(Math.toDegrees(Math.atan2(-Y, Math.hypot(X, Z))), angles.getSecond(), 0.02);
    }

    /** A calibration from exact corners must report almost no reprojection error. */
    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    public void reportedCalibrationError(boolean useMrCal, @TempDir Path images) {
        if (useMrCal) assumeTrue(LoadJNI.hasLoaded(LoadJNI.JNITypes.MRCAL));
        var views = new ArrayList<FindBoardCornersPipe.FindBoardCornersPipeResult>();
        double[][] tilts = {{0.5, 0}, {-0.5, 0}, {0, 0.5}, {0, -0.5}};
        for (int v = 0; v < 16; v++) {
            double pitch = tilts[v % 4][0], yaw = tilts[v % 4][1];
            double ox = ((v / 4) % 2 == 0 ? -1 : 1) * 0.17, oy = (v / 8 == 0 ? -1 : 1) * 0.08;
            var object = new ArrayList<Point3>();
            var image = new ArrayList<Point>();
            for (int i = 0; i < 49; i++) {
                double x = (i % 7) * 0.025, y = (i / 7) * 0.025;
                object.add(new Point3(x, y, 0));
                double a = x - 0.075, b = y - 0.075;
                image.add(
                        project(
                                OPENCV8,
                                a * Math.cos(yaw) + ox,
                                b * Math.cos(pitch) + oy,
                                0.45 - a * Math.sin(yaw) + b * Math.sin(pitch)));
            }
            var objectMat = new MatOfPoint3f();
            objectMat.fromList(object);
            var imageMat = new MatOfPoint2f();
            imageMat.fromList(image);
            views.add(
                    new FindBoardCornersPipe.FindBoardCornersPipeResult(
                            new Size(1920, 1200), objectMat, imageMat, 0, null));
        }
        var pipe = new Calibrate3dPipe();
        pipe.setParams(new Calibrate3dPipe.CalibratePipeParams(8, 8, 0.025, useMrCal));
        var result =
                pipe.run(
                                new Calibrate3dPipe.CalibrationInput(
                                        views,
                                        new FrameStaticProperties(1920, 1200, 70, null),
                                        images))
                        .output;
        assertEquals(FX, result.getIntrinsicsArr()[0], 15);
        double sum = 0;
        int n = 0;
        for (var observation : result.getObservations()) {
            for (var e : observation.reprojectionErrors) {
                sum += Math.hypot(e.x, e.y);
                n++;
            }
        }
        assertTrue(n > 600, n + " corners");
        assertEquals(0, sum / n, 0.1);
    }

    /** Turning a calibration keeps the saved layout, and moves the tangential terms. */
    @Test
    public void rotatedCalibration() {
        var turned = calibration(OPENCV8).rotateCoefficients(ImageRotationMode.DEG_180_CCW);
        assertEquals(1, turned.distCoeffs.rows);
        assertEquals(8, turned.distCoeffs.cols);
        assertEquals(0.0001, turned.getDistCoeffsArr()[2]);
        assertEquals(0.0002, turned.getDistCoeffsArr()[3]);
        assertEquals(1920 - CX, turned.getIntrinsicsArr()[2]);

        var p = project(OPENCV8, X, Y, Z);
        var angles =
                TargetCalculations.calculateYawPitch(
                        1920 - CX, 1920 - p.x, FX, 1200 - CY, 1200 - p.y, FY, turned);
        assertEquals(-Math.toDegrees(Math.atan2(X, Z)), angles.getFirst(), 0.02);
    }

    @Test
    public void openCvGetsAColumn() {
        Mat d = calibration(OPENCV8).getDistCoeffsMat();
        assertEquals(8, d.rows());
        assertEquals(1, d.cols());
        assertEquals(OPENCV8[7], d.get(7, 0)[0]);
    }
}
