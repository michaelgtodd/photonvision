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

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import org.opencv.core.CvType;
import org.opencv.core.Mat;
import org.opencv.core.Size;
import org.opencv.imgproc.Imgproc;
import org.photonvision.vision.apriltag.AprilTagFamily;
import org.photonvision.vision.pipeline.result.TagExposureSample;
import org.wpilib.vision.apriltag.AprilTagDetection;

/**
 * Measures how bright the AprilTags in a grey frame are. A detection's corners are the outer edge
 * of the tag's black border, which is one cell wide, with a white border one cell wide outside it
 * (the quiet zone every printed tag has). Both are the same for every tag id, so each tag gives a
 * white and a black level independent of its data bits: the medians of the cell centres of the ring
 * just outside the corners and of the ring just inside them.
 */
public final class TagExposureSampler {
    /** Smallest cell, in pixels, worth sampling: below this a cell centre is mostly edge blur. */
    static final double MIN_CELL_PX = 3.0;

    /** Every 8th pixel each way is plenty for the frame mean and the clipped fraction. */
    private static final int FRAME_STEP = 8;

    private TagExposureSampler() {}

    /** Cells across a tag between its corners: the data bits plus the black border both sides. */
    static int cellsAcross(AprilTagFamily family) {
        return family == AprilTagFamily.kTag16h5 ? 6 : 8;
    }

    public static TagExposureSample sample(
            Mat grey, List<AprilTagDetection> detections, AprilTagFamily family) {
        int n = cellsAcross(family);
        var whites = new ArrayList<Double>();
        var blacks = new ArrayList<Double>();
        byte[] px = new byte[1];
        for (var d : detections) {
            double[] c = d.getCorners();
            double side = (dist(c, 0, 1) + dist(c, 1, 2) + dist(c, 2, 3) + dist(c, 3, 0)) / 4.0;
            if (side / n < MIN_CELL_PX) continue;

            var white = new ArrayList<Integer>();
            var black = new ArrayList<Integer>();
            // Cells -1 and n are the white ring outside the corners, 0 and n - 1 the black ring.
            for (int i = -1; i <= n; i++) {
                for (int j = -1; j <= n; j++) {
                    boolean outer = i == -1 || i == n || j == -1 || j == n;
                    boolean inner = !outer && (i == 0 || i == n - 1 || j == 0 || j == n - 1);
                    if (!outer && !inner) continue;
                    double u = (i + 0.5) / n;
                    double v = (j + 0.5) / n;
                    // Bilinear between the corners; outside the quad it extrapolates, which is
                    // close enough to the perspective for a ring half a cell beyond it.
                    double x =
                            (1 - v) * ((1 - u) * c[0] + u * c[2]) + v * ((1 - u) * c[6] + u * c[4]);
                    double y =
                            (1 - v) * ((1 - u) * c[1] + u * c[3]) + v * ((1 - u) * c[7] + u * c[5]);
                    int col = (int) Math.round(x);
                    int row = (int) Math.round(y);
                    if (col < 0 || row < 0 || col >= grey.cols() || row >= grey.rows()) continue;
                    grey.get(row, col, px);
                    (outer ? white : black).add(px[0] & 0xff);
                }
            }
            // Most of the white ring must be in frame, or a tag at the edge reads as dark.
            if (white.size() < 2 * n || black.isEmpty()) continue;
            double w = median(white);
            double b = median(black);
            if (w - b < 8) continue; // no contrast: not something to expose for
            whites.add(w);
            blacks.add(b);
        }

        double[] frame = frameStats(grey);
        if (whites.isEmpty()) {
            return new TagExposureSample(
                    0, Double.NaN, Double.NaN, Double.NaN, frame[0], frame[1], System.nanoTime());
        }
        return new TagExposureSample(
                whites.size(),
                medianD(whites),
                medianD(blacks),
                whites.stream().mapToDouble(Double::doubleValue).max().orElse(Double.NaN),
                frame[0],
                frame[1],
                System.nanoTime());
    }

    /** Mean level and the fraction at 250 or above, from a subsample of the frame. */
    static double[] frameStats(Mat grey) {
        if (grey.empty() || grey.type() != CvType.CV_8UC1) return new double[] {Double.NaN, 0};
        var small = new Mat();
        try {
            Imgproc.resize(
                    grey,
                    small,
                    new Size(
                            Math.max(1, grey.cols() / FRAME_STEP),
                            Math.max(1, grey.rows() / FRAME_STEP)),
                    0,
                    0,
                    Imgproc.INTER_NEAREST);
            byte[] buf = new byte[(int) small.total()];
            small.get(0, 0, buf);
            long sum = 0;
            int clipped = 0;
            for (byte b : buf) {
                int v = b & 0xff;
                sum += v;
                if (v >= 250) clipped++;
            }
            return new double[] {(double) sum / buf.length, (double) clipped / buf.length};
        } finally {
            small.release();
        }
    }

    private static double dist(double[] c, int a, int b) {
        return Math.hypot(c[2 * a] - c[2 * b], c[2 * a + 1] - c[2 * b + 1]);
    }

    private static double median(List<Integer> values) {
        int[] v = values.stream().mapToInt(Integer::intValue).toArray();
        Arrays.sort(v);
        int m = v.length / 2;
        return v.length % 2 == 1 ? v[m] : (v[m - 1] + v[m]) / 2.0;
    }

    private static double medianD(List<Double> values) {
        double[] v = values.stream().mapToDouble(Double::doubleValue).toArray();
        Arrays.sort(v);
        int m = v.length / 2;
        return v.length % 2 == 1 ? v[m] : (v[m - 1] + v[m]) / 2.0;
    }
}
