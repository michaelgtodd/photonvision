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

package org.photonvision.vision.pipeline;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Random;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.opencv.core.CvType;
import org.opencv.core.Mat;
import org.opencv.core.Point;
import org.opencv.core.Rect;
import org.opencv.core.Scalar;
import org.opencv.imgproc.Imgproc;
import org.photonvision.common.LoadJNI;
import org.photonvision.vision.apriltag.AprilTagFamily;
import org.wpilib.vision.apriltag.AprilTagDetection;

public class TagExposureSamplerTest {
    @BeforeAll
    public static void setup() {
        LoadJNI.loadLibraries();
    }

    /**
     * A 36h11-like tag, axis-aligned: an 8x8-cell black-bordered square with random data bits in
     * the middle 6x6, inside a one-cell white border, on a mid-grey background. Returns the
     * detection corners (the black border's outer edge).
     */
    private static double[] drawTag(Mat img, int x0, int y0, int cell, int white, int black) {
        var rnd = new Random(42);
        Imgproc.rectangle(
                img, new Rect(x0 - cell, y0 - cell, 10 * cell, 10 * cell), new Scalar(white), -1);
        Imgproc.rectangle(img, new Rect(x0, y0, 8 * cell, 8 * cell), new Scalar(black), -1);
        for (int i = 1; i < 7; i++) {
            for (int j = 1; j < 7; j++) {
                if (rnd.nextBoolean()) {
                    Imgproc.rectangle(
                            img,
                            new Rect(x0 + i * cell, y0 + j * cell, cell, cell),
                            new Scalar(white),
                            -1);
                }
            }
        }
        double s = 8 * cell;
        return new double[] {x0, y0, x0 + s, y0, x0 + s, y0 + s, x0, y0 + s};
    }

    private static AprilTagDetection detection(double[] corners) {
        double cx = (corners[0] + corners[4]) / 2;
        double cy = (corners[1] + corners[5]) / 2;
        return new AprilTagDetection("tag36h11", 1, 0, 100, new double[9], cx, cy, corners);
    }

    @Test
    public void measuresWhiteAndBlackBorders() {
        var img = new Mat(480, 640, CvType.CV_8UC1, new Scalar(100));
        var c = drawTag(img, 100, 100, 10, 180, 30);
        var s = TagExposureSampler.sample(img, List.of(detection(c)), AprilTagFamily.kTag36h11);
        assertEquals(1, s.tags());
        assertEquals(180, s.tagWhite(), 0.5);
        assertEquals(30, s.tagBlack(), 0.5);
        assertEquals(0, s.frameClipped(), 1e-9);
        img.release();
    }

    @Test
    public void medianOverTagsAndBrightest() {
        var img = new Mat(480, 640, CvType.CV_8UC1, new Scalar(100));
        var a = drawTag(img, 40, 40, 8, 120, 20);
        var b = drawTag(img, 200, 40, 8, 160, 20);
        var d = drawTag(img, 360, 40, 8, 252, 20);
        var s =
                TagExposureSampler.sample(
                        img,
                        List.of(detection(a), detection(b), detection(d)),
                        AprilTagFamily.kTag36h11);
        assertEquals(3, s.tags());
        assertEquals(160, s.tagWhite(), 0.5);
        assertEquals(252, s.maxTagWhite(), 0.5);
        assertTrue(s.frameClipped() > 0, "the 252 tag's white is in the clipped fraction");
        img.release();
    }

    @Test
    public void skipsTinyAndOffFrameTags() {
        var img = new Mat(480, 640, CvType.CV_8UC1, new Scalar(100));
        var tiny = drawTag(img, 300, 300, 2, 200, 20); // 2 px cells: too small
        // a tag hanging off the left edge: most of its white ring is outside the frame
        double[] off = {-60, 100, 20, 100, 20, 180, -60, 180};
        var s =
                TagExposureSampler.sample(
                        img, List.of(detection(tiny), detection(off)), AprilTagFamily.kTag36h11);
        assertEquals(0, s.tags());
        assertTrue(Double.isNaN(s.tagWhite()));
        assertEquals(100, s.frameMean(), 1.0);
        img.release();
    }

    @Test
    public void rotatedTag() {
        var img = new Mat(480, 640, CvType.CV_8UC1, new Scalar(100));
        var c = drawTag(img, 200, 150, 12, 200, 40);
        // rotate the image 30 degrees about the tag centre, and the corners with it
        double cx = 200 + 48, cy = 150 + 48;
        var m = Imgproc.getRotationMatrix2D(new Point(cx, cy), 30, 1.0);
        var rot = new Mat();
        Imgproc.warpAffine(img, rot, m, img.size(), Imgproc.INTER_NEAREST, 0, new Scalar(100));
        double[] rc = new double[8];
        for (int k = 0; k < 4; k++) {
            double x = c[2 * k], y = c[2 * k + 1];
            rc[2 * k] = m.get(0, 0)[0] * x + m.get(0, 1)[0] * y + m.get(0, 2)[0];
            rc[2 * k + 1] = m.get(1, 0)[0] * x + m.get(1, 1)[0] * y + m.get(1, 2)[0];
        }
        var s = TagExposureSampler.sample(rot, List.of(detection(rc)), AprilTagFamily.kTag36h11);
        assertEquals(1, s.tags());
        assertEquals(200, s.tagWhite(), 0.5);
        assertEquals(40, s.tagBlack(), 0.5);
        img.release();
        rot.release();
        m.release();
    }
}
