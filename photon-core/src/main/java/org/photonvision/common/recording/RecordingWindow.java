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

/**
 * Decides what of the time is recorded: from some seconds before the robot is enabled until as long
 * after it is disabled.
 *
 * <p>Between autonomous and teleop a robot is disabled for a few seconds. That must not split a
 * match, so the file stays open until the time before a new enable could no longer touch what is in
 * it.
 *
 * <p>All times are nanoseconds on one clock. Not thread safe.
 */
class RecordingWindow {
    enum State {
        /** Nothing to write. Only the last {@code before} is kept. */
        WAITING,
        /** Everything that is kept, and all that comes, is written. */
        WRITING,
        /** The end is written, but the file is still open in case the robot is enabled again. */
        HOLDING
    }

    private final long before;
    private final long after;
    private final long longestLost;

    private boolean seenEnabled;
    private long lastEnabled;
    private boolean lost;
    private long lostSince;

    /**
     * @param before how much to record from before the robot is enabled
     * @param after how much to record after it is disabled
     * @param longestLost how long a robot that was enabled when the connection broke off counts as
     *     still enabled
     */
    RecordingWindow(long before, long after, long longestLost) {
        this.before = before;
        this.after = after;
        this.longestLost = longestLost;
    }

    /**
     * @param now the time
     * @param enabled whether the robot was enabled, by the last that was heard from it
     * @param connected whether there is a connection to the robot
     */
    State update(long now, boolean enabled, boolean connected) {
        if (connected) {
            lost = false;
        } else if (!lost) {
            lost = true;
            lostSince = now;
        }
        if (enabled && !(lost && now - lostSince > longestLost)) {
            seenEnabled = true;
            lastEnabled = now;
        }
        if (!seenEnabled) return State.WAITING;
        long since = now - lastEnabled;
        if (since <= after) return State.WRITING;
        if (since <= after + before) return State.HOLDING;
        seenEnabled = false;
        return State.WAITING;
    }

    /** What is older than this will not be recorded any more, unless it is being written. */
    long keepFrom(long now) {
        return now - before;
    }
}
