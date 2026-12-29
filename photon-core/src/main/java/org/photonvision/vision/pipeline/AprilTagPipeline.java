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
import java.util.List;
import java.util.Optional;
import org.photonvision.common.LoadJNI;
import org.photonvision.common.LoadJNI.JNITypes;
import org.photonvision.common.configuration.ConfigProvider;
import org.photonvision.common.dataflow.structures.Packet;
import org.photonvision.common.logging.LogGroup;
import org.photonvision.common.logging.Logger;
import org.photonvision.common.util.math.MathUtils;
import org.photonvision.estimation.TargetModel;
import org.photonvision.jni.GpuAprilTagJNI;
import org.photonvision.targeting.MultiTargetPNPResult;
import org.photonvision.vision.apriltag.AprilTagFamily;
import org.photonvision.vision.apriltag.FarFieldBand;
import org.photonvision.vision.apriltag.FarFieldSearch;
import org.photonvision.vision.apriltag.RoiTracker;
import org.photonvision.vision.frame.Frame;
import org.photonvision.vision.frame.FrameThresholdType;
import org.photonvision.vision.pipe.CVPipe;
import org.photonvision.vision.pipe.impl.AprilTagDetectionGpuPipe;
import org.photonvision.vision.pipe.impl.AprilTagDetectionGpuPipe.AprilTagDetectionGpuPipeParams;
import org.photonvision.vision.pipe.impl.ArucoDetectionPipe;
import org.photonvision.vision.pipe.impl.ArucoPoseEstimatorPipe;
import org.photonvision.vision.pipe.impl.CalculateFPSPipe;
import org.photonvision.vision.pipe.impl.MultiTargetPNPPipe;
import org.photonvision.vision.pipe.impl.MultiTargetPNPPipe.MultiTargetPNPPipeParams;
import org.photonvision.vision.pipe.impl.NapaDetectionPipe;
import org.photonvision.vision.pipe.impl.PoseEstimatorPipeParams;
import org.photonvision.vision.pipe.impl.UmichDetectionPipe;
import org.photonvision.vision.pipe.impl.UmichPoseEstimatorPipe;
import org.photonvision.vision.pipeline.result.CVPipelineResult;
import org.photonvision.vision.target.TrackedTarget;
import org.photonvision.vision.target.TrackedTarget.TargetCalculationParameters;
import org.wpilib.fields.Field;
import org.wpilib.math.geometry.CoordinateSystem;
import org.wpilib.math.geometry.Pose3d;
import org.wpilib.math.geometry.Transform3d;
import org.wpilib.math.util.UnitConversions;
import org.wpilib.vision.apriltag.AprilTagDetection;
import org.wpilib.vision.apriltag.AprilTagPoseEstimate;

public class AprilTagPipeline extends CVPipeline<CVPipelineResult, AprilTagPipelineSettings> {
    private static final Logger logger = new Logger(AprilTagPipeline.class, LogGroup.VisionModule);

    private final UmichDetectionPipe umichDetectionPipe = new UmichDetectionPipe();
    private final ArucoDetectionPipe arucoDetectionPipe = new ArucoDetectionPipe();
    private final NapaDetectionPipe napaDetectionPipe = new NapaDetectionPipe();
    private final UmichPoseEstimatorPipe umichPoseEstimatorPipe = new UmichPoseEstimatorPipe();
    private final ArucoPoseEstimatorPipe arucoPoseEstimatorPipe = new ArucoPoseEstimatorPipe();
    private CVPipe<Frame, List<AprilTagDetection>, AprilTagPipelineSettings> detectionPipe;
    private CVPipe<AprilTagDetection, AprilTagPoseEstimate, PoseEstimatorPipeParams>
            poseEstimatorPipe;
    // The GPU detector (photon-gpu on a Jetson); created on first use, kept for the pipeline's life
    private AprilTagDetectionGpuPipe gpuDetectionPipe = null;
    private boolean useGpuDetector = false;

    // Tiers 2 and 3 (see docs/apriltag-rate-plan.md in jetson-gmsl-quad-ar0234): a background
    // full-resolution search of the far-field band seeds a per-frame full-resolution ROI
    // re-detection of tags the main detector did not see.
    private FarFieldSearch farFieldSearch = null;
    private RoiTracker roiTracker = null;
    private long tierSeq = 0;
    private long lastTierLogNanos = 0;

    private final MultiTargetPNPPipe multiTagPNPPipe = new MultiTargetPNPPipe();
    private final CalculateFPSPipe calculateFPSPipe = new CalculateFPSPipe();

    private static final FrameThresholdType PROCESSING_TYPE = FrameThresholdType.GREYSCALE;

