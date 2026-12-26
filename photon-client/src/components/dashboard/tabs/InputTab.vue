<script setup lang="ts">
import { useCameraSettingsStore } from "@/stores/settings/CameraSettingsStore";
import { computed } from "vue";
import { useSettingsStore } from "@/stores/settings/GeneralSettingsStore";
import { useStateStore } from "@/stores/StateStore";
import { getResolutionString } from "@/lib/PhotonUtils";
import { useCustomBreakpoints } from "@/lib/Breakpoints";
import { PVUsbCamera } from "@/types/SettingTypes";
import { PipelineType } from "@/types/PipelineTypes";

// Due to something with libcamera or something else IDK much about, the 90° rotations need to be disabled if the libcamera drivers are being used.
const cameraRotations = computed(() =>
  ["Normal", "90° CW", "180°", "90° CCW"].map((v, i) => ({
    name: v,
    value: i,
    disabled: useCameraSettingsStore().isCSICamera ? [1, 3].includes(i) : false
  }))
);

const streamDivisors = [1, 2, 4, 6];
const getFilteredStreamDivisors = (): number[] => {
  const currentResolutionWidth = useCameraSettingsStore().currentVideoFormat?.resolution.width;
  return currentResolutionWidth
    ? streamDivisors.filter(
        (x) =>
          useCameraSettingsStore().isDriverMode ||
          !useSettingsStore().gpuAccelerationEnabled ||
          currentResolutionWidth / x < 400
      )
    : [];
};
const getNumberOfSkippedDivisors = () => streamDivisors.length - getFilteredStreamDivisors().length;

const cameraResolutions = (): { name: string; value: number }[] =>
  useCameraSettingsStore().currentCameraSettings.validVideoFormats.map<{ name: string; value: number }>((f) => ({
    name: `${getResolutionString(f.resolution)} at ${f.fps} FPS, ${f.pixelFormat}`,
    value: f.index || 0 // Index won't ever be undefined
  }));
const handleResolutionChange = (value: number) => {
  useCameraSettingsStore().changeCurrentPipelineSetting({ cameraVideoModeIndex: value }, false);

  const skipped = getNumberOfSkippedDivisors();
  useCameraSettingsStore().changeCurrentPipelineSetting({ streamingFrameDivisor: skipped }, true);

  if (!useCameraSettingsStore().isCurrentVideoFormatCalibrated && !useCameraSettingsStore().isDriverMode) {
    useCameraSettingsStore().changeCurrentPipelineSetting({ solvePNPEnabled: false }, true);
  }
};

