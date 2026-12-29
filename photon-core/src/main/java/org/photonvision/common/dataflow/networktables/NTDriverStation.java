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

import java.util.EnumSet;
import org.photonvision.common.logging.LogGroup;
import org.photonvision.common.logging.Logger;
import org.wpilib.hardware.hal.ControlWord;
import org.wpilib.networktables.BooleanSubscriber;
import org.wpilib.networktables.IntegerSubscriber;
import org.wpilib.networktables.NetworkTable;
import org.wpilib.networktables.NetworkTableEvent.Kind;
import org.wpilib.networktables.NetworkTableInstance;
import org.wpilib.networktables.StringSubscriber;
import org.wpilib.networktables.StructSubscriber;

// Helper to print when the robot transitions modes
public class NTDriverStation {
    private static final Logger logger = new Logger(NTDriverStation.class, LogGroup.NetworkTables);

    private final StructSubscriber<ControlWord> controlWord;

    private StringSubscriber eventName;
    private IntegerSubscriber matchNumber;
    private IntegerSubscriber replayNumber;
    private IntegerSubscriber matchType;
    private BooleanSubscriber isRedAlliance;
    private IntegerSubscriber stationNumber;

    private String lastState = "disabled";

    public NTDriverStation(NetworkTableInstance inst) {
        NetworkTable fmsTable = inst.getTable("DriverStation");
        this.controlWord =
                fmsTable.getStructTopic("ControlWord", ControlWord.struct)
                        .subscribe(new ControlWord());
        this.eventName = fmsTable.getStringTopic("EventName").subscribe("");
        this.matchType = fmsTable.getIntegerTopic("MatchType").subscribe(0);
        this.matchNumber = fmsTable.getIntegerTopic("MatchNumber").subscribe(0);
        this.replayNumber = fmsTable.getIntegerTopic("ReplayNumber").subscribe(0);

        this.isRedAlliance = fmsTable.getBooleanTopic("IsRedAlliance").subscribe(true);
        this.stationNumber = fmsTable.getIntegerTopic("StationNumber").subscribe(0);

        inst.addListener(
                controlWord,
                EnumSet.of(Kind.VALUE_ALL),
                event -> printTransition(controlWord.get()));
        printTransition(controlWord.get());
    }

    private synchronized void printTransition(ControlWord word) {
        String state = describe(word);
        if (state.equals(lastState)) return;
        logger.info("ROBOT TRANSITIONED MODES! From " + lastState + " to " + state);
        lastState = state;
        printMatchData();
    }

    static String describe(ControlWord word) {
        String state = word.isEnabled() ? "enabled in " + word.getRobotMode() : "disabled";
        if (word.isEStopped()) state += ", emergency-stopped";
        if (word.isFMSAttached()) state += ", connected to the field";
        return state;
    }

    private void printMatchData() {
        // this information seems to be published at the same time
        String event = eventName.get();
        if (event.isBlank()) {
            // nothing to log
            return;
        }
        String type =
                switch ((int) matchType.get()) {
                    case 1 -> "P";
                    case 2 -> "Q";
                    case 3 -> "E";
                    default -> "";
                };
        var match = String.valueOf(matchNumber.get());
        var replay = replayNumber.get();

        var station = (isRedAlliance.get() ? "RED" : "BLUE") + stationNumber.get();

        var message =
                "Event: "
                        + event
                        + ", Match: "
                        + type
                        + match
                        + ", Replay: "
                        + replay
                        + ", Station: "
                        + station;
        logger.info(message);
    }
}
