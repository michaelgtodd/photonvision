<script setup lang="ts">
import { onBeforeUnmount, onMounted, ref } from "vue";
import axios from "axios";
import { axiosPost } from "@/lib/PhotonUtils";

interface RecorderStatus {
  recordMatches: boolean;
  analysisMode: boolean;
  state: "OFF" | "WAITING" | "WRITING" | "HOLDING";
  file: string;
  fileMegabytes: number;
  memoryMegabytes: number;
  skippedPictures: number;
  encodeMillis: number;
  problem: string;
  folder: string;
}

const status = ref<RecorderStatus>();

const stateNames: Record<RecorderStatus["state"], string> = {
  OFF: "Off",
  WAITING: "Waiting for the robot to be enabled",
  WRITING: "Recording",
  HOLDING: "Finishing the recording"
};

const update = async () => {
  try {
    status.value = (await axios.get("/recorder")).data;
  } catch {
    status.value = undefined;
  }
};

const change = async (settings: { recordMatches?: boolean; analysisMode?: boolean }) => {
  await axiosPost("/recorder", "change the match recorder", settings);
  await update();
};

let timer: number | undefined;
onMounted(() => {
  void update();
  timer = window.setInterval(() => void update(), 2000);
});
onBeforeUnmount(() => window.clearInterval(timer));
</script>

<template>
  <pv-card v-if="status" class="mb-3">
    <div class="pb-2 text-base font-semibold">Match Recorder</div>
    <pv-switch
      :model-value="status.recordMatches"
      label="Record Matches"
      tooltip="Records all cameras from 15 seconds before the robot is enabled to 15 seconds after."
      @update:modelValue="(on) => change({ recordMatches: !!on })"
    />
    <pv-switch
      :model-value="status.analysisMode"
      :disabled="!status.recordMatches"
      label="Analysis Mode"
      tooltip="Records at full size and 30 fps instead of half size and 15 fps. The files get about 7 times as large. It turns off when PhotonVision restarts."
      @update:modelValue="(on) => change({ analysisMode: !!on })"
    />
    <div class="pt-2 text-sm">
      <div>{{ stateNames[status.state] }}</div>
      <div v-if="status.file">
        {{ status.file }}, {{ status.fileMegabytes.toFixed(0) }} MB<span v-if="status.skippedPictures > 0"
          >, {{ status.skippedPictures }} pictures left out</span
        >
      </div>
      <div>Recordings are in {{ status.folder }}</div>
    </div>
    <pv-alert v-if="status.problem" class="mt-3" color="error" :text="status.problem" />
  </pv-card>
</template>