    public AprilTagPipeline() {
        super(PROCESSING_TYPE);
        settings = new AprilTagPipelineSettings();
    }

    public AprilTagPipeline(AprilTagPipelineSettings settings) {
        super(PROCESSING_TYPE);
        this.settings = settings;
    }

    @Override
    protected void setPipeParamsImpl() {
        // Sanitize thread count - not supported to have fewer than 1 threads.
        settings.threads = Math.max(1, settings.threads);

        detectionPipe =
                switch (settings.algorithm) {
                    case Umich -> umichDetectionPipe;
                    case Aruco -> arucoDetectionPipe;
                    case Napa ->
                            LoadJNI.hasLoaded(JNITypes.NAPA)
                                    ? napaDetectionPipe
                                    : umichDetectionPipe;
                };
        detectionPipe.setParams(settings);

        // The GPU detector and the far-field tiers belong to the UMich algorithm. NAPA has its own
        // small-tag settings, so they do not apply to it or to ArUco. They do apply when NAPA
        // could not be loaded and UMich runs in its place.
        boolean umich = detectionPipe == umichDetectionPipe;
        var quadParams = UmichDetectionPipe.quadThresholdParameters();
        if (umich && settings.farFieldEnabled) {
            if (farFieldSearch == null)
                farFieldSearch = new FarFieldSearch(getClass().getSimpleName());
            farFieldSearch.configure(
                    settings.tagFamily.getNativeName(), settings.farFieldThreads, quadParams);
        }
        if (umich && settings.roiTrackEnabled) {
            if (roiTracker == null) roiTracker = new RoiTracker();
            roiTracker.configure(settings.tagFamily.getNativeName(), 1, quadParams);
        }

        // GPU detector: only when asked for and the native library is installed; otherwise the
        // CPU detector above stays in use and the setting is a no-op.
        useGpuDetector = umich && settings.gpuDetector && GpuAprilTagJNI.isAvailable();
        if (useGpuDetector) {
            if (gpuDetectionPipe == null) gpuDetectionPipe = new AprilTagDetectionGpuPipe();
            gpuDetectionPipe.setParams(
                    new AprilTagDetectionGpuPipeParams(
                            settings.tagFamily,
                            settings.decimate,
                            settings.threads,
                            settings.gpuMinWhiteBlackDiff,
                            settings.gpuMinBlobSize,
                            settings.refineEdges,
                            0.25f,
                            settings.gpuFullResolution));
        }

        var calibration = frameStaticProperties.cameraCalibration;
        var cameraMatrix = calibration == null ? null : calibration.getCameraIntrinsicsMat();
        if (cameraMatrix == null || cameraMatrix.rows() == 0) {
            poseEstimatorPipe = null;
            return;
        }

        boolean isTag16h5 = settings.tagFamily == AprilTagFamily.kTag16h5;
        double tagWidth = UnitConversions.inchesToMeters(isTag16h5 ? 6 : 6.5);
        var tagModel = isTag16h5 ? TargetModel.kAprilTag16h5 : TargetModel.kAprilTag36h11;
        poseEstimatorPipe =
                switch (settings.algorithm) {
                    case Umich, Napa -> umichPoseEstimatorPipe;
                    case Aruco -> arucoPoseEstimatorPipe;
                };
        poseEstimatorPipe.setParams(
                new PoseEstimatorPipeParams(calibration, tagWidth, settings.numIterations));

        var field = ConfigProvider.getInstance().getConfig().getFieldLayout();
        multiTagPNPPipe.setParams(new MultiTargetPNPPipeParams(calibration, field, tagModel));
    }

