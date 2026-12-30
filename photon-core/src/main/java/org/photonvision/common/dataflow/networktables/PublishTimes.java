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

import java.util.OptionalLong;

/**
 * Says which time to publish a value with, so that it arrives with the right one on the robot.
 *
 * <p>NetworkTables adds its own offset to every time it sends. It measures that offset with a
 * single ping when it connects and never again, so it is off by half of that ping's delay, and by
 * whatever the two clocks have drifted apart since. Our time sync keeps measuring. Adding the
 * difference between the two offsets first makes NetworkTables' own one cancel out.
 *
 * <p>One of these belongs to one topic, or to topics that are always published together.
 */
class PublishTimes {
    /** After this long without an answer from the server, our offset is not used. */
    static final long LONGEST_WITHOUT_PONG_NS = 5_000_000_000L;

    /**
     * The two offsets measure the same thing. If they differ by more than this, one of them is from
     * before the server restarted. Drift alone takes many hours to get there.
     */
    static final long LARGEST_CORRECTION_NS = 5_000_000_000L;

    private long last = 0;
    private long lastOnServer = 0;

    /**
     * What to add to a local time before NetworkTables gets it.
     *
     * @param offset our offset from local to server time
     * @param sincePong how long ago the server last answered our time sync
     * @param tablesOffset NetworkTables' offset, empty if it is not connected
     * @return the correction in ns, or 0 to leave NetworkTables' time as it is
     */
    static long correction(long offset, long sincePong, OptionalLong tablesOffset) {
        if (tablesOffset.isEmpty() || sincePong < 0 || sincePong > LONGEST_WITHOUT_PONG_NS)
            return 0;
        long correction = offset - tablesOffset.getAsLong();
        return Math.abs(correction) > LARGEST_CORRECTION_NS ? 0 : correction;
    }

    /**
     * The time to publish with. It never goes back, even if the correction does: NetworkTables
     * drops values that are older than the last one, but not ones that are as old.
     *
     * <p>That holds for the local time, and for the server's, which the robot compares with. When
     * NetworkTables connects again, its new offset can be a little lower than the one before.
     *
     * @param time the local time, corrected
     * @param tablesOffset NetworkTables' offset, empty if it is not connected
     * @return the local time to publish with
     */
    synchronized long next(long time, OptionalLong tablesOffset) {
        last = Math.max(last, time);
        if (tablesOffset.isPresent()) {
            long offset = tablesOffset.getAsLong();
            long behind = lastOnServer - (last + offset);
            // much further behind: the server's clock started again, and it knows no old values
            if (behind > 0 && behind <= LARGEST_CORRECTION_NS) last += behind;
            lastOnServer = last + offset;
        }
        return last;
    }
}
