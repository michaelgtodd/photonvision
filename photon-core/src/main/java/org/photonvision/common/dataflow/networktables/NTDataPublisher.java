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

import java.util.List;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.function.Supplier;
import org.photonvision.common.configuration.ConfigProvider;
import org.photonvision.common.dataflow.CVPipelineResultConsumer;
import org.photonvision.common.logging.LogGroup;
import org.photonvision.common.logging.Logger;
import org.photonvision.common.networktables.NTTopicSet;
import org.photonvision.common.recording.MatchRecorder;
import org.photonvision.targeting.PhotonPipelineResult;
import org.photonvision.vision.pipeline.result.CVPipelineResult;
import org.photonvision.vision.pipeline.result.CalibrationPipelineResult;
import org.photonvision.vision.target.TrackedTarget;
import org.wpilib.math.geometry.Transform3d;
import org.wpilib.networktables.NetworkTable;
import org.wpilib.networktables.NetworkTableEvent;
import org.wpilib.networktables.NetworkTablesJNI;

public class NTDataPublisher implements CVPipelineResultConsumer {
    private final Logger logger = new Logger(NTDataPublisher.class, LogGroup.General);

    private final NetworkTable rootTable = NetworkTablesManager.getInstance().kRootTable;

    private final NTTopicSet ts = new NTTopicSet();
    private LocalizerPublisher localizer;
    private final PublishTimes resultTimes = new PublishTimes();
    // all cameras publish to the same topic
    private static final PublishTimes cornerTimes = new PublishTimes();
    private volatile String cameraNickname;

    NTDataChangeListener pipelineIndexListener;
    private final Supplier<Integer> pipelineIndexSupplier;
    private final Consumer<Integer> pipelineIndexConsumer;

    NTDataChangeListener driverModeListener;
    private final BooleanSupplier driverModeSupplier;
    private final Consumer<Boolean> driverModeConsumer;

    NTDataChangeListener fpsLimitListener;
    private final Consumer<Integer> fpsLimitConsumer;
    private final Supplier<Integer> fpsLimitSupplier;

    NTDataChangeListener isEnabledListener;
    private final Consumer<Boolean> isEnabledConsumer;
    private final BooleanSupplier enabledSupplier;

    public NTDataPublisher(
            String cameraNickname,
            Supplier<Integer> pipelineIndexSupplier,
            Consumer<Integer> pipelineIndexConsumer,
            BooleanSupplier driverModeSupplier,
            Consumer<Boolean> driverModeConsumer,
            Supplier<Integer> fpsLimitSupplier,
            Consumer<Integer> fpsLimitConsumer,
            BooleanSupplier enabledSupplier,
            Consumer<Boolean> isEnabledConsumer) {
        this.pipelineIndexSupplier = pipelineIndexSupplier;
        this.pipelineIndexConsumer = pipelineIndexConsumer;
        this.driverModeSupplier = driverModeSupplier;
        this.driverModeConsumer = driverModeConsumer;
        this.fpsLimitSupplier = fpsLimitSupplier;
        this.fpsLimitConsumer = fpsLimitConsumer;
        this.enabledSupplier = enabledSupplier;
        this.isEnabledConsumer = isEnabledConsumer;

        updateCameraNickname(cameraNickname);
        updateEntries();
    }

    private void onPipelineIndexChange(NetworkTableEvent entryNotification) {
        var newIndex = (int) entryNotification.valueData.value.getInteger();
        var originalIndex = pipelineIndexSupplier.get();

        // ignore indexes below 0
        if (newIndex < 0) {
            ts.pipelineIndexPublisher.set(originalIndex);
            return;
        }

        if (newIndex == originalIndex) {
            logger.debug("Pipeline index is already " + newIndex);
            return;
        }

        pipelineIndexConsumer.accept(newIndex);
        var setIndex = pipelineIndexSupplier.get();
        if (newIndex != setIndex) { // set failed
            ts.pipelineIndexPublisher.set(setIndex);
            // TODO: Log
        }
        logger.debug("Set pipeline index to " + newIndex);
    }

    private void onDriverModeChange(NetworkTableEvent entryNotification) {
        var newDriverMode = entryNotification.valueData.value.getBoolean();
        var originalDriverMode = driverModeSupplier.getAsBoolean();

        if (newDriverMode == originalDriverMode) {
            logger.debug("Driver mode is already " + newDriverMode);
            return;
        }

        driverModeConsumer.accept(newDriverMode);
        logger.debug("Set driver mode to " + newDriverMode);
    }

    private void onFPSLimitChange(NetworkTableEvent entryNotification) {
        var newFPSLimit = (int) entryNotification.valueData.value.getInteger();
        var originalFPSLimit = fpsLimitSupplier.get();

        if (newFPSLimit == originalFPSLimit) {
            logger.debug("FPS limit is already " + newFPSLimit);
            return;
        }

        fpsLimitConsumer.accept(newFPSLimit);
        logger.debug("Set FPS limit to " + newFPSLimit);
    }

    private void onEnabledChange(NetworkTableEvent entryNotification) {
        var newEnabled = entryNotification.valueData.value.getBoolean();
        var originalEnabled = enabledSupplier.getAsBoolean();

        if (newEnabled == originalEnabled) {
            logger.debug("Enabled value is already " + newEnabled);
            return;
        }

        isEnabledConsumer.accept(newEnabled);
        logger.debug("Set is enabled to " + newEnabled);
    }

    private void removeEntries() {
        if (pipelineIndexListener != null) pipelineIndexListener.remove();
        if (driverModeListener != null) driverModeListener.remove();
        ts.removeEntries();
    }

