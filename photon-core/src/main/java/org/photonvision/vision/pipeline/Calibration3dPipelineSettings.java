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

package org.photonvision.vision.pipeline;

import org.opencv.core.Size;
import org.photonvision.vision.frame.FrameDivisor;
import org.photonvision.vision.opencv.ImageRotationMode;
import org.wpilib.math.util.UnitConversions;

public class Calibration3dPipelineSettings extends AdvancedPipelineSettings {
    public int boardHeight = 8;
    public int boardWidth = 8;
    public UICalibrationData.BoardType boardType = UICalibrationData.BoardType.CHESSBOARD;
    public UICalibrationData.TagFamily tagFamily = UICalibrationData.TagFamily.Dict_4X4_1000;
    public double gridSize = UnitConversions.inchesToMeters(1.0);
    public double markerSize = UnitConversions.inchesToMeters(0.75);

    public Size resolution = new Size(640, 480);
    public boolean useMrCal = true;
    public boolean useOldPattern = false;
    public boolean autoCalibrate = false;
    public boolean drawAllSnapshots;
    public boolean showExclusionZone = false;

    // Calibration works on the unrotated sensor image; only the picture shown to the user is turned
    // to match the camera's own rotation setting, so that a camera mounted upside down does not
    // look upside down while calibrating.
    public ImageRotationMode previewRotation = ImageRotationMode.DEG_0;

    /** The calibration picture is streamed no taller than this. */
    private static final int MAX_PREVIEW_HEIGHT = 480;

    /**
     * The divisor for the calibration picture shown to the user. Separate from {@link
     * #streamingFrameDivisor}, which is also the resolution chessboards are searched at.
     */
    public static FrameDivisor previewDivisor(int imageHeight) {
        for (var divisor : FrameDivisor.values()) {
            if (imageHeight / divisor.value <= MAX_PREVIEW_HEIGHT) return divisor;
        }
        return FrameDivisor.SIXTH;
    }

    public Calibration3dPipelineSettings() {
        super();
        this.cameraAutoExposure = true;
        this.inputShouldShow = true;
        this.outputShouldShow = true;
        this.streamingFrameDivisor = FrameDivisor.HALF;
        this.drawAllSnapshots = true;
    }
}
