<script setup lang="ts">
import PvSlider from "@/components/common/pv-slider.vue";
import { useCameraSettingsStore } from "@/stores/settings/CameraSettingsStore";
import PvSwitch from "@/components/common/pv-switch.vue";
import PvSelect from "@/components/common/pv-select.vue";
import { computed } from "vue";
import { useSettingsStore } from "@/stores/settings/GeneralSettingsStore";
import { useStateStore } from "@/stores/StateStore";
import { getResolutionString } from "@/lib/PhotonUtils";
import { PVUsbCamera } from "@/types/SettingTypes";
import { useDisplay } from "vuetify";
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

  useCameraSettingsStore().changeCurrentPipelineSetting({ streamingFrameDivisor: getNumberOfSkippedDivisors() }, false);
  useCameraSettingsStore().currentPipelineSettings.streamingFrameDivisor = 0;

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
    return stored - skipped;
  },
  set: (index) => {
    useCameraSettingsStore().changeCurrentPipelineSetting({
      streamingFrameDivisor: index + getNumberOfSkippedDivisors()
    });
  }
});
// Cameras whose sensor runs its own auto exposure (the AR0234 GMSL heads) get a three-way exposure
// mode, a Max Exposure slider in auto mode, and the tag-aware mode on AprilTag pipelines.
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
// 0 is stored for "no cap"; the slider shows that as its maximum, and its maximum stores 0.
const aeMaxExposure = computed<number>({
  get: () => {
    const v = useCameraSettingsStore().currentPipelineSettings.cameraAutoExposureMaxRaw;
    return v > 0 ? v : useCameraSettingsStore().maxExposureRaw;
  },
  set: (v) => {
    const max = useCameraSettingsStore().maxExposureRaw;
    useCameraSettingsStore().changeCurrentPipelineSetting({ cameraAutoExposureMaxRaw: v >= max ? 0 : v }, false);
  }
});
const aeStatus = computed(() => useStateStore().currentPipelineResults?.autoExposure);
const aeReadout = computed(() => {
  const st = aeStatus.value;
  if (!st) return "";
  const parts: string[] = [];
  if (st.exposureUs >= 0) {
    const capped = st.maxExposureUs > 0 && st.exposureUs >= st.maxExposureUs * 0.97;
    parts.push(`exposure ${(st.exposureUs / 1000).toFixed(2)} ms${capped ? " (at max: gain making up)" : ""}`);
  }
  if (st.aeTarget !== undefined) parts.push(`AE target ${st.aeTarget}`);
  if (st.tagWhite !== undefined) parts.push(`tag white ${st.tagWhite}% / black ${st.tagBlack}%`);
  if (st.frameClipped !== undefined && st.frameClipped > 0) parts.push(`${st.frameClipped}% clipped`);
  parts.push(st.mode);
  return parts.join(" · ");
});

const { mdAndDown } = useDisplay();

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
        (args) => useCameraSettingsStore().changeCurrentPipelineSetting({ cameraAutoExposure: args }, false)
      "
    />
    <pv-slider
      v-if="sensorAE && useCameraSettingsStore().currentPipelineSettings.cameraAutoExposure"
      v-model="aeMaxExposure"
      label="Max Exposure"
      tooltip="Longest exposure the auto exposure may use, in microseconds; beyond it the camera raises gain instead. Shorter means less motion blur and more noise. At the far right there is no limit (the whole frame)."
      :min="useCameraSettingsStore().minExposureRaw"
      :max="useCameraSettingsStore().maxExposureRaw"
      :slider-cols="interactiveCols"
      :step="1"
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
        (args) => useCameraSettingsStore().changeCurrentPipelineSetting({ cameraExposureRaw: args }, false)
      "
    />
    <pv-slider
      v-if="sensorAE && tagAware"
      v-model="useCameraSettingsStore().currentPipelineSettings.cameraTagWhiteTarget"
      label="Tag Brightness"
      tooltip="How bright the tags' white border should come out, in percent of full scale. Higher gives more contrast until the white clips."
      :min="20"
      :max="95"
      :slider-cols="interactiveCols"
      @update:modelValue="
        (args) => useCameraSettingsStore().changeCurrentPipelineSetting({ cameraTagWhiteTarget: args }, false)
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
        (args) => useCameraSettingsStore().changeCurrentPipelineSetting({ cameraBrightness: args }, false)
      "
    />
    <div v-if="sensorAE && aeReadout" class="text-caption pb-2" style="opacity: 0.8">{{ aeReadout }}</div>
    <pv-slider
      v-if="useCameraSettingsStore().currentPipelineSettings.cameraGain >= 0"
      v-model="useCameraSettingsStore().currentPipelineSettings.cameraGain"
      label="Camera Gain"
      tooltip="Controls camera gain, similar to brightness"
      :min="0"
      :max="100"
      :slider-cols="interactiveCols"
      @update:modelValue="(args) => useCameraSettingsStore().changeCurrentPipelineSetting({ cameraGain: args }, false)"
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
        (args) => useCameraSettingsStore().changeCurrentPipelineSetting({ cameraRedGain: args }, false)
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
        (args) => useCameraSettingsStore().changeCurrentPipelineSetting({ cameraBlueGain: args }, false)
      "
    />
    <pv-switch
      v-model="useCameraSettingsStore().currentPipelineSettings.cameraAutoWhiteBalance"
      label="Auto White Balance"
      :switch-cols="interactiveCols"
      tooltip="Enables or Disables camera automatic adjustment for current lighting conditions"
      @update:modelValue="
        (args) => useCameraSettingsStore().changeCurrentPipelineSetting({ cameraAutoWhiteBalance: args }, false)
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
        (args) => useCameraSettingsStore().changeCurrentPipelineSetting({ cameraWhiteBalanceTemp: args }, false)
      "
    />
    <pv-switch
      v-model="useCameraSettingsStore().currentPipelineSettings.blockForFrames"
      :disabled="useCameraSettingsStore().currentCameraSettings.matchedCameraInfo.type !== PVUsbCamera"
      label="Low Latency Mode"
      :switch-cols="interactiveCols"
      tooltip="When enabled, USB cameras wait for the next camera frame for lowest latency. When disabled, uses the most recent available frame for higher FPS."
      @update:modelValue="
        (args) => useCameraSettingsStore().changeCurrentPipelineSetting({ blockForFrames: args }, false)
      "
    />
    <pv-select
      v-model="useCameraSettingsStore().currentPipelineSettings.inputImageRotationMode"
      label="Orientation"
      tooltip="Rotates the camera stream"
      :items="cameraRotations"
      :select-cols="interactiveCols"
      @update:modelValue="
        (args) => useCameraSettingsStore().changeCurrentPipelineSetting({ inputImageRotationMode: args }, false)
      "
    />
    <pv-select
      v-model="useCameraSettingsStore().currentPipelineSettings.cameraVideoModeIndex"
      label="Resolution"
      tooltip="Resolution and FPS the camera should directly capture at"
      :items="cameraResolutions()"
      :select-cols="interactiveCols"
      @update:modelValue="(args) => handleResolutionChange(args)"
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
      @update:modelValue="(args) => useCameraSettingsStore().changeCurrentPipelineSetting({ crosshair: args }, false)"
    />
  </div>
</template>
