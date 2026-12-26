<script setup lang="ts">
import { FiducialAlgorithm, PipelineType, type AprilTagPipelineSettings, AprilTagFamily } from "@/types/PipelineTypes";
import { type WebsocketNumberPair } from "@/types/WebsocketDataTypes";

import { computed } from "vue";
import { useStateStore } from "@/stores/StateStore";
import { useCameraSettingsStore } from "@/stores/settings/CameraSettingsStore";
import { useSettingsStore } from "@/stores/settings/GeneralSettingsStore";
import { useCustomBreakpoints } from "@/lib/Breakpoints";
import { normalizeNumberPair } from "@/lib/PhotonUtils";
import IconAlertCircleOutline from "~icons/mdi/alert-circle-outline";

const currentPipelineSettings = computed<AprilTagPipelineSettings>(
  () => useCameraSettingsStore().currentPipelineSettings as AprilTagPipelineSettings
);
const algorithm = computed<FiducialAlgorithm>(() => currentPipelineSettings.value.algorithm);
const breakpoints = useCustomBreakpoints();
const mdAndDown = breakpoints.smallerOrEqual("md");
const interactiveCols = computed(() =>
  mdAndDown.value && (!useStateStore().sidebarFolded || useCameraSettingsStore().isDriverMode) ? 8 : 7
);
const napaFallback = computed(
  () => algorithm.value === FiducialAlgorithm.Napa && !useSettingsStore().general.napaWorking
);
const activeAlgorithm = computed(() => (napaFallback.value ? FiducialAlgorithm.Umich : algorithm.value));
</script>

