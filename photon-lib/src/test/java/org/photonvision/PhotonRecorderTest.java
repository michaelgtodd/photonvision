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

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.photonvision.jni.LibraryLoader;
import org.wpilib.networktables.NetworkTableInstance;

class PhotonRecorderTest {
    @BeforeAll
    static void load() {
        assertTrue(LibraryLoader.loadWpiLibraries());
    }

    @Test
    void asksForTheModeAndShowsTheRealOne() {
        try (var inst = NetworkTableInstance.create();
                var recorder = new PhotonRecorder(inst);
                var request =
                        inst.getBooleanTopic("/photonvision/recorder/analysisModeRequest")
                                .subscribe(false);
                var mode = inst.getBooleanTopic("/photonvision/recorder/analysisMode").publish();
                var recording = inst.getBooleanTopic("/photonvision/recorder/recording").publish();
                var file = inst.getStringTopic("/photonvision/recorder/file").publish()) {
            recorder.setAnalysisMode(true);
            assertTrue(request.get());
            assertFalse(recorder.isAnalysisMode()); // PhotonVision has not answered yet
            mode.set(true);
            recording.set(true);
            file.set("0001.wpilog");
            assertTrue(recorder.isAnalysisMode());
            assertTrue(recorder.isRecording());
            assertEquals("0001.wpilog", recorder.getFileName());
            recorder.setAnalysisMode(false);
            assertFalse(request.get());
        }
    }
}
