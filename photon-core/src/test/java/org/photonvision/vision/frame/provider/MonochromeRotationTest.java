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

package org.photonvision.vision.frame.provider;

import static org.junit.jupiter.api.Assertions.*;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.opencv.core.CvType;
import org.opencv.core.Mat;
import org.opencv.imgproc.Imgproc;
import org.photonvision.common.LoadJNI;
import org.photonvision.vision.frame.Frame;
import org.photonvision.vision.frame.FrameStaticProperties;
import org.photonvision.vision.frame.FrameThresholdType;
import org.photonvision.vision.opencv.CVMat;
import org.photonvision.vision.opencv.ImageRotationMode;

/**
 * Rotation of monochrome frames whose colour image is a second header on the grey pixels, as
 * USBFrameProvider's Y16 newest-frame capture and SecondaryFrameProvider produce them. Rotating
 * both headers rotated the shared pixels twice, so 180 degrees (an in-place flip) cancelled out.
 */
public class MonochromeRotationTest {
    private static final int W = 8, H = 4;

    @BeforeAll
    public static void init() {
        LoadJNI.loadLibraries();
    }

    /** Pixel (r, c) holds r * W + c, so every position is distinguishable. */
    private static Mat pattern() {
        var m = new Mat(H, W, CvType.CV_8UC1);
        var data = new byte[W * H];
        for (int i = 0; i < data.length; i++) data[i] = (byte) i;
        m.put(0, 0, data);
        return m;
    }

    private static int px(Mat m, int r, int c) {
        return (int) m.get(r, c)[0];
    }

    /** Hands out one frame per get(), built the way the monochrome providers build theirs. */
    private static class MonoProvider extends CpuImageProcessor {
        final boolean sharedBuffer;

        MonoProvider(boolean sharedBuffer) {
            this.sharedBuffer = sharedBuffer;
        }

        @Override
        CapturedFrame getInputMat() {
            var grey = pattern();
            Mat color;
            if (sharedBuffer) {
                color = grey.submat(0, grey.rows(), 0, grey.cols());
            } else {
                color = new Mat();
                Imgproc.cvtColor(grey, color, Imgproc.COLOR_GRAY2BGR);
            }
            var props = new FrameStaticProperties(W, H, 70, null);
            return new CapturedFrame(new CVMat(color), new CVMat(grey), props, 1);
        }

        @Override
        protected boolean checkCameraConnected() {
            return true;
        }

        @Override
        public String getName() {
            return "MonoProvider";
        }

        @Override
        public void release() {}
    }

    private static Frame frame(boolean shared, ImageRotationMode rotation) {
        var p = new MonoProvider(shared);
        p.requestFrameThresholdType(FrameThresholdType.GREYSCALE);
        p.requestFrameRotation(rotation);
        return p.get();
    }

    @Test
    public void sharedBufferRotates180() {
        try (var f = frame(true, ImageRotationMode.DEG_180_CCW)) {
            Mat color = f.colorImage.getMat(), grey = f.processedImage.getMat();
            assertEquals(W, color.cols());
            assertEquals(H, color.rows());
            // the top-left pixel is the original bottom-right one, in both images
            assertEquals(px(pattern(), H - 1, W - 1), px(color, 0, 0));
            assertEquals(px(pattern(), H - 1, W - 1), px(grey, 0, 0));
            assertEquals(px(pattern(), 0, 0), px(color, H - 1, W - 1));
        }
    }

    @Test
    public void sharedBufferRotates90() {
        try (var f = frame(true, ImageRotationMode.DEG_90_CCW)) {
            Mat color = f.colorImage.getMat(), grey = f.processedImage.getMat();
            assertEquals(H, color.cols());
            assertEquals(W, color.rows());
            // counter-clockwise: the new top-left is the original top-right
            assertEquals(px(pattern(), 0, W - 1), px(color, 0, 0));
            assertEquals(px(pattern(), 0, W - 1), px(grey, 0, 0));
        }
    }

    @Test
    public void sharedBufferUnrotated() {
        try (var f = frame(true, ImageRotationMode.DEG_0)) {
            assertEquals(px(pattern(), 0, 0), px(f.colorImage.getMat(), 0, 0));
            assertEquals(px(pattern(), H - 1, W - 1), px(f.processedImage.getMat(), H - 1, W - 1));
        }
    }

    @Test
    public void separateBuffersRotate180() {
        // a colour image of its own (cscore Y16 path): both images rotate, once each
        try (var f = frame(false, ImageRotationMode.DEG_180_CCW)) {
            assertEquals(px(pattern(), H - 1, W - 1), (int) f.colorImage.getMat().get(0, 0)[0]);
            assertEquals(px(pattern(), H - 1, W - 1), px(f.processedImage.getMat(), 0, 0));
        }
    }
}
