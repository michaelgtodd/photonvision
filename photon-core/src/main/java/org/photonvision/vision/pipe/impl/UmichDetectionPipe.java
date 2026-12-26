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

package org.photonvision.vision.pipe.impl;

import java.util.List;
import org.photonvision.vision.apriltag.AprilTagFamily;
import org.photonvision.vision.frame.Frame;
import org.photonvision.vision.pipe.CVPipe;
import org.photonvision.vision.pipeline.AprilTagPipelineSettings;
import org.wpilib.vision.apriltag.AprilTagDetection;
import org.wpilib.vision.apriltag.AprilTagDetector;

public class UmichDetectionPipe
        extends CVPipe<Frame, List<AprilTagDetection>, AprilTagPipelineSettings> {
    private AprilTagDetector m_detector = new AprilTagDetector();

    private AprilTagFamily configuredFamily;

    @Override
    protected List<AprilTagDetection> process(Frame frame) {
        var image = frame.processedImage.getMat();
        if (image.empty()) return List.of();
        if (m_detector == null) {
            throw new RuntimeException("UMich detector was released!");
        }

        var detections = m_detector.detect(image);
        if (detections == null || detections.length == 0) {
            return List.of();
        }

        // Unfiltered: AprilTagPipeline applies the decision margin and hamming limits, after it has
        // merged in the other detectors' results and sampled the tags' brightness.
        return List.of(detections);
    }

    /** The quad threshold parameters every UMich-family CPU detector here uses. */
    public static AprilTagDetector.QuadThresholdParameters quadThresholdParameters() {
        var quadParams = new AprilTagDetector.QuadThresholdParameters();
        // Increasing minClusterPixels from the old WPILib default of 5 causes detection
        // problems when decimate > 1.
        quadParams.minClusterPixels = 5;
        // Keep the 2025 defaults so upstream changes don't alter detector behavior.
        quadParams.maxNumMaxima = 10;
        quadParams.criticalAngle = 45 * Math.PI / 180.0;
        quadParams.maxLineFitMSE = 10.0f;
        quadParams.minWhiteBlackDiff = 5;
        quadParams.deglitch = false;
        return quadParams;
    }

    @Override
    public void setParams(AprilTagPipelineSettings settings) {
        var config = new AprilTagDetector.Config();
        config.numThreads = settings.threads;
        config.refineEdges = settings.refineEdges;
        config.quadSigma = (float) settings.blur;
        config.quadDecimate = settings.decimate;

        m_detector.setConfig(config);
        m_detector.setQuadThresholdParameters(quadThresholdParameters());
        if (configuredFamily != settings.tagFamily) {
            m_detector.clearFamilies();
            m_detector.addFamily(settings.tagFamily.getNativeName());
            configuredFamily = settings.tagFamily;
        }

        super.setParams(settings);
    }

    @Override
    public void release() {
        m_detector.close();
        m_detector = null;
    }
}
