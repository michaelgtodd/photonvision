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

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.photonvision.common.LoadJNI;
import org.photonvision.vision.pipeline.AprilTagPipelineSettings;
import org.photonvision.vision.pipeline.result.TagExposureSample;

/**
 * The control steps against a model camera whose tag white is proportional to the AE target (the
 * sensor's AE scales the whole image with it), clipped at 255.
 */
public class TagAwareExposureControllerTest {
    private static final long STEP = TagAwareExposureController.UPDATE_NANOS;

    @BeforeAll
    public static void setup() {
        LoadJNI.loadLibraries(); // pipeline settings build an OpenCV target model
    }

    private static AprilTagPipelineSettings settings() {
        var s = new AprilTagPipelineSettings();
        s.cameraAutoExposure = true;
        s.cameraTagAwareExposure = true;
        s.cameraTagWhiteTarget = 75;
        s.cameraBrightness = 30;
        return s;
    }

    private static TagExposureSample tags(double white, long now) {
        // the frame mean follows the target, as it does while the AE is within its range
        return new TagExposureSample(
                2, white, white * 0.15, Math.min(255, white * 1.05), white * 0.6, 0, now);
    }

    private static TagExposureSample noTags(double clipped, long now) {
        return new TagExposureSample(0, Double.NaN, Double.NaN, Double.NaN, 80, clipped, now);
    }

    /** Runs steps with the scene's white = gain * target until it settles; returns the white. */
    private static double converge(TagAwareExposureController c, double gain, int steps) {
        var s = settings();
        long now = 1_000_000_000L;
        double white = 0;
        for (int i = 0; i < steps; i++) {
            white = Math.min(255, gain * c.target());
            c.setSampleForTest(tags(white, now));
            c.step(s, now);
            now += STEP;
        }
        return Math.min(255, gain * c.target());
    }

    @Test
    public void settlesTagWhiteAtTheTargetFromDark() {
        var c = new TagAwareExposureController(null, null);
        c.setTargetForTest(20);
        double white = converge(c, 1.5, 30);
        assertEquals(0.75 * 255, white, 0.75 * 255 * 0.07);
    }

    @Test
    public void comesDownFromClippedTags() {
        var c = new TagAwareExposureController(null, null);
        c.setTargetForTest(220); // white = 4 x 220, far past clipping
        double white = converge(c, 4.0, 40);
        assertTrue(white < 248, "tags no longer clipped: " + white);
        assertEquals(0.75 * 255, white, 0.75 * 255 * 0.07);
    }

    @Test
    public void stepsAreLimited() {
        var c = new TagAwareExposureController(null, null);
        c.setTargetForTest(10);
        long now = 1_000_000_000L;
        // a tag at 5 asks for x38; the frame is at the target, so the AE has room to respond
        c.setSampleForTest(new TagExposureSample(1, 5, 1, 5, 10, 0, now));
        c.step(settings(), now);
        assertEquals(10 * TagAwareExposureController.MAX_STEP_UP, c.target(), 1e-9);
    }

    @Test
    public void holdsWithoutTagsThenEasesToTheBaseline() {
        var c = new TagAwareExposureController(null, null);
        var s = settings();
        c.setTargetForTest(150);
        long now = 1_000_000_000L;
        c.setSampleForTest(tags(191, now)); // settled, so the target stays at 150
        c.step(s, now);
        assertEquals(150, c.target(), 1e-9);

        // tags gone: held for HOLD_NANOS
        for (long t = STEP; t < TagAwareExposureController.HOLD_NANOS; t += STEP) {
            c.setSampleForTest(noTags(0, now + t));
            c.step(s, now + t);
            assertEquals(150, c.target(), 1e-9);
        }
        // then towards the pipeline's Brightness (30% -> 76.5)
        long t = now + TagAwareExposureController.HOLD_NANOS;
        for (int i = 0; i < 60; i++, t += STEP) {
            c.setSampleForTest(noTags(0, t));
            c.step(s, t);
        }
        assertEquals(TagAwareExposureController.baseline(s), c.target(), 1.0);
    }

    @Test
    public void backsOffClippedFramesWithoutTags() {
        var c = new TagAwareExposureController(null, null);
        var s = settings();
        double base = TagAwareExposureController.baseline(s);
        c.setTargetForTest(base);
        long t = 1_000_000_000L;
        for (int i = 0; i < 5; i++, t += STEP) {
            c.setSampleForTest(noTags(0.10, t)); // a spotlight filling 10% of the frame
            c.step(s, t);
        }
        assertTrue(c.target() < base * 0.7, "came down: " + c.target());
        // with 2% clipped (between the thresholds) it neither climbs back nor keeps falling
        double held = c.target();
        for (int i = 0; i < 5; i++, t += STEP) {
            c.setSampleForTest(noTags(0.02, t));
            c.step(s, t);
        }
        assertEquals(held, c.target(), 1e-9);
    }