    private void updateEntries() {
        if (pipelineIndexListener != null) pipelineIndexListener.remove();
        if (driverModeListener != null) driverModeListener.remove();
        if (fpsLimitListener != null) fpsLimitListener.remove();

        ts.updateEntries();

        pipelineIndexListener =
                new NTDataChangeListener(
                        ts.subTable.getInstance(),
                        ts.pipelineIndexRequestSub,
                        this::onPipelineIndexChange);

        driverModeListener =
                new NTDataChangeListener(
                        ts.subTable.getInstance(),
                        ts.driverModeSubscriber,
                        this::onDriverModeChange);

        fpsLimitListener =
                new NTDataChangeListener(
                        ts.subTable.getInstance(), ts.fpsLimitSubscriber, this::onFPSLimitChange);

        isEnabledListener =
                new NTDataChangeListener(
                        ts.subTable.getInstance(), ts.enabledSubscriber, this::onEnabledChange);
    }

    public void updateCameraNickname(String newCameraNickname) {
        cameraNickname = newCameraNickname;
        removeEntries();
        ts.subTable = rootTable.getSubTable(newCameraNickname);
        updateEntries();
        synchronized (this) {
            if (localizer != null) localizer.close();
            localizer =
                    new LocalizerPublisher(rootTable.getInstance(), newCameraNickname, cornerTimes);
        }
    }

    @Override
    public void accept(CVPipelineResult result) {
        CVPipelineResult acceptedResult;
        if (result instanceof CalibrationPipelineResult)
            // If the data is from a calibration pipeline, override the list of targets to be null
            // to prevent the data from being sent and continue to post blank/zero data to the
            // network tables
            acceptedResult =
                    new CVPipelineResult(
                            result.sequenceID,
                            result.processingNanos,
                            result.fps,
                            List.of(),
                            result.inputAndOutputFrame);
        else acceptedResult = result;
        var sync = NetworkTablesManager.getInstance().getTimeSync();
        long now = NetworkTablesJNI.now();
        // Everything that comes from this result is published with the same time. The states of
        // the camera further down are not: they are also published from elsewhere.
        long time = resultTimes.next(now + sync.tablesCorrection(), sync.tablesOffset());

        // Transform the metadata timestamps from the local wpi::nt::Now timebase to the Time Sync
        // Server's timebase. Timestamps are published in nanoseconds.
        var simplified =
                new PhotonPipelineResult(
                        acceptedResult.sequenceID,
                        result.getImageCaptureTimestampNanos() + sync.offset(),
                        now + sync.offset(),
                        sync.sincePong(),
                        TrackedTarget.simpleFromTrackedTargets(acceptedResult.targets),
                        acceptedResult.multiTagResult);

        // random guess at size of the array
        ts.resultPublisher.set(simplified, 1024, time);
        synchronized (this) { // the name can change meanwhile
            // this one has the time also while calibrating
            localizer.accept(simplified, result, time, sync.tablesOffset());
        }
        var recorder = MatchRecorder.get();
        if (recorder != null) recorder.result(cameraNickname, simplified, result);
        if (ConfigProvider.getInstance().getConfig().getNetworkConfig().shouldPublishProto) {
            ts.protoResultPublisher.set(simplified, time);
        }

        ts.pipelineIndexPublisher.set(pipelineIndexSupplier.get());
        ts.driverModePublisher.set(driverModeSupplier.getAsBoolean());
        ts.fpsLimitPublisher.set(fpsLimitSupplier.get());
        ts.enabledPublisher.set(enabledSupplier.getAsBoolean());
        ts.latencyMillisEntry.set(acceptedResult.getLatencyMillis(), time);
        ts.fpsEntry.set(acceptedResult.fps, time);
        ts.hasTargetEntry.set(acceptedResult.hasTargets(), time);

        if (acceptedResult.hasTargets()) {
            var bestTarget = acceptedResult.targets.get(0);

            ts.targetPitchEntry.set(bestTarget.getPitch(), time);
            ts.targetYawEntry.set(bestTarget.getYaw(), time);
            ts.targetAreaEntry.set(bestTarget.getArea(), time);
            ts.targetSkewEntry.set(bestTarget.getSkew(), time);

            var pose = bestTarget.getBestCameraToTarget3d();
            ts.targetPoseEntry.set(pose, time);

            var targetOffsetPoint = bestTarget.getTargetOffsetPoint();
            ts.bestTargetPosX.set(targetOffsetPoint.x, time);
            ts.bestTargetPosY.set(targetOffsetPoint.y, time);
        } else {
            ts.targetPitchEntry.set(0, time);
            ts.targetYawEntry.set(0, time);
            ts.targetAreaEntry.set(0, time);
            ts.targetSkewEntry.set(0, time);
            ts.targetPoseEntry.set(new Transform3d(), time);
            ts.bestTargetPosX.set(0, time);
            ts.bestTargetPosY.set(0, time);
        }

        // Something in the result can sometimes be null -- so check probably too many things
        if (acceptedResult.inputAndOutputFrame != null
                && acceptedResult.inputAndOutputFrame.frameStaticProperties != null
                && acceptedResult.inputAndOutputFrame.frameStaticProperties.cameraCalibration
                        != null) {
            var fsp = acceptedResult.inputAndOutputFrame.frameStaticProperties;
            ts.cameraIntrinsicsPublisher.accept(fsp.cameraCalibration.getIntrinsicsArr());
            ts.cameraDistortionPublisher.accept(fsp.cameraCalibration.getDistCoeffsArr());
        } else {
            ts.cameraIntrinsicsPublisher.accept(new double[0]);
            ts.cameraDistortionPublisher.accept(new double[0]);
        }

        ts.heartbeatPublisher.set(acceptedResult.sequenceID, time);

        // TODO...nt4... is this needed?
        rootTable.getInstance().flush();
    }
}