    /**
     * Tier 2 (far-field band, background) and tier 3 (ROI re-detection, this frame), merged with
     * the main detector's results: an id re-detected at full resolution replaces the main
     * detector's version; ids only tier 3 found are added.
     */
    private List<AprilTagDetection> runTiers(
            Frame frame, AprilTagPipelineSettings settings, List<AprilTagDetection> tier1) {
        if (detectionPipe != umichDetectionPipe) return tier1;
        if (!settings.farFieldEnabled && !settings.roiTrackEnabled) return tier1;
        var grey = frame.processedImage.getMat();
        if (grey.empty()) return tier1;
        long seq = ++tierSeq;

        List<AprilTagDetection> seeds = List.of();
        if (settings.farFieldEnabled && farFieldSearch != null) {
            var band =
                    FarFieldBand.fromFractions(
                            grey.cols(),
                            grey.rows(),
                            settings.farFieldBandTop,
                            settings.farFieldBandBottom);
            var cal = frameStaticProperties.cameraCalibration;
            if (settings.farFieldAutoBand && cal != null) {
                var k = cal.getCameraIntrinsicsMat();
                if (k != null && k.rows() > 0) {
                    band =
                            FarFieldBand.fromMount(
                                    grey.cols(),
                                    grey.rows(),
                                    k.get(1, 1)[0],
                                    k.get(1, 2)[0],
                                    settings.mountHeightMeters,
                                    settings.mountPitchDegrees,
                                    settings.farFieldMinDistanceMeters,
                                    settings.tagHeightMinMeters,
                                    settings.tagHeightMaxMeters,
                                    settings.tiltMarginDegrees,
                                    32);
                }
            }
            double interval = settings.farFieldRateHz > 0 ? 1.0 / settings.farFieldRateHz : 1.0;
            farFieldSearch.offer(grey, band, settings.farFieldUpsample, seq, interval);
            seeds = farFieldSearch.takeResults();
        }

        if (!settings.roiTrackEnabled || roiTracker == null) {
            // Without tier 3 the far-field results are used as they are (older frame)
            if (seeds.isEmpty()) return tier1;
            return merge(tier1, seeds);
        }

        var params =
                new RoiTracker.Params(
                        settings.roiMargin,
                        settings.roiPadPx,
                        settings.roiMaxCount,
                        settings.roiMaxMisses,
                        settings.roiUpsample);
        var tier3 = roiTracker.update(grey, seq, tier1, seeds, params);

        long now = System.nanoTime();
        if (now - lastTierLogNanos > 30_000_000_000L) {
            lastTierLogNanos = now;
            logger.info(
                    "tiers: main "
                            + tier1.size()
                            + ", far-field seeds "
                            + seeds.size()
                            + " (last search "
                            + (farFieldSearch != null
                                    ? String.format("%.1f", farFieldSearch.lastSearchMillis())
                                    : "-")
                            + " ms), roi "
                            + tier3.size()
                            + " of "
                            + roiTracker.trackCount()
                            + " tracked");
        }
        return merge(tier1, tier3);
    }

    /**
     * Detections from {@code fullRes} replace same-id entries of {@code base}; others are added.
     */
    private static List<AprilTagDetection> merge(
            List<AprilTagDetection> base, List<AprilTagDetection> fullRes) {
        if (fullRes.isEmpty()) return base;
        var out = new ArrayList<AprilTagDetection>(base.size() + fullRes.size());
        var replaced = new java.util.HashSet<Integer>();
        for (var d : fullRes) replaced.add(d.getId());
        for (var d : base) if (!replaced.contains(d.getId())) out.add(d);
        out.addAll(fullRes);
        return out;
    }

    /**
     * The detections that pass the pipeline's decision margin and hamming limits, whichever
     * detector or tier they came from. ArUco reports neither, so its detections all pass.
     */
    private static List<AprilTagDetection> filterDetections(
            List<AprilTagDetection> detections, AprilTagPipelineSettings settings) {
        if (settings.algorithm == FiducialAlgorithm.Aruco) return detections;
        var accepted = new ArrayList<AprilTagDetection>(detections.size());
        for (var detection : detections) {
            if (detection.getDecisionMargin() < settings.decisionMargin) continue;
            if (detection.getHamming() > settings.hammingDist) continue;
            accepted.add(detection);
        }
        return accepted;
    }

