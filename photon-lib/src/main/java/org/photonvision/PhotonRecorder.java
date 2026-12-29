/*
 * MIT License
 *
 * Copyright (c) PhotonVision
 *
 * Permission is hereby granted, free of charge, to any person obtaining a copy
 * of this software and associated documentation files (the "Software"), to deal
 * in the Software without restriction, including without limitation the rights
 * to use, copy, modify, merge, publish, distribute, sublicense, and/or sell
 * copies of the Software, and to permit persons to whom the Software is
 * furnished to do so, subject to the following conditions:
 *
 * The above copyright notice and this permission notice shall be included in all
 * copies or substantial portions of the Software.
 *
 * THE SOFTWARE IS PROVIDED "AS IS", WITHOUT WARRANTY OF ANY KIND, EXPRESS OR
 * IMPLIED, INCLUDING BUT NOT LIMITED TO THE WARRANTIES OF MERCHANTABILITY,
 * FITNESS FOR A PARTICULAR PURPOSE AND NONINFRINGEMENT. IN NO EVENT SHALL THE
 * AUTHORS OR COPYRIGHT HOLDERS BE LIABLE FOR ANY CLAIM, DAMAGES OR OTHER
 * LIABILITY, WHETHER IN AN ACTION OF CONTRACT, TORT OR OTHERWISE, ARISING FROM,
 * OUT OF OR IN CONNECTION WITH THE SOFTWARE OR THE USE OR OTHER DEALINGS IN THE
 * SOFTWARE.
 */

package org.photonvision;

import org.photonvision.common.networktables.RecorderTopics;
import org.wpilib.networktables.BooleanPublisher;
import org.wpilib.networktables.BooleanSubscriber;
import org.wpilib.networktables.NetworkTableInstance;
import org.wpilib.networktables.StringSubscriber;

/**
 * PhotonVision's match recorder: it records what the cameras see from 15 seconds before the robot
 * is enabled to 15 seconds after. That happens on its own. This is for switching its analysis mode
 * and for seeing what it does.
 *
 * <p>Only our fork of PhotonVision has it.
 */
public class PhotonRecorder implements AutoCloseable {
    private final BooleanPublisher analysisModeRequest;
    private final BooleanSubscriber analysisMode;
    private final BooleanSubscriber recording;
    private final StringSubscriber file;

    /** Uses the default NetworkTables instance. */
    public PhotonRecorder() {
        this(NetworkTableInstance.getDefault());
    }

    /**
     * Uses another NetworkTables instance.
     *
     * @param instance the instance that PhotonVision is connected to
     */
    public PhotonRecorder(NetworkTableInstance instance) {
        analysisModeRequest = RecorderTopics.analysisModeRequest(instance).publish();
        analysisMode = RecorderTopics.analysisMode(instance).subscribe(false);
        recording = RecorderTopics.recording(instance).subscribe(false);
        file = RecorderTopics.file(instance).subscribe("");
    }

    /**
     * Switches between recording all pictures at full size and 30 fps (analysis), and at half size
     * and 15 fps (normal). It works at any time, also during a recording. The files get about seven
     * times as large.
     *
     * <p>PhotonVision acts when this changes, so its settings page can still switch the mode too.
     *
     * @param analysis true for analysis, false for normal
     */
    public void setAnalysisMode(boolean analysis) {
        analysisModeRequest.set(analysis);
    }

    /**
     * Whether PhotonVision is in analysis mode. This is what it says itself, so it follows {@link
     * #setAnalysisMode} a moment later, and stays false without a connection.
     *
     * @return true in analysis mode
     */
    public boolean isAnalysisMode() {
        return analysisMode.get();
    }

    /**
     * Whether a recording is being written now.
     *
     * @return true while recording
     */
    public boolean isRecording() {
        return recording.get();
    }

    /**
     * The name of the newest recording on the camera computer.
     *
     * @return the file's name, or empty if there is none since PhotonVision started
     */
    public String getFileName() {
        return file.get();
    }

    @Override
    public void close() {
        analysisModeRequest.close();
        analysisMode.close();
        recording.close();
        file.close();
    }
}
