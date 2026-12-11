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

package org.photonvision.vision.processes;

import java.util.HashMap;
import java.util.Map;
import java.util.function.Supplier;
import org.photonvision.common.dataflow.CVPipelineResultConsumer;
import org.photonvision.vision.pipeline.AprilTagPipelineSettings;
import org.photonvision.vision.pipeline.CVPipelineSettings;
import org.photonvision.vision.pipeline.result.CVPipelineResult;
import org.photonvision.vision.pipeline.result.TagExposureSample;

/**
 * Tag-aware auto exposure, for a camera whose sensor runs its own auto exposure (AE) towards a
 * brightness target (see {@link VisionSourceSettables#hasSensorAutoExposure()}).
 *
 * <p>The sensor's AE stays in charge frame to frame, so the exposure follows the lighting as the
 * robot drives. It aims at the whole frame's average, though, which spotlights, LED boards and dark
 * corners pull around. This steers that target, a few times a second, so the tags themselves come
 * out right: their white border at the pipeline's "Tag Brightness", their white never clipped. With
 * no tags in view it holds the last target for a while (the tags are likely back soon, under the
 * same light), then eases back to the pipeline's Brightness, backing off while much of the frame is
 * clipped.
 *
 * <p>The target scales the image about linearly, so each step multiplies it by a damped ratio,
 * limited per step and with a deadband, which leaves the AE time (about half a second) to get
 * there.
 *
 * <p>Runs on the vision thread as the first result consumer, and puts a status map on every result
 * for the UI's readout, in auto exposure whether or not the tag-aware mode is on.
 */
public class TagAwareExposureController implements CVPipelineResultConsumer {
    static final long UPDATE_NANOS = 300_000_000L;
    static final long SAMPLE_MAX_AGE_NANOS = 500_000_000L;
    static final long HOLD_NANOS = 3_000_000_000L;
    static final double DEADBAND = 0.06; // fraction of the white level
    static final double DAMPING = 0.6; // exponent on the correction ratio
    static final double MAX_STEP_UP = 1.25;
    static final double MAX_STEP_DOWN = 0.8;
    static final double CLIPPED_LEVEL = 248; // a tag white at or above this is clipped
    static final double FRAME_CLIP_HIGH = 0.03; // back off with no tags above this
    static final double FRAME_CLIP_LOW = 0.01; // ease back to the baseline only below this
    // The camera is at its limit (exposure at its max, gain at the AE's ceiling) when the frame
    // is this much darker than the target asks for: raising the target then changes nothing.
    static final double SATURATED_FRACTION = 0.5;
    static final double MIN_TARGET = 3;
    static final double MAX_TARGET = 230;

    private final VisionSourceSettables settables;
    private final Supplier<CVPipelineSettings> settingsSupplier;

    private boolean active = false;
    private double target; // the sensor's AE target, in its own units (0 to 255)
    private long lastUpdateNanos = 0;
    private long lastTagNanos = 0;
    private long lastStatusNanos = 0;
    private TagExposureSample lastSample = null;
    private String state = "";
    private Map<String, Object> status = null;

    public TagAwareExposureController(
            VisionSourceSettables settables, Supplier<CVPipelineSettings> settingsSupplier) {
        this.settables = settables;
        this.settingsSupplier = settingsSupplier;
    }

    /** Forget everything: the pipeline changed and has just applied its own settings. */
    public synchronized void reset() {
        active = false;
        lastSample = null;
        status = null;
    }

    /** Whether a pipeline with these settings wants the tag-aware mode on this camera. */
    public static boolean wanted(CVPipelineSettings s, VisionSourceSettables settables) {
        return s instanceof AprilTagPipelineSettings
                && s.cameraAutoExposure
                && s.cameraTagAwareExposure
                && settables.hasSensorAutoExposure();
    }