    @Override
    protected CVPipelineResult process(Frame frame, AprilTagPipelineSettings settings) {
        if (frame.type != FrameThresholdType.GREYSCALE) {
            // We asked for a GREYSCALE frame, but didn't get one -- best we can do is give up.
            return new CVPipelineResult(frame.sequenceID, 0, 0, List.of(), frame);
        }

        var detectionResult =
                useGpuDetector
                        ? gpuDetectionPipe.run(frame.processedImage)
                        : detectionPipe.run(frame);
        long pipeNanosElapsed = detectionResult.nanosElapsed;
        // Everything the detectors decoded; the exposure sampler below needs the dim tags that the
        // decision-margin filter drops.
        var decodedDetections = runTiers(frame, settings, detectionResult.output);
        var detections = filterDetections(decodedDetections, settings);
        List<TrackedTarget> targetList = new ArrayList<>(detections.size());
        var targetParams =
                new TargetCalculationParameters(
                        false, null, null, null, null, frameStaticProperties);

        boolean solvePNP = settings.solvePNPEnabled && poseEstimatorPipe != null;
        if (!solvePNP || settings.doMultiTarget) {
            for (var detection : detections) {
                targetList.add(new TrackedTarget(detection, null, targetParams));
            }
        }

        Optional<MultiTargetPNPResult> multiTagResult = Optional.empty();
        if (solvePNP && settings.doMultiTarget) {
            var multiTagOutput = multiTagPNPPipe.run(targetList);
            pipeNanosElapsed += multiTagOutput.nanosElapsed;
            multiTagResult = multiTagOutput.output;
            targetList.forEach(TrackedTarget::release);
            targetList.clear();
        }

        if (solvePNP) {
            var multiTag = multiTagResult.orElse(null);
            var field = ConfigProvider.getInstance().getConfig().getFieldLayout();

            for (var detection : detections) {
                AprilTagPoseEstimate pose = null;
                if (settings.doSingleTargetAlways
                        || multiTag == null
                        || !multiTag.fiducialIDsUsed.contains((short) detection.getId())) {
                    var poseResult = poseEstimatorPipe.run(detection);
                    pipeNanosElapsed += poseResult.nanosElapsed;
                    pose = poseResult.output;
                }
                if (pose == null && multiTag != null) {
                    pose = estimatePoseFromField(detection.getId(), multiTag, field);
                }

                var target = new TrackedTarget(detection, pose, targetParams);
                target.setBestCameraToTarget3d(
                        MathUtils.convertOpenCVtoPhotonTransform(target.getBestCameraToTarget3d()));
                target.setAltCameraToTarget3d(
                        MathUtils.convertOpenCVtoPhotonTransform(target.getAltCameraToTarget3d()));
                targetList.add(target);
            }
        }

        if (targetList.size() > Packet.MAX_ARRAY_LEN) {
            logger.error(
                    "We have "
                            + targetList.size()
                            + " targets! Arbitrarily dropping some on the floor");
            targetList = targetList.subList(0, Packet.MAX_ARRAY_LEN);
        }

        var fps = calculateFPSPipe.run(null).output;
        var result =
                new CVPipelineResult(
                        frame.sequenceID, pipeNanosElapsed, fps, targetList, multiTagResult, frame);

        if (!decodedDetections.isEmpty()) {
            var all = new ArrayList<CVPipelineResult.Detection>(decodedDetections.size());
            for (var d : decodedDetections) {
                all.add(
                        new CVPipelineResult.Detection(
                                d.getId(),
                                d.getHamming(),
                                d.getDecisionMargin(),
                                detections.contains(d),
                                d.getCorners()));
            }
            result.detections = all;
        }

        // Tag-aware auto exposure (TagAwareExposureController) measures the tags a few times a
        // second; only the settings say whether the camera can use it, the controller checks that.
        if (settings.cameraAutoExposure && settings.cameraTagAwareExposure) {
            long now = System.nanoTime();
            if (now - lastExposureSampleNanos >= EXPOSURE_SAMPLE_NANOS) {
                lastExposureSampleNanos = now;
                // Every detection that decoded cleanly, not only those past the decision-margin
                // filter: a dim tag has a low margin, and it is exactly the one to brighten.
                var decoded = new ArrayList<AprilTagDetection>();
                for (var d : decodedDetections) {
                    if (d.getHamming() <= settings.hammingDist) decoded.add(d);
                }
                result.tagExposureSample =
                        TagExposureSampler.sample(
                                frame.processedImage.getMat(), decoded, settings.tagFamily);
            }
        }
        return result;
    }

    private static final long EXPOSURE_SAMPLE_NANOS = 100_000_000L;
    private long lastExposureSampleNanos = 0;

    private static AprilTagPoseEstimate estimatePoseFromField(
            int tagId, MultiTargetPNPResult multiTag, Field field) {
        var tagPose = field.getTagPose(tagId);
        if (tagPose.isEmpty()) return null;

        var camToTag =
                new Transform3d(new Pose3d().plus(multiTag.estimatedPose.best), tagPose.get());
        // Match the UMich pose estimator's convention: EDN with tag Z pointing inward.
        // TrackedTarget reverses the tag Z correction when it builds the OpenCV pose.
        var detectorPose =
                MathUtils.convertApriltagtoOpenCV(
                        CoordinateSystem.convert(
                                camToTag, CoordinateSystem.NWU(), CoordinateSystem.EDN()));
        return new AprilTagPoseEstimate(detectorPose, detectorPose, 0, 0);
    }

    @Override
    public void release() {
        umichDetectionPipe.release();
        arucoDetectionPipe.release();
        if (gpuDetectionPipe != null) gpuDetectionPipe.release();
        if (farFieldSearch != null) farFieldSearch.close();
        if (roiTracker != null) roiTracker.close();
        napaDetectionPipe.release();
        umichPoseEstimatorPipe.release();
        arucoPoseEstimatorPipe.release();
        multiTagPNPPipe.release();
        calculateFPSPipe.release();
        super.release();
    }
}
