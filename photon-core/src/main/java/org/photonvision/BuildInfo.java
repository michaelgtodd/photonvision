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

import io.avaje.jsonb.JsonType;
import io.avaje.jsonb.Jsonb;
import io.avaje.jsonb.Types;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.wpilib.networktables.NetworkTable;

/**
 * Which code this program was built from: the commit, and the files that were different from it.
 * The build writes it, see shared/buildInfo.gradle. What is not known is "unknown", and then Note
 * says why.
 */
public final class BuildInfo {
    private static final String FILE = "/photonvision-build.json";
    private static final String UNKNOWN = "unknown";
    private static final List<String> NAMES =
            List.of(
                    "Version",
                    "Commit",
                    "Branch",
                    "CommitTime",
                    "BuildTime",
                    "Dirty",
                    "Changes",
                    "ChangesHash",
                    "BuiltBy",
                    "Platform",
                    "Libraries",
                    "Note");
    private static final JsonType<Map<String, Object>> TYPE =
            Jsonb.instance().type(Types.mapOf(Object.class));

    private static final Map<String, Object> info = read();

    private BuildInfo() {}

    private static Map<String, Object> read() {
        try (var in = BuildInfo.class.getResourceAsStream(FILE)) {
            if (in != null) return parse(new String(in.readAllBytes(), StandardCharsets.UTF_8));
        } catch (IOException | RuntimeException e) {
            // The same as without the file
        }
        return parse("{\"Note\":\"the build did not write it\"}");
    }

    static Map<String, Object> parse(String json) {
        var values = new LinkedHashMap<String, Object>();
        for (String name : NAMES) values.put(name, UNKNOWN);
        values.putAll(TYPE.fromJson(json));
        values.put("Version", PhotonVersion.versionString);
        values.put("JavaVersion", System.getProperty("java.version"));
        return values;
    }

    /** Everything as JSON. */
    public static String json() {
        return TYPE.toJson(info);
    }

    /** For the start of a log. */
    public static List<String> lines() {
        return lines(info);
    }

    static List<String> lines(Map<String, Object> info) {
        var lines = new ArrayList<String>();
        lines.add(
                "Build: commit %s of %s, branch %s"
                        .formatted(
                                text(info, "Commit"),
                                text(info, "CommitTime"),
                                text(info, "Branch")));
        lines.add(
                "Build: uncommitted changes: "
                        + switch (text(info, "Dirty")) {
                            case "true" ->
                                    "yes (%s), hash %s: %s"
                                            .formatted(
                                                    text(info, "ChangeCount"),
                                                    text(info, "ChangesHash"),
                                                    text(info, "Changes").replace("\n", ", "));
                            case "false" -> "no";
                            default -> UNKNOWN;
                        });
        lines.add(
                "Build: made %s for %s, %s"
                        .formatted(
                                text(info, "BuildTime"),
                                text(info, "Platform"),
                                text(info, "BuiltBy")));
        lines.add(
                "Build: %s; running on Java %s"
                        .formatted(text(info, "Libraries"), text(info, "JavaVersion")));
        String note = text(info, "Note");
        if (!note.isEmpty()) lines.add("Build: note: " + note);
        return lines;
    }

    /**
     * Publishes each value, and Json with all of them. They stay on the server when this computer
     * disconnects, so a log that the robot starts later has them too.
     */
    public static void publish(NetworkTable table) {
        publish(table, info);
    }

    static void publish(NetworkTable table, Map<String, Object> info) {
        for (String name : info.keySet()) publish(table, name, text(info, name));
        publish(table, "Json", TYPE.toJson(info));
    }

    private static void publish(NetworkTable table, String name, String value) {
        var entry = table.getEntry(name);
        entry.setString(value);
        entry.getTopic().setRetained(true);
    }

    private static String text(Map<String, Object> info, String name) {
        return switch (info.get(name)) {
            case null -> UNKNOWN;
            case List<?> list when list.isEmpty() -> "none";
            case List<?> list -> String.join("\n", list.stream().map(String::valueOf).toList());
            case Object value -> value.toString();
        };
    }
}