<template>
  <div v-if="currentPipelineSettings.pipelineType === PipelineType.AprilTag">
    <pv-select
      :model-value="algorithm"
      label="Algorithm"
      tooltip="Fiducial detection algorithm used by this pipeline. Switching algorithms preserves this pipeline's settings."
      :items="[
        { name: 'UMich', value: FiducialAlgorithm.Umich },
        { name: 'NAPA', value: FiducialAlgorithm.Napa, disabled: !useSettingsStore().general.napaWorking },
        { name: 'ArUco', value: FiducialAlgorithm.Aruco }
      ]"
      :select-cols="interactiveCols"
      @update:modelValue="
        (value: FiducialAlgorithm) => useCameraSettingsStore().changeCurrentPipelineSetting({ algorithm: value }, true)
      "
    />
    <pv-alert
      v-if="napaFallback"
      class="my-2"
      color="error"
      :icon="IconAlertCircleOutline"
      text="NAPA failed to load, so this pipeline is using UMich. Check journalctl logs for details."
    />
    <pv-select
      v-model="currentPipelineSettings.tagFamily"
      label="Target family"
      :items="[
        { value: AprilTagFamily.Family36h11, name: 'AprilTag 36h11 (6.5in)' },
        { value: AprilTagFamily.Family16h5, name: 'AprilTag 16h5 (6in)' }
      ]"
      :select-cols="interactiveCols"
      @update:modelValue="
        (value: AprilTagFamily) => useCameraSettingsStore().changeCurrentPipelineSetting({ tagFamily: value }, false)
      "
    />
    <template v-if="activeAlgorithm === FiducialAlgorithm.Umich || activeAlgorithm === FiducialAlgorithm.Napa">
      <pv-slider
        v-if="activeAlgorithm === FiducialAlgorithm.Napa"
        v-model="currentPipelineSettings.napaMinTagPx"
        :slider-cols="interactiveCols"
        label="Min Tag Size"
        tooltip="Smallest tag side length NAPA looks for, in pixels. Lower values find farther tags but reduce FPS."
        :min="8"
        :max="128"
        @update:modelValue="
          (value: number) => useCameraSettingsStore().changeCurrentPipelineSetting({ napaMinTagPx: value }, false)
        "
      />
      <pv-slider
        v-if="activeAlgorithm === FiducialAlgorithm.Umich"
        v-model="currentPipelineSettings.decimate"
        :slider-cols="interactiveCols"
        label="Decimate"
        tooltip="Increases FPS at the expense of range by reducing image resolution initially"
        :min="1"
        :max="8"
        @update:modelValue="
          (value: number) => useCameraSettingsStore().changeCurrentPipelineSetting({ decimate: value }, false)
        "
      />
      <pv-slider
        v-if="activeAlgorithm === FiducialAlgorithm.Umich"
        v-model="currentPipelineSettings.blur"
        :slider-cols="interactiveCols"
        label="Blur"
        tooltip="Gaussian blur added to the image, high FPS cost for slightly decreased noise"
        :min="0"
        :max="5"
        :step="0.1"
        @update:modelValue="
          (value: number) => useCameraSettingsStore().changeCurrentPipelineSetting({ blur: value }, false)
        "
      />
      <pv-slider
        v-model="currentPipelineSettings.threads"
        :slider-cols="interactiveCols"
        label="Threads"
        tooltip="Number of threads used by the detector"
        :min="1"
        :max="8"
        @update:modelValue="
          (value: number) => useCameraSettingsStore().changeCurrentPipelineSetting({ threads: value }, false)
        "
      />
      <pv-slider
        v-model="currentPipelineSettings.decisionMargin"
        :slider-cols="interactiveCols"
        label="Decision Margin Cutoff"
        tooltip="Tags with a 'margin' (decoding quality score) less than this wil be rejected. Increase this to reduce the number of false positive detections"
        :min="0"
        :max="250"
        @update:modelValue="
          (value: number) => useCameraSettingsStore().changeCurrentPipelineSetting({ decisionMargin: value }, false)
        "
      />
      <pv-slider
        v-model="currentPipelineSettings.numIterations"
        :slider-cols="interactiveCols"
        label="Pose Estimation Iterations"
        tooltip="Number of iterations the pose estimation algorithm will run, 50-100 is a good starting point"
        :min="0"
        :max="500"
        @update:modelValue="
          (value: number) => useCameraSettingsStore().changeCurrentPipelineSetting({ numIterations: value }, false)
        "
      />
      <pv-switch
        v-if="activeAlgorithm === FiducialAlgorithm.Umich"
        v-model="currentPipelineSettings.refineEdges"
        :switch-cols="interactiveCols"
        label="Refine Edges"
        tooltip="Further refines the AprilTag corner position initial estimate, suggested left on"
        @update:modelValue="
          (value: boolean | undefined) =>
            value !== undefined && useCameraSettingsStore().changeCurrentPipelineSetting({ refineEdges: value }, false)
        "
      />
      <template v-if="activeAlgorithm === FiducialAlgorithm.Umich">
        <!-- Jetson: GPU detector and the far-field tiers -->
        <pv-switch
          v-model="currentPipelineSettings.gpuDetector"
          :switch-cols="interactiveCols"
          label="GPU detector"
          tooltip="Detect on the GPU (NVIDIA Jetson with photon-gpu installed). Quad finding runs at decimate 2 above 1024 px; corners are refined at full resolution. Falls back to the CPU detector if the library is not available."
          @update:modelValue="
            (value: boolean | undefined) =>
              value !== undefined &&
              useCameraSettingsStore().changeCurrentPipelineSetting({ gpuDetector: value }, false)
          "
        />
        <pv-switch
          v-model="currentPipelineSettings.farFieldEnabled"
          :switch-cols="interactiveCols"
          label="Far-field search"
          tooltip="Search a horizontal band of the frame at full resolution on a background thread, to find small (distant) tags the main detector misses. Found tags seed ROI tracking."
          @update:modelValue="
            (value: boolean | undefined) =>
              value !== undefined &&
              useCameraSettingsStore().changeCurrentPipelineSetting({ farFieldEnabled: value }, false)
          "
        />
        <template v-if="currentPipelineSettings.farFieldEnabled">
          <pv-slider
            v-model="currentPipelineSettings.farFieldRateHz"
            :slider-cols="interactiveCols"
            label="Far-field rate (Hz)"
            tooltip="How often the band is searched. Each search costs ~50-130 ms of one CPU core."
            :min="1"
            :max="22"
            :step="1"
            @update:modelValue="
              (value: number) => useCameraSettingsStore().changeCurrentPipelineSetting({ farFieldRateHz: value }, false)
            "
          />
          <pv-slider
            v-model="currentPipelineSettings.farFieldUpsample"
            :slider-cols="interactiveCols"
            label="Far-field upsample"
            tooltip="Upsample the band before searching. 1.5 finds blurred tags about one size step smaller at 2.25x the cost."
            :min="1"
            :max="2"
            :step="0.5"
            @update:modelValue="
              (value: number) =>
                useCameraSettingsStore().changeCurrentPipelineSetting({ farFieldUpsample: value }, false)
            "
          />
          <pv-switch
            v-model="currentPipelineSettings.farFieldAutoBand"
            :switch-cols="interactiveCols"
            label="Band from mount pose"
            tooltip="Derive the band from the camera's calibration and its mount height/pitch (needs a calibration); otherwise use the fractions below."
            @update:modelValue="
              (value: boolean | undefined) =>
                value !== undefined &&
                useCameraSettingsStore().changeCurrentPipelineSetting({ farFieldAutoBand: value }, false)
            "
          />
          <template v-if="!currentPipelineSettings.farFieldAutoBand">
            <pv-slider
              v-model="currentPipelineSettings.farFieldBandTop"
              :slider-cols="interactiveCols"
              label="Band top"
              tooltip="Top of the band as a fraction of the image height"
              :min="0"
              :max="1"
              :step="0.01"
              @update:modelValue="
                (value: number) =>
                  useCameraSettingsStore().changeCurrentPipelineSetting({ farFieldBandTop: value }, false)
              "
            />
            <pv-slider
              v-model="currentPipelineSettings.farFieldBandBottom"
              :slider-cols="interactiveCols"
              label="Band bottom"
              tooltip="Bottom of the band as a fraction of the image height"
              :min="0"
              :max="1"
              :step="0.01"
              @update:modelValue="
                (value: number) =>
                  useCameraSettingsStore().changeCurrentPipelineSetting({ farFieldBandBottom: value }, false)
              "
            />
          </template>
          <template v-else>
            <pv-slider
              v-model="currentPipelineSettings.mountHeightMeters"
              :slider-cols="interactiveCols"
              label="Camera height (m)"
              tooltip="Camera height above the floor"
              :min="0"
              :max="2"
              :step="0.01"
              @update:modelValue="
                (value: number) =>
                  useCameraSettingsStore().changeCurrentPipelineSetting({ mountHeightMeters: value }, false)
              "
            />
            <pv-slider
              v-model="currentPipelineSettings.mountPitchDegrees"
              :slider-cols="interactiveCols"
              label="Camera pitch (deg, up +)"
              tooltip="Camera pitch above horizontal"
              :min="-45"
              :max="45"
              :step="0.5"
              @update:modelValue="
                (value: number) =>
                  useCameraSettingsStore().changeCurrentPipelineSetting({ mountPitchDegrees: value }, false)
              "
            />
            <pv-slider
              v-model="currentPipelineSettings.farFieldMinDistanceMeters"
              :slider-cols="interactiveCols"
              label="Far field starts at (m)"
              tooltip="Tags nearer than this are the main detector's job"
              :min="2"
              :max="15"
              :step="0.5"
              @update:modelValue="
                (value: number) =>
                  useCameraSettingsStore().changeCurrentPipelineSetting({ farFieldMinDistanceMeters: value }, false)
              "
            />
          </template>
        </template>
        <pv-switch
          v-model="currentPipelineSettings.roiTrackEnabled"
          :switch-cols="interactiveCols"
          label="ROI tracking"
          tooltip="Every frame, re-detect at full resolution, in a small crop, tags the main detector did not see but that are known from the far-field search or earlier frames."
          @update:modelValue="
            (value: boolean | undefined) =>
              value !== undefined &&
              useCameraSettingsStore().changeCurrentPipelineSetting({ roiTrackEnabled: value }, false)
          "
        />
        <template v-if="currentPipelineSettings.roiTrackEnabled">
          <pv-slider
            v-model="currentPipelineSettings.roiUpsample"
            :slider-cols="interactiveCols"
            label="ROI upsample"
            tooltip="Upsample each ROI before re-detection"
            :min="1"
            :max="2"
            :step="0.5"
            @update:modelValue="
              (value: number) => useCameraSettingsStore().changeCurrentPipelineSetting({ roiUpsample: value }, false)
            "
          />
          <pv-slider
            v-model="currentPipelineSettings.roiMaxCount"
            :slider-cols="interactiveCols"
            label="Max ROIs per frame"
            tooltip="Upper bound on ROI re-detections per frame (~2.6 ms each at full resolution)"
            :min="1"
            :max="16"
            :step="1"
            @update:modelValue="
              (value: number) => useCameraSettingsStore().changeCurrentPipelineSetting({ roiMaxCount: value }, false)
            "
          />
        </template>
      </template>
      <pv-switch
        v-if="activeAlgorithm === FiducialAlgorithm.Napa"
        v-model="currentPipelineSettings.napaFitTagEdges"
        :disabled="currentPipelineSettings.tagFamily !== AprilTagFamily.Family36h11"
        :switch-cols="interactiveCols"
        label="Fit Tag Edges"
        tooltip="Experimental. Refits the corners of 36h11 tags to all of their edges, which can help with blurred or overexposed tags but reduces FPS. Calibrate the camera first."
        @update:modelValue="
          (value: boolean | undefined) =>
            value !== undefined &&
            useCameraSettingsStore().changeCurrentPipelineSetting({ napaFitTagEdges: value }, false)
        "
      />
    </template>
    <template v-if="algorithm === FiducialAlgorithm.Aruco">
      <pv-range-slider
        v-model="currentPipelineSettings.threshWinSizes"
        label="Thresh Min/Max Size"
        tooltip="The minimum and maximum adaptive threshold window size. Larger windows tend more towards global thresholding, but small windows can be weak to noise."
        :min="3"
        :max="255"
        :slider-cols="interactiveCols"
        :step="2"
        @update:modelValue="
          (value: WebsocketNumberPair | [number, number]) =>
            useCameraSettingsStore().changeCurrentPipelineSetting({ threshWinSizes: normalizeNumberPair(value) }, false)
        "
      />
      <pv-slider
        v-model="currentPipelineSettings.threshStepSize"
        :slider-cols="interactiveCols"
        label="Thresh Step Size"
        tooltip="Smaller values will cause more steps between the min/max sizes. More, varied steps can improve detection robustness to lighting, but may decrease performance."
        :min="2"
        :max="128"
        :step="1"
        @update:modelValue="
          (value: number) => useCameraSettingsStore().changeCurrentPipelineSetting({ threshStepSize: value }, false)
        "
      />
      <pv-slider
        v-model="currentPipelineSettings.threshConstant"
        :slider-cols="interactiveCols"
        label="Thresh Constant"
        tooltip="Affects the threshold window mean value cutoff for all steps. Higher values can improve performance, but may harm detection rate."
        :min="0"
        :max="128"
        :step="1"
        @update:modelValue="
          (value: number) => useCameraSettingsStore().changeCurrentPipelineSetting({ threshConstant: value }, false)
        "
      />
      <pv-switch
        v-model="currentPipelineSettings.useCornerRefinement"
        label="Refine Corners"
        tooltip="Further refine the initial corners with subpixel accuracy."
        :switch-cols="interactiveCols"
        @update:modelValue="
          (value: boolean | undefined) =>
            value !== undefined &&
            useCameraSettingsStore().changeCurrentPipelineSetting({ useCornerRefinement: value }, false)
        "
      />
      <pv-switch
        v-model="currentPipelineSettings.debugThreshold"
        label="Debug Threshold"
        tooltip="Display the first threshold step to the color stream."
        :switch-cols="interactiveCols"
        @update:modelValue="
          (value: boolean | undefined) =>
            value !== undefined &&
            useCameraSettingsStore().changeCurrentPipelineSetting({ debugThreshold: value }, false)
        "
      />
      <pv-switch
        v-model="currentPipelineSettings.useAruco3"
        label="ArUco3"
        tooltip="Enable the faster ArUco3 detector. Trades some accuracy for speed."
        :switch-cols="interactiveCols"
        @update:modelValue="
          (value: boolean | undefined) =>
            value !== undefined && useCameraSettingsStore().changeCurrentPipelineSetting({ useAruco3: value }, false)
        "
      />
      <pv-slider
        v-model="currentPipelineSettings.aruco3MinMarkerSideRatio"
        :slider-cols="interactiveCols"
        label="ArUco3 Min Marker Side Ratio"
        tooltip="Smallest marker side as a fraction of the largest image dimension. Higher values filter noise but reduce detection range."
        :min="0.01"
        :max="0.5"
        :disabled="!currentPipelineSettings.useAruco3"
        :step="0.01"
        @update:modelValue="
          (value: number) =>
            useCameraSettingsStore().changeCurrentPipelineSetting({ aruco3MinMarkerSideRatio: value }, false)
        "
      />
      <pv-slider
        v-model="currentPipelineSettings.aruco3MinCanonicalImgSide"
        :slider-cols="interactiveCols"
        label="ArUco3 Min Canonical Image Side"
        tooltip="Minimum side length of the undistorted marker image, in pixels. Higher values reject distant or skewed markers."
        :min="16"
        :max="256"
        :disabled="!currentPipelineSettings.useAruco3"
        :step="1"
        @update:modelValue="
          (value: number) =>
            useCameraSettingsStore().changeCurrentPipelineSetting({ aruco3MinCanonicalImgSide: value }, false)
        "
      />
    </template>
  </div>
</template>
