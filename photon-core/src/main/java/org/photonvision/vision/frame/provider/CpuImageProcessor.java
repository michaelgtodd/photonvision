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

import org.opencv.core.Mat;
import org.photonvision.common.util.numbers.IntegerCouple;
import org.photonvision.vision.frame.Frame;
import org.photonvision.vision.frame.FrameProvider;
import org.photonvision.vision.frame.FrameStaticProperties;
import org.photonvision.vision.frame.FrameThresholdType;
import org.photonvision.vision.opencv.CVMat;
import org.photonvision.vision.opencv.ImageRotationMode;
import org.photonvision.vision.pipe.impl.GrayscalePipe;
import org.photonvision.vision.pipe.impl.HSVPipe;
import org.photonvision.vision.pipe.impl.RotateImagePipe;

public abstract class CpuImageProcessor extends FrameProvider {
    protected static class CapturedFrame {
        CVMat colorImage;
        // For monochrome sources: the 8-bit grey image the colour image was made from, so a
        // greyscale pipeline need not convert BGR back to grey. May be null.
        CVMat greyImage;
        FrameStaticProperties staticProps;
        long captureTimestamp;

        public CapturedFrame(
                CVMat colorImage, FrameStaticProperties staticProps, long captureTimestampNanos) {
            this(colorImage, null, staticProps, captureTimestampNanos);
        }

        public CapturedFrame(
                CVMat colorImage,
                CVMat greyImage,
                FrameStaticProperties staticProps,
                long captureTimestampNanos) {
            this.colorImage = colorImage;
            this.greyImage = greyImage;
            this.staticProps = staticProps;
            this.captureTimestamp = captureTimestampNanos;
        }
    }

    private final HSVPipe m_hsvPipe = new HSVPipe();
    private final RotateImagePipe m_rImagePipe = new RotateImagePipe();
    private final GrayscalePipe m_grayPipe = new GrayscalePipe();
    FrameThresholdType m_processType;
    boolean m_blockForFrames = true;

    private final Object m_mutex = new Object();

    abstract CapturedFrame getInputMat();

    public CpuImageProcessor() {
        m_hsvPipe.setParams(
                new HSVPipe.HSVParams(
                        new IntegerCouple(0, 180),
                        new IntegerCouple(0, 255),
                        new IntegerCouple(0, 255),
                        false));
    }

    @Override
    public final Frame get() {
        var input = getInputMat();

        boolean rotated = m_rImagePipe.getParams().rotation() != ImageRotationMode.DEG_0;
        if (input.greyImage != null && rotated) {
            Mat color = input.colorImage.getMat();
            Mat grey = input.greyImage.getMat();
            if (!color.empty() && color.dataAddr() == grey.dataAddr()) {
                // The colour image is a second header on the grey pixels (Y16 newest-frame capture
                // and secondary feeds). Rotating both would rotate the shared pixels twice, and a
                // 180-degree rotation is an in-place flip, so it cancelled itself out. Rotate the
                // grey image once and point the colour header at the result.
                m_rImagePipe.run(grey);
                input.colorImage.release();
                input.colorImage = new CVMat(grey.submat(0, grey.rows(), 0, grey.cols()));
            } else {
                m_rImagePipe.run(color);
                m_rImagePipe.run(grey);
            }
        } else {
            m_rImagePipe.run(input.colorImage.getMat());
        }

        CVMat outputMat = null;
        if (!input.colorImage.getMat().empty()) {
            if (m_processType == FrameThresholdType.HSV) {
                var hsvResult = m_hsvPipe.run(input.colorImage.getMat());
                outputMat = new CVMat(hsvResult.output);
            } else if (m_processType == FrameThresholdType.GREYSCALE) {
                if (input.greyImage != null) {
                    // monochrome source: the grey image is the source of truth, no conversion
                    outputMat = input.greyImage;
                    input.greyImage = null;
                } else {
                    var result = m_grayPipe.run(input.colorImage.getMat());
                    outputMat = new CVMat(result.output);
                }
            } else {
                outputMat = new CVMat();
            }

            ++sequenceID;
        } else {
            System.out.println("Input was empty!");
            outputMat = new CVMat();
        }

        if (input.greyImage != null) {
            input.greyImage.release();
            input.greyImage = null;
        }

        return new Frame(
                sequenceID,
                input.colorImage,
                outputMat,
                m_processType,
                input.captureTimestamp,
                input.staticProps != null
                        ? input.staticProps.rotate(m_rImagePipe.getParams().rotation())
                        : input.staticProps);
    }

    @Override
    public void requestFrameThresholdType(FrameThresholdType type) {
        synchronized (m_mutex) {
            this.m_processType = type;
        }
    }

    @Override
    public void requestFrameRotation(ImageRotationMode rotationMode) {
        synchronized (m_mutex) {
            m_rImagePipe.setParams(new RotateImagePipe.RotateImageParams(rotationMode));
        }
    }

    /** Ask the camera to rotate frames it outputs */
    public void requestHsvSettings(HSVPipe.HSVParams params) {
        synchronized (m_mutex) {
            m_hsvPipe.setParams(params);
        }
    }

    @Override
    public void requestFrameCopies(boolean copyInput, boolean copyOutput) {
        // We don't actually do zero-copy, so this method is a no-op
    }

    @Override
    public void requestBlockForFrames(boolean blockForFrames) {
        synchronized (m_mutex) {
            this.m_blockForFrames = blockForFrames;
        }
    }
}
