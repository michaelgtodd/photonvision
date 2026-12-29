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

package org.photonvision.common.networktables;

import org.wpilib.networktables.BooleanTopic;
import org.wpilib.networktables.IntegerTopic;
import org.wpilib.networktables.NetworkTableInstance;
import org.wpilib.networktables.StringTopic;

/** The match recorder on NetworkTables, for both PhotonVision and PhotonLib. */
public final class RecorderTopics {
    private static final String TABLE = "/photonvision/recorder/";

    private RecorderTopics() {}

    /** What the robot asks for. A change switches the mode. */
    public static BooleanTopic analysisModeRequest(NetworkTableInstance inst) {
        return inst.getBooleanTopic(TABLE + "analysisModeRequest");
    }

    /** The mode that is on. */
    public static BooleanTopic analysisMode(NetworkTableInstance inst) {
        return inst.getBooleanTopic(TABLE + "analysisMode");
    }

    /** Whether a file is being written. */
    public static BooleanTopic recording(NetworkTableInstance inst) {
        return inst.getBooleanTopic(TABLE + "recording");
    }

    /** The name of the newest recording. */
    public static StringTopic file(NetworkTableInstance inst) {
        return inst.getStringTopic(TABLE + "file");
    }

    /** How many pictures of the newest recording were left out because the disk was too slow. */
    public static IntegerTopic skippedPictures(NetworkTableInstance inst) {
        return inst.getIntegerTopic(TABLE + "skippedPictures");
    }
}
