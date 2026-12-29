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

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.TreeMap;
import java.util.regex.Pattern;

/**
 * The folder with the recordings.
 *
 * <p>Each file's name begins with a number that goes up. The camera board has no clock that runs
 * without power, so dates can be wrong and don't say which recording is the oldest.
 */
class RecordingFolder {
    static final String EXTENSION = ".wpilog";
    private static final Pattern NAME = Pattern.compile("(\\d{4,9})_.*\\.wpilog");
    private static final DateTimeFormatter DATE =
            DateTimeFormatter.ofPattern("yyyy-MM-dd_HH-mm-ss");

    private final Path folder;

    RecordingFolder(Path folder) {
        this.folder = folder;
    }

    Path path() {
        return folder;
    }

    /** The recordings by their numbers, oldest first. Other files are left out. */
    private TreeMap<Long, List<Path>> list() throws IOException {
        var recordings = new TreeMap<Long, List<Path>>();
        if (!Files.isDirectory(folder)) return recordings;
        try (var files = Files.list(folder)) {
            for (Path file : (Iterable<Path>) files::iterator) {
                var name = NAME.matcher(file.getFileName().toString());
                if (name.matches()) {
                    recordings
                            .computeIfAbsent(Long.parseLong(name.group(1)), n -> new ArrayList<>())
                            .add(file);
                }
            }
        }
        return recordings;
    }

    /**
     * The name for a new recording.
     *
     * @param match the event and match, or empty
     */
    Path next(LocalDateTime now, String match) throws IOException {
        Files.createDirectories(folder);
        var recordings = list();
        long number = recordings.isEmpty() ? 1 : recordings.lastKey() + 1;
        String safe = match.replaceAll("[^A-Za-z0-9-]+", "_").replaceAll("^_+|_+$", "");
        return folder.resolve(
                "%04d_%s%s%s"
                        .formatted(
                                number,
                                DATE.format(now),
                                safe.isEmpty() ? "" : "_" + safe,
                                EXTENSION));
    }

    /**
     * Deletes the oldest recordings until the rest is no larger than this. The newest one stays.
     */
    void trim(long mostBytes) throws IOException {
        var files = new ArrayList<Path>();
        list().values().forEach(files::addAll);
        long total = 0;
        for (Path file : files) total += Files.size(file);
        for (int i = 0; i < files.size() - 1 && total > mostBytes; i++) {
            long size = Files.size(files.get(i));
            Files.delete(files.get(i));
            total -= size;
        }
    }

    long freeBytes() throws IOException {
        Path existing = folder.toAbsolutePath();
        while (!Files.exists(existing)) existing = existing.getParent();
        return Files.getFileStore(existing).getUsableSpace();
    }
}
