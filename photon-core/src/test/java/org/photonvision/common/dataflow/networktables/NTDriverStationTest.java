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

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.api.Test;
import org.wpilib.hardware.hal.ControlWord;
import org.wpilib.hardware.hal.RobotMode;

class NTDriverStationTest {
    @Test
    void describesTheRobot() {
        var word = new ControlWord();
        assertEquals("disabled", NTDriverStation.describe(word));
        word.update(0, RobotMode.AUTONOMOUS, true, false, true, true);
        assertEquals(
                "enabled in AUTONOMOUS, connected to the field", NTDriverStation.describe(word));
        word.update(0, RobotMode.TELEOPERATED, false, true, false, true);
        assertEquals("disabled, emergency-stopped", NTDriverStation.describe(word));
    }
}
