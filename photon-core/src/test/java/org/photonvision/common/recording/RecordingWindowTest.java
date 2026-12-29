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

package org.photonvision.common.recording;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.api.Test;
import org.photonvision.common.recording.RecordingWindow.State;

class RecordingWindowTest {
    private static final long SECOND = 1_000_000_000L;

    private final RecordingWindow window =
            new RecordingWindow(15 * SECOND, 15 * SECOND, 60 * SECOND);

    private State at(double seconds, boolean enabled) {
        return window.update((long) (seconds * SECOND), enabled, true);
    }

    @Test
    void recordsUntil15SecondsAfterDisabling() {
        assertEquals(State.WAITING, at(0, false));
        assertEquals(State.WRITING, at(100, true));
        assertEquals(State.WRITING, at(114.9, false));
        assertEquals(State.HOLDING, at(115.1, false));
        assertEquals(State.HOLDING, at(129.9, false));
        assertEquals(State.WAITING, at(130.1, false));
        assertEquals(State.WAITING, at(500, false));
    }

    @Test
    void autoAndTeleopAreOneRecording() {
        at(100, true);
        at(120, true); // the end of autonomous
        for (double t = 120.1; t < 125; t += 0.1) assertEquals(State.WRITING, at(t, false));
        assertEquals(State.WRITING, at(125, true));
        assertEquals(State.WRITING, at(260, true));
        assertEquals(State.WRITING, at(274, false));
        assertEquals(State.WAITING, at(291, false));
    }

    @Test
    void longerGapThatTheTimeBeforeStillCovers() {
        at(100, true);
        assertEquals(State.HOLDING, at(125, false));
        assertEquals(State.WRITING, at(128, true)); // it never was WAITING, so it is the same file
    }

    @Test
    void lostConnectionCountsAsEnabledForAMinute() {
        at(100, true);
        assertEquals(State.WRITING, window.update(110 * SECOND, true, false));
        assertEquals(State.WRITING, window.update(170 * SECOND, true, false));
        assertEquals(State.WRITING, window.update(184 * SECOND, true, false));
        assertEquals(State.HOLDING, window.update(186 * SECOND, true, false));
        assertEquals(State.WAITING, window.update(201 * SECOND, true, false));
        assertEquals(State.WRITING, window.update(300 * SECOND, true, true));
    }
}