    @Test
    public void noWindUpWhenTheCameraIsAtItsLimit() {
        // A dark room: exposure and gain maxed, the frame far below any target, a dim tag in view.
        var c = new TagAwareExposureController(null, null);
        var s = settings();
        double base = TagAwareExposureController.baseline(s);
        c.setTargetForTest(base);
        long t = 1_000_000_000L;
        for (int i = 0; i < 20; i++, t += STEP) {
            c.setSampleForTest(new TagExposureSample(1, 28, 3, 28, 3.5, 0, t));
            c.step(s, t);
        }
        assertEquals(base, c.target(), 1e-9, "not raised past the baseline");

        // already wound up (the light went out after it settled high): eases back to the baseline
        c.setTargetForTest(220);
        for (int i = 0; i < 40; i++, t += STEP) {
            c.setSampleForTest(new TagExposureSample(1, 28, 3, 28, 3.5, 0, t));
            c.step(s, t);
        }
        assertEquals(base, c.target(), 1.0);
    }

    /** A tag with this white and contrast (both 0 to 255), the frame at the target. */
    private static TagExposureSample tag(double white, double contrast, double target, long now) {
        return new TagExposureSample(1, white, white - contrast, white, target * 0.6, 0, now);
    }

    @Test
    public void holdsAtThePreferredExposureRatherThanBrighten() {
        // Gain at its ceiling and the exposure at the preferred 1 ms; the tags are under Tag
        // Brightness (50%) but well over the minimum contrast: no more exposure.
        var c = new TagAwareExposureController(null, null);
        var s = settings();
        s.cameraTagWhiteTarget = 50;
        c.setTargetForTest(60);
        c.setCameraForTest(1000, 10.67, 10.67);
        long t = 1_000_000_000L;
        c.setSampleForTest(tag(90, 70, 60, t));
        c.step(s, t);
        assertEquals(60, c.target(), 1e-9);
    }

    @Test
    public void goesPastThePreferredExposureForDimTags() {
        // Same, but the tags' contrast (5%) is under the minimum (20%): the light demands it.
        var c = new TagAwareExposureController(null, null);
        var s = settings();
        s.cameraTagWhiteTarget = 50;
        c.setTargetForTest(60);
        c.setCameraForTest(1000, 10.67, 10.67);
        long t = 1_000_000_000L;
        c.setSampleForTest(tag(30, 13, 60, t));
        c.step(s, t);
        assertTrue(c.target() > 60, "raised: " + c.target());
    }

    @Test
    public void comesBackToThePreferredExposureWhenTagsAreClear() {
        // Past the preferred (3 ms, gain at its ceiling) with plenty of contrast: trim, but only
        // down to what keeps the contrast over the minimum.
        var c = new TagAwareExposureController(null, null);
        var s = settings();
        s.cameraTagWhiteTarget = 50;
        c.setTargetForTest(100);
        c.setCameraForTest(3000, 10.67, 10.67);
        long t = 1_000_000_000L;
        c.setSampleForTest(tag(127, 100, 100, t));
        c.step(s, t);
        assertTrue(c.target() < 100, "lowered: " + c.target());
        // within the band (contrast 1.3x the minimum): holds
        c.setTargetForTest(100);
        c.setSampleForTest(tag(127, 0.2 * 255 * 1.3, 100, t + STEP));
        c.step(s, t + STEP);
        assertEquals(100, c.target(), 1e-9);
    }

    @Test
    public void steersNormallyWhileGainHasRoom() {
        // Under the preferred exposure with gain to spare: aims at Tag Brightness as before.
        var c = new TagAwareExposureController(null, null);
        var s = settings();
        s.cameraTagWhiteTarget = 50;
        c.setTargetForTest(60);
        c.setCameraForTest(950, 4.0, 10.67);
        long t = 1_000_000_000L;
        c.setSampleForTest(tag(90, 70, 60, t));
        c.step(s, t);
        assertTrue(c.target() > 60, "raised: " + c.target());
    }

    @Test
    public void staleSamplesAreIgnored() {
        var c = new TagAwareExposureController(null, null);
        var s = settings();
        c.setTargetForTest(100);
        long now = 10_000_000_000L;
        c.setSampleForTest(tags(30, now - 2 * TagAwareExposureController.SAMPLE_MAX_AGE_NANOS));
        c.step(s, now); // no fresh tags, none ever seen: eases toward baseline, not up
        assertTrue(c.target() < 100);
    }
}
