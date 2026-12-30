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

package org.photonvision;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.photonvision.common.LoadJNI;
import org.wpilib.networktables.NetworkTableInstance;

class BuildInfoTest {
    private static final String DIRTY =
            """
            {"Commit":"0123abc","Branch":"main","CommitTime":"2026-12-30T01:02:03Z",\
            "BuildTime":"2026-12-30T04:05:06Z","Dirty":"true","ChangeCount":2,\
            "Changes":["modified: a \\"b\\".txt","untracked: c.txt"],"ChangesHash":"00ff",\
            "BuiltBy":"local build","Platform":"linuxarm64","Libraries":"OpenCV 1","Note":""}""";

    @BeforeAll
    static void load() {
        assertTrue(LoadJNI.loadLibraries());
    }

    @Test
    void linesOfChangedCode() {
        var lines = BuildInfo.lines(BuildInfo.parse(DIRTY));
        assertEquals(4, lines.size());
        assertEquals("Build: commit 0123abc of 2026-12-30T01:02:03Z, branch main", lines.get(0));
        assertEquals(
                "Build: uncommitted changes: yes (2), hash 00ff:"
                        + " modified: a \"b\".txt, untracked: c.txt",
                lines.get(1));
        assertEquals("Build: made 2026-12-30T04:05:06Z for linuxarm64, local build", lines.get(2));
    }

    @Test
    void notKnownIsNotClean() {
        var lines = BuildInfo.lines(BuildInfo.parse("{\"Note\":\"no git\"}"));
        assertEquals("Build: uncommitted changes: unknown", lines.get(1));
        assertEquals("Build: note: no git", lines.get(lines.size() - 1));
    }

    @Test
    void publishes() {
        try (var nt = NetworkTableInstance.create()) {
            var table = nt.getTable("build");
            BuildInfo.publish(table, BuildInfo.parse(DIRTY));
            assertEquals(PhotonVersion.versionString, table.getEntry("Version").getString(""));
            assertEquals("0123abc", table.getEntry("Commit").getString(""));
            assertEquals(
                    "modified: a \"b\".txt\nuntracked: c.txt",
                    table.getEntry("Changes").getString(""));
            assertTrue(table.getEntry("Json").getString("").contains("\"ChangeCount\":2,"));
            assertTrue(table.getTopic("Commit").isRetained());
        }
    }

    @Test
    void theBuildWroteIt() {
        assertNotNull(BuildInfo.class.getResource("/photonvision-build.json"));
        assertTrue(BuildInfo.lines().stream().noneMatch(line -> line.contains("did not write")));
    }
}
