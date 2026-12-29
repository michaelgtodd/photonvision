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
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDateTime;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class RecordingFolderTest {
    private static final LocalDateTime NOW = LocalDateTime.of(2027, 3, 6, 14, 5, 9);

    @Test
    void numbersGoUp(@TempDir Path temp) throws IOException {
        var folder = new RecordingFolder(temp.resolve("new"));
        assertTrue(folder.freeBytes() > 0);
        Path first = folder.next(NOW, "");
        assertEquals("0001_2027-03-06_14-05-09.wpilog", first.getFileName().toString());
        Files.createFile(first);
        // The clock can be wrong after a battery change. The number still goes up.
        Path second = folder.next(NOW.minusYears(50), "NE/CMP: 1_Q12");
        assertEquals(
                "0002_1977-03-06_14-05-09_NE_CMP_1_Q12.wpilog", second.getFileName().toString());
    }

    @Test
    void deletesOnlyTheOldestRecordings(@TempDir Path temp) throws IOException {
        for (int i = 1; i <= 4; i++)
            Files.write(temp.resolve("000" + i + "_x.wpilog"), new byte[100]);
        Files.write(temp.resolve("notes.txt"), new byte[1000]);
        Files.write(temp.resolve("mine.wpilog"), new byte[1000]);
        var folder = new RecordingFolder(temp);
        folder.trim(250);
        assertFalse(Files.exists(temp.resolve("0001_x.wpilog")));
        assertFalse(Files.exists(temp.resolve("0002_x.wpilog")));
        assertTrue(Files.exists(temp.resolve("0003_x.wpilog")));
        folder.trim(0);
        assertFalse(Files.exists(temp.resolve("0003_x.wpilog")));
        assertTrue(Files.exists(temp.resolve("0004_x.wpilog")));
        assertTrue(Files.exists(temp.resolve("notes.txt")));
        assertTrue(Files.exists(temp.resolve("mine.wpilog")));
    }
}