const streamResolutions = computed(() => {
  const streamDivisors = getFilteredStreamDivisors();
  const currentResolution = useCameraSettingsStore().currentVideoFormat?.resolution;
  return currentResolution
    ? streamDivisors.map((x, i) => ({
        name: `${Math.floor(currentResolution.width / x)}x${Math.floor(currentResolution.height / x)}`,
        value: i
      }))
    : [];
});
const currentStreamResolutionIndex = computed<number>({
  get: () => {
    const stored = useCameraSettingsStore().currentPipelineSettings.streamingFrameDivisor;
    const skipped = getNumberOfSkippedDivisors();
    return Math.max(0, stored - skipped);
  },
  set: (index) => {
    useCameraSettingsStore().changeCurrentPipelineSetting({
      streamingFrameDivisor: index + getNumberOfSkippedDivisors()
    });
  }
});
// Cameras whose sensor runs its own auto exposure (the AR0234 GMSL heads) get a three-way exposure
// mode; the tag-aware mode (AprilTag pipelines) adds Preferred Exposure, Tag Brightness and Minimum
// Tag Contrast.
const sensorAE = computed(() => useCameraSettingsStore().currentCameraSettings.hasSensorAutoExposure === true);
const isAprilTag = computed(() => useCameraSettingsStore().currentPipelineType === PipelineType.AprilTag);
const tagAware = computed(
  () =>
    isAprilTag.value &&
    useCameraSettingsStore().currentPipelineSettings.cameraAutoExposure &&
    useCameraSettingsStore().currentPipelineSettings.cameraTagAwareExposure
);
const exposureModes = computed(() => [
  { name: "Off (manual)", value: 0 },
  { name: "Auto", value: 1 },
  { name: "Auto (AprilTag)", value: 2, disabled: !isAprilTag.value }
]);
const exposureMode = computed<number>({
  get: () => {
    const s = useCameraSettingsStore().currentPipelineSettings;
    if (!s.cameraAutoExposure) return 0;
    return isAprilTag.value && s.cameraTagAwareExposure ? 2 : 1;
  },
  set: (mode) => {
    useCameraSettingsStore().changeCurrentPipelineSetting({ cameraTagAwareExposure: mode === 2 }, false);
    useCameraSettingsStore().changeCurrentPipelineSetting({ cameraAutoExposure: mode !== 0 }, false);
  }
});
const aeStatus = computed(() => useStateStore().currentPipelineResults?.autoExposure);
const aeReadout = computed(() => {
  const st = aeStatus.value;
  if (!st) return "";
  const parts: string[] = [];
  if (st.exposureUs >= 0) {
    parts.push(
      `exposure ${(st.exposureUs / 1000).toFixed(2)} ms` + (st.gain !== undefined ? ` × gain ${st.gain}` : "")
    );
    // The smear in a 360°/s spin, in cells of a 6.5" 36h11 tag 4 m away (0.295° each).
    if (st.preferredExposureUs !== undefined)
      parts.push(`blur ≈ ${((0.36 * st.exposureUs) / 295).toFixed(1)} cells at 360°/s, 4 m`);
  }
  if (st.aeTarget !== undefined) parts.push(`AE target ${st.aeTarget}`);
  if (st.tagWhite !== undefined)
    parts.push(`tag white ${st.tagWhite}% / black ${st.tagBlack}% (contrast ${st.tagContrast}%)`);
  if (st.frameClipped !== undefined && st.frameClipped > 0) parts.push(`${st.frameClipped}% clipped`);
  parts.push(st.mode);
  return parts.join(" · ");
});

const breakpoints = useCustomBreakpoints();
const mdAndDown = breakpoints.smallerOrEqual("md");
const interactiveCols = computed(() =>
  mdAndDown.value && (!useStateStore().sidebarFolded || useCameraSettingsStore().isDriverMode) ? 8 : 7
);
</script>

