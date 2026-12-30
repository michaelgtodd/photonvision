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

import static org.junit.jupiter.api.Assertions.*;

import java.io.IOException;
import java.net.ServerSocket;
import java.util.ArrayList;
import java.util.List;
import java.util.OptionalLong;
import java.util.function.BooleanSupplier;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.photonvision.common.LoadJNI;
import org.wpilib.networktables.NetworkTableInstance;
import org.wpilib.networktables.NetworkTablesJNI;
import org.wpilib.networktables.PubSubOption;
import org.wpilib.networktables.RawPublisher;
import org.wpilib.networktables.RawSubscriber;
import org.wpilib.networktables.TimestampedRaw;

class PublishTimesTest {
    private static final long MS = 1_000_000;
    private static final long SECOND = 1000 * MS;

    private static final PubSubOption[] EVERY_VALUE = {
        PubSubOption.periodic(0.005),
        PubSubOption.SEND_ALL,
        PubSubOption.KEEP_DUPLICATES,
        PubSubOption.pollStorage(10_000)
    };

    private NetworkTableInstance robot;
    private NetworkTableInstance camera;
    private RawSubscriber received;
    private RawPublisher results;
    private int port;

    @BeforeAll
    static void load() {
        LoadJNI.loadLibraries();
    }

    @BeforeEach
    void connect() throws Exception {
        try (var free = new ServerSocket(0)) {
            port = free.getLocalPort();
        } catch (IOException e) {
            throw new RuntimeException(e);
        }
        robot = NetworkTableInstance.create();
        camera = NetworkTableInstance.create();
        robot.startServer("", "127.0.0.1", "", port);
        received = robot.getRawTopic("/result").subscribe("raw", new byte[0], EVERY_VALUE);
        results = camera.getRawTopic("/result").publish("raw", EVERY_VALUE);
        camera.setServer("127.0.0.1", port);
        camera.startClient("camera");
        awaitConnection();
    }

    /** Until the robot knows the topic, NetworkTables only keeps the last value for it. */
    private void awaitConnection() throws InterruptedException {
        await(() -> camera.getServerTimeOffset().isPresent() && robot.getTopic("/result").exists());
    }

    @AfterEach
    void close() {
        camera.close();
        robot.close();
    }

    private static void await(BooleanSupplier done) throws InterruptedException {
        for (int i = 0; i < 1000 && !done.getAsBoolean(); i++) Thread.sleep(10);
        assertTrue(done.getAsBoolean(), "nothing happened for 10 s");
    }

    /** What the robot gets, once it is this many values. */
    private List<TimestampedRaw> receive(int count) throws InterruptedException {
        camera.flush();
        var all = new ArrayList<TimestampedRaw>();
        await(
                () -> {
                    all.addAll(List.of(received.readQueue()));
                    return all.size() >= count;
                });
        Thread.sleep(50);
        all.addAll(List.of(received.readQueue()));
        assertEquals(count, all.size(), "each result once");
        return all;
    }

    private static byte[] number(long value) {
        return java.nio.ByteBuffer.allocate(8).putLong(value).array();
    }

    private static long number(TimestampedRaw value) {
        return java.nio.ByteBuffer.wrap(value.value).getLong();
    }

    @Test
    void onlyCorrectsWithTwoGoodOffsets() {
        var tables = OptionalLong.of(100 * SECOND);
        assertEquals(12, PublishTimes.correction(100 * SECOND + 12, SECOND, tables));
        assertEquals(-12, PublishTimes.correction(100 * SECOND - 12, SECOND, tables));

        assertEquals(0, PublishTimes.correction(100 * SECOND + 12, SECOND, OptionalLong.empty()));
        assertEquals(
                0, PublishTimes.correction(0, Long.MAX_VALUE, tables), "no pong yet, so no offset");
        assertEquals(0, PublishTimes.correction(100 * SECOND + 12, 6 * SECOND, tables), "stale");
        assertEquals(
                0,
                PublishTimes.correction(3000 * SECOND, SECOND, tables),
                "one of them is from before the robot restarted");
    }

    @Test
    void neverGoesBack() {
        var times = new PublishTimes();
        var none = OptionalLong.empty();
        assertEquals(100, times.next(100, none));
        assertEquals(100, times.next(90, none));
        assertEquals(101, times.next(101, none));

        assertEquals(200, times.next(200, OptionalLong.of(7000)));
        assertEquals(230, times.next(210, OptionalLong.of(6970)), "7200 for the robot, as before");
        assertEquals(240, times.next(240, OptionalLong.of(6970)));
    }

    @Test
    void theRobotsClockCanStartAgain() {
        var times = new PublishTimes();
        times.next(100 * SECOND, OptionalLong.of(5000 * SECOND));
        assertEquals(130 * SECOND, times.next(130 * SECOND, OptionalLong.of(-120 * SECOND)));
    }

    /** The robot's clock runs ahead by 36 ppm, and slower after half an hour. */
    @Test
    void anHourOfDriftDoesNotShow() throws InterruptedException {
        long tables = camera.getServerTimeOffset().getAsLong();
        var times = new PublishTimes();
        long start = NetworkTablesJNI.now();
        long drift = 0;
        long largest = 0;
        for (int batch = 0; batch < 36; batch++) {
            for (int i = 0; i < 100; i++) {
                long now = start + (batch * 100L + i) * SECOND;
                drift += batch < 18 ? 36_000 : -50_000;
                long offset = tables + drift;
                results.set(
                        number(now + offset),
                        times.next(
                                now
                                        + PublishTimes.correction(
                                                offset, SECOND, camera.getServerTimeOffset()),
                                camera.getServerTimeOffset()));
                largest = Math.max(largest, Math.abs(drift));
            }
            for (var value : receive(100)) {
                assertEquals(number(value), value.serverTime, MS, "robot's time of a result");
            }
        }
        assertTrue(largest > 60 * MS, "NetworkTables alone would have been this wrong");
    }

    @Test
    void nothingIsLostWhenTheOffsetGoesDown() throws InterruptedException {
        var times = new PublishTimes();
        long start = NetworkTablesJNI.now();
        for (int i = 0; i < 100; i++) { // a result every 8 ms, and a step back of 40 ms
            long correction = i < 50 ? 30 * MS : -10 * MS;
            results.set(
                    number(i),
                    times.next(start + i * 8 * MS + correction, camera.getServerTimeOffset()));
        }
        var all = receive(100);
        for (int i = 0; i < 100; i++) assertEquals(i, number(all.get(i)));
    }

    /** NetworkTables measures its offset again, so that a large correction is gone at once. */
    @Test
    void nothingIsLostWhenNetworkTablesConnectsAgain() throws InterruptedException {
        var times = new PublishTimes();
        long hoursOfDrift = 900 * MS;
        for (int i = 0; i < 10; i++) {
            results.set(
                    number(i),
                    times.next(
                            NetworkTablesJNI.now() + hoursOfDrift, camera.getServerTimeOffset()));
        }
        receive(10);

        camera.stopClient();
        await(() -> !robot.getTopic("/result").exists());
        camera.startClient("camera");
        awaitConnection();
        Thread.sleep(100); // it sends the last value again
        received.readQueue();

        for (int i = 10; i < 30; i++) {
            results.set(
                    number(i), times.next(NetworkTablesJNI.now(), camera.getServerTimeOffset()));
        }
        var all = receive(20);
        for (int i = 0; i < 20; i++) assertEquals(10 + i, number(all.get(i)));
    }
}
