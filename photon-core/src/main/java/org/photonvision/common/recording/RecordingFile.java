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

import java.io.BufferedOutputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.Map;
import org.photonvision.common.dataflow.structures.PacketSerde;
import org.photonvision.targeting.PhotonPipelineResult;
import org.wpilib.hardware.hal.ControlWord;
import org.wpilib.util.struct.Struct;

/**
 * One .wpilog file. Its times are on the robot's clock. Not thread safe.
 *
 * <p>It writes the <a
 * href="https://github.com/wpilibsuite/allwpilib/blob/main/datalog/doc/datalog.adoc">format</a>
 * itself: WPILib's DataLogWriter leaves out data without a word when a record is large, as pictures
 * are, or when the disk is full.
 */
class RecordingFile implements AutoCloseable {
    private final Path path;
    private final FileOutputStream file;
    private final OutputStream out;
    private final long offsetNanos;
    private final Map<String, Integer> entries = new HashMap<>();
    private long bytes;

    /**
     * @param offsetNanos what to add to this computer's time to get the robot's. It stays the same
     *     for the whole file, so times in it never jump.
     */
    RecordingFile(Path path, long offsetNanos) throws IOException {
        this.path = path;
        this.offsetNanos = offsetNanos;
        file = new FileOutputStream(path.toFile());
        out = new BufferedOutputStream(file, 1 << 16);
        try {
            byte[] about = "PhotonVision match recorder".getBytes(StandardCharsets.UTF_8);
            var header = buffer(12 + about.length);
            header.put("WPILOG".getBytes(StandardCharsets.UTF_8)).putShort((short) 0x0100);
            put(header.putInt(about.length).put(about));
            addSchema(ControlWord.struct);
            addSchema(PhotonPipelineResult.photonStruct);
        } catch (IOException e) {
            file.close();
            throw e;
        }
    }

    private static ByteBuffer buffer(int size) {
        return ByteBuffer.allocate(size).order(ByteOrder.LITTLE_ENDIAN);
    }

    private void put(ByteBuffer data) throws IOException {
        out.write(data.array(), 0, data.position());
        bytes += data.position();
    }

    private void record(int entry, long time, byte[] data) throws IOException {
        // Bits for how many bytes the numbers have: entry 4, size 4, time 8
        put(buffer(17).put((byte) 0x7F).putInt(entry).putInt(data.length).putLong(time));
        out.write(data);
        bytes += data.length;
    }

    private int entry(String name, String type, long time) throws IOException {
        var known = entries.get(name);
        if (known != null) return known;
        int entry = entries.size() + 1; // 0 is for control records
        byte[] nameBytes = name.getBytes(StandardCharsets.UTF_8);
        byte[] typeBytes = type.getBytes(StandardCharsets.UTF_8);
        var start = buffer(17 + nameBytes.length + typeBytes.length);
        start.put((byte) 0).putInt(entry);
        start.putInt(nameBytes.length).put(nameBytes);
        start.putInt(typeBytes.length).put(typeBytes);
        start.putInt(0); // no metadata
        record(0, time, start.array());
        entries.put(name, entry);
        return entry;
    }

    private void addSchema(String name, String type, String schema) throws IOException {
        String entry = "/.schema/" + name;
        if (entries.containsKey(entry)) return;
        record(entry(entry, type, 1), 1, schema.getBytes(StandardCharsets.UTF_8));
    }

    private void addSchema(Struct<?> type) throws IOException {
        addSchema(type.getTypeString(), "structschema", type.getSchema());
        for (var inner : type.getNested()) addSchema(inner);
    }

    private void addSchema(PacketSerde<?> type) throws IOException {
        addSchema(type.getTypeString(), "photonstructschema", type.getSchema());
        for (var inner : type.getNestedPhotonMessages()) addSchema(inner);
        for (var inner : type.getNestedWpilibMessages()) addSchema(inner);
    }

    Path path() {
        return path;
    }

    long bytes() {
        return bytes;
    }

    void write(String name, String type, long localNanos, byte[] data) throws IOException {
        long time = Math.max(1, (localNanos + offsetNanos) / 1000);
        record(entry(name, type, time), time, data);
    }

    /** Makes sure that what was written survives a loss of power. */
    void sync() throws IOException {
        out.flush();
        file.getFD().sync();
    }

    @Override
    public void close() throws IOException {
        try (file) {
            sync();
        }
    }
}