    @Override
    public synchronized void accept(CVPipelineResult result) {
        CVPipelineSettings s = settingsSupplier.get();
        if (s == null || !settables.hasSensorAutoExposure()) return;
        long now = System.nanoTime();

        if (!wanted(s, settables)) {
            if (active) {
                // Back to the pipeline's own target.
                active = false;
                settables.setBrightness(s.cameraBrightness);
            }
            if (s.cameraAutoExposure) {
                if (now - lastStatusNanos > UPDATE_NANOS) {
                    lastStatusNanos = now;
                    status = baseStatus(s, "auto");
                }
                result.autoExposureStatus = status;
            }
            return;
        }

        if (!active) {
            active = true;
            target = baseline(s);
            lastTagNanos = 0;
            lastSample = null;
            lastUpdateNanos = now;
            state = "starting";
        }
        if (result.tagExposureSample != null) lastSample = result.tagExposureSample;

        if (now - lastUpdateNanos >= UPDATE_NANOS) {
            lastUpdateNanos = now;
            double before = target;
            step(s, now);
            if (Math.round(target) != Math.round(before)) {
                settables.setAutoExposureTargetRaw((int) Math.round(target));
            }
            status = baseStatus(s, state);
            status.put("aeTarget", Math.round(target));
            if (lastSample != null) {
                status.put("tags", lastSample.tags());
                if (lastSample.tags() > 0) {
                    status.put("tagWhite", pct(lastSample.tagWhite()));
                    status.put("tagBlack", pct(lastSample.tagBlack()));
                }
                status.put("frameMean", pct(lastSample.frameMean()));
                status.put("frameClipped", Math.round(lastSample.frameClipped() * 1000) / 10.0);
            }
        }
        result.autoExposureStatus = status;
    }

    /** One control step; changes {@link #target} and {@link #state}. */
    void step(CVPipelineSettings s, long now) {
        TagExposureSample sample = lastSample;
        boolean fresh = sample != null && now - sample.nanos() < SAMPLE_MAX_AGE_NANOS;

        if (fresh && sample.tags() > 0) {
            lastTagNanos = now;
            double desired = Math.clamp(s.cameraTagWhiteTarget, 5, 98) / 100.0 * 255.0;
            double ratio = desired / Math.max(sample.tagWhite(), 4.0);
            // A clipped tag reads lower than it really is: always come down.
            if (sample.maxTagWhite() >= CLIPPED_LEVEL) ratio = Math.min(ratio, 0.85);
            if (ratio > 1 + DEADBAND && sample.frameMean() < SATURATED_FRACTION * target) {
                // Asking for more would only wind the target up, to blow the image out the moment
                // the light comes back; hold it at the pipeline's Brightness at most instead.
                double base = baseline(s);
                if (target > base) target += (base - target) * 0.15;
                state = "tags, camera at its limit";
            } else if (Math.abs(ratio - 1) > DEADBAND) {
                target *= Math.clamp(Math.pow(ratio, DAMPING), MAX_STEP_DOWN, MAX_STEP_UP);
                state = "tags";
            } else {
                state = "tags, settled";
            }
        } else if (lastTagNanos != 0 && now - lastTagNanos < HOLD_NANOS) {
            state = "holding";
        } else {
            double clipped = fresh ? sample.frameClipped() : 0;
            double base = baseline(s);
            if (clipped > FRAME_CLIP_HIGH) {
                target *= 0.9;
                state = "no tags, highlights";
            } else if (clipped < FRAME_CLIP_LOW || target > base) {
                target += (base - target) * 0.15;
                state = "no tags";
            } else {
                state = "no tags";
            }
        }
        target = Math.clamp(target, MIN_TARGET, MAX_TARGET);
    }

    double target() {
        return target;
    }

    void setTargetForTest(double t) {
        target = t;
        active = true;
    }

    void setSampleForTest(TagExposureSample sample) {
        lastSample = sample;
    }

    /** The pipeline's Brightness (percent) in the sensor's target units, as cscore maps it. */
    static double baseline(CVPipelineSettings s) {
        return Math.clamp(s.cameraBrightness, 0, 100) * 255.0 / 100.0;
    }

    private Map<String, Object> baseStatus(CVPipelineSettings s, String mode) {
        var m = new HashMap<String, Object>();
        m.put("mode", mode);
        m.put("exposureUs", settables.getAutoExposureUsedRaw());
        m.put("maxExposureUs", s.cameraAutoExposureMaxRaw);
        return m;
    }

    private static double pct(double level) {
        return Math.round(level / 255.0 * 1000) / 10.0;
    }
}