<template>
  <div>
    <pv-select
      v-if="sensorAE"
      v-model="exposureMode"
      label="Auto Exposure"
      tooltip="Off: manual exposure and gain. Auto: the camera's own auto exposure, aimed at a good overall picture. Auto (AprilTag): the same auto exposure, aimed at the AprilTags it sees."
      :items="exposureModes"
      :select-cols="interactiveCols"
    />
    <pv-switch
      v-else
      v-model="useCameraSettingsStore().currentPipelineSettings.cameraAutoExposure"
      label="Auto Exposure"
      :switch-cols="interactiveCols"
      tooltip="Enables or Disables camera automatic adjustment for current lighting conditions"
      @update:modelValue="
        (args: boolean | undefined) =>
          args !== undefined &&
          useCameraSettingsStore().changeCurrentPipelineSetting({ cameraAutoExposure: args }, false)
      "
    />
    <pv-slider
      v-if="sensorAE && tagAware"
      v-model="useCameraSettingsStore().currentPipelineSettings.cameraPreferredExposureRaw"
      label="Preferred Exposure"
      tooltip="In microseconds. The auto exposure raises gain rather than go longer than this (less motion blur, more noise), and goes longer only when the light demands it: gain at its maximum and the tags' contrast under Minimum Tag Contrast."
      :min="useCameraSettingsStore().minExposureRaw"
      :max="useCameraSettingsStore().maxExposureRaw"
      :slider-cols="interactiveCols"
      :step="1"
      @update:modelValue="
        (args: number) =>
          useCameraSettingsStore().changeCurrentPipelineSetting({ cameraPreferredExposureRaw: args }, false)
      "
    />
    <pv-slider
      v-else
      v-model="useCameraSettingsStore().currentPipelineSettings.cameraExposureRaw"
      :disabled="useCameraSettingsStore().currentCameraSettings.pipelineSettings.cameraAutoExposure"
      label="Exposure"
      tooltip="Directly controls how long the camera shutter remains open. Units are dependant on the underlying driver."
      :min="useCameraSettingsStore().minExposureRaw"
      :max="useCameraSettingsStore().maxExposureRaw"
      :slider-cols="interactiveCols"
      :step="1"
      @update:modelValue="
        (args: number) => useCameraSettingsStore().changeCurrentPipelineSetting({ cameraExposureRaw: args }, false)
      "
    />
    <pv-slider
      v-if="sensorAE && tagAware"
      v-model="useCameraSettingsStore().currentPipelineSettings.cameraTagWhiteTarget"
      label="Tag Brightness"
      tooltip="How bright the tags' white border should come out, in percent of full scale, while that fits within the Preferred Exposure. Higher gives more contrast until the white clips."
      :min="20"
      :max="95"
      :slider-cols="interactiveCols"
      @update:modelValue="
        (args: number) => useCameraSettingsStore().changeCurrentPipelineSetting({ cameraTagWhiteTarget: args }, false)
      "
    />
    <pv-slider
      v-if="sensorAE && tagAware"
      v-model="useCameraSettingsStore().currentPipelineSettings.cameraMinTagContrast"
      label="Minimum Tag Contrast"
      tooltip="The tags' white minus black, in percent of full scale, worth a longer exposure than the preferred one (more motion blur) when gain alone cannot reach it."
      :min="0"
      :max="50"
      :slider-cols="interactiveCols"
      @update:modelValue="
        (args: number) => useCameraSettingsStore().changeCurrentPipelineSetting({ cameraMinTagContrast: args }, false)
      "
    />
    <pv-slider
      v-model="useCameraSettingsStore().currentPipelineSettings.cameraBrightness"
      :label="sensorAE && tagAware ? 'Brightness (no tags)' : 'Brightness'"
      :tooltip="
        sensorAE && tagAware
          ? 'The auto exposure\'s overall target while no tags are in view; it eases back to this a few seconds after the last tag'
          : undefined
      "
      :min="0"
      :max="100"
      :slider-cols="interactiveCols"
      @update:modelValue="
        (args: number) => useCameraSettingsStore().changeCurrentPipelineSetting({ cameraBrightness: args }, false)
      "
    />
    <div v-if="sensorAE && aeReadout" class="pb-2 text-xs opacity-80">{{ aeReadout }}</div>
    <pv-slider
      v-if="useCameraSettingsStore().currentPipelineSettings.cameraGain >= 0"
      v-model="useCameraSettingsStore().currentPipelineSettings.cameraGain"
      label="Camera Gain"
      tooltip="Controls camera gain, similar to brightness"
      :min="0"
      :max="100"
      :slider-cols="interactiveCols"
      @update:modelValue="
        (args: number) => useCameraSettingsStore().changeCurrentPipelineSetting({ cameraGain: args }, false)
      "
    />
    <pv-slider
      v-if="useCameraSettingsStore().currentPipelineSettings.cameraRedGain !== -1"
      v-model="useCameraSettingsStore().currentPipelineSettings.cameraRedGain"
      label="Red AWB Gain"
      :min="0"
      :max="100"
      :slider-cols="interactiveCols"
      tooltip="Controls red automatic white balance gain, which affects how the camera captures colors in different conditions"
      @update:modelValue="
        (args: number) => useCameraSettingsStore().changeCurrentPipelineSetting({ cameraRedGain: args }, false)
      "
    />
    <pv-slider
      v-if="useCameraSettingsStore().currentPipelineSettings.cameraBlueGain !== -1"
      v-model="useCameraSettingsStore().currentPipelineSettings.cameraBlueGain"
      label="Blue AWB Gain"
      :min="0"
      :max="100"
      :slider-cols="interactiveCols"
      tooltip="Controls blue automatic white balance gain, which affects how the camera captures colors in different conditions"
      @update:modelValue="
        (args: number) => useCameraSettingsStore().changeCurrentPipelineSetting({ cameraBlueGain: args }, false)
      "
    />
    <pv-switch
      v-model="useCameraSettingsStore().currentPipelineSettings.cameraAutoWhiteBalance"
      label="Auto White Balance"
      :switch-cols="interactiveCols"
      tooltip="Enables or Disables camera automatic adjustment for current lighting conditions"
      @update:modelValue="
        (args: boolean | undefined) =>
          args !== undefined &&
          useCameraSettingsStore().changeCurrentPipelineSetting({ cameraAutoWhiteBalance: args }, false)
      "
    />
    <pv-slider
      v-model="useCameraSettingsStore().currentPipelineSettings.cameraWhiteBalanceTemp"
      :disabled="useCameraSettingsStore().currentPipelineSettings.cameraAutoWhiteBalance"
      label="White Balance Temperature"
      :min="useCameraSettingsStore().minWhiteBalanceTemp"
      :max="useCameraSettingsStore().maxWhiteBalanceTemp"
      :slider-cols="interactiveCols"
      @update:modelValue="
        (args: number) => useCameraSettingsStore().changeCurrentPipelineSetting({ cameraWhiteBalanceTemp: args }, false)
      "
    />
    <pv-switch
      v-model="useCameraSettingsStore().currentPipelineSettings.blockForFrames"
      :disabled="useCameraSettingsStore().currentCameraSettings.matchedCameraInfo.type !== PVUsbCamera"
      label="Low Latency Mode"
      :switch-cols="interactiveCols"
      tooltip="When enabled, USB cameras wait for the next camera frame for lowest latency. When disabled, uses the most recent available frame for higher FPS."
      @update:modelValue="
        (args: boolean | undefined) =>
          args !== undefined && useCameraSettingsStore().changeCurrentPipelineSetting({ blockForFrames: args }, false)
      "
    />
    <pv-select
      v-model="useCameraSettingsStore().currentPipelineSettings.inputImageRotationMode"
      label="Orientation"
      tooltip="Rotates the camera stream"
      :items="cameraRotations"
      :select-cols="interactiveCols"
      @update:modelValue="
        (args: number) => useCameraSettingsStore().changeCurrentPipelineSetting({ inputImageRotationMode: args }, false)
      "
    />
    <pv-select
      v-model="useCameraSettingsStore().currentPipelineSettings.cameraVideoModeIndex"
      label="Resolution"
      tooltip="Resolution and FPS the camera should directly capture at"
      :items="cameraResolutions()"
      :select-cols="interactiveCols"
      @update:modelValue="(args: number) => handleResolutionChange(args)"
    />
    <pv-select
      v-model="currentStreamResolutionIndex"
      label="Stream Resolution"
      tooltip="Resolution to which camera frames are downscaled for streaming to the dashboard"
      :items="streamResolutions"
      :select-cols="interactiveCols"
    />
    <pv-switch
      v-if="useCameraSettingsStore().isDriverMode"
      v-model="useCameraSettingsStore().currentPipelineSettings.crosshair"
      label="Crosshair"
      :switch-cols="interactiveCols"
      tooltip="Enables or disables a crosshair overlay on the camera stream"
      @update:modelValue="
        (args: boolean | undefined) =>
          args !== undefined && useCameraSettingsStore().changeCurrentPipelineSetting({ crosshair: args }, false)
      "
    />
  </div>
</template>
