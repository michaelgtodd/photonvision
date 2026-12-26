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

package org.photonvision.vision.camera.USBCameras;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Optional;
import java.util.stream.Collectors;
import org.photonvision.common.configuration.CameraConfiguration;
import org.photonvision.vision.camera.CameraQuirk;
import org.photonvision.vision.processes.VisionSourceSettables;
import org.wpilib.util.PixelFormat;
import org.wpilib.vision.camera.UsbCamera;
import org.wpilib.vision.camera.VideoException;
import org.wpilib.vision.camera.VideoMode;
import org.wpilib.vision.camera.VideoProperty;

public class GenericUSBCameraSettables extends VisionSourceSettables {
    // We need to remember the last exposure set when exiting
    // auto exposure mode so we can restore it
    protected double lastExposureRaw = -1;

    // Some cameras need logic where we re-apply brightness after changing exposure
    protected int lastBrightness = -1;

    protected VideoProperty exposureAbsProp = null;
    protected VideoProperty autoExposureProp = null;
    protected VideoProperty wbTempProp = null;

    protected double minExposure = 1;
    protected double maxExposure = 80000;

    protected double minWhiteBalanceTemp = 1;
    protected double maxWhiteBalanceTemp = 4000;
    protected int lastWhiteBalanceTemp = 4000;

    protected static final int PROP_AUTO_EXPOSURE_ENABLED = 3;
    protected static final int PROP_AUTO_EXPOSURE_DISABLED = 1;

    protected UsbCamera camera;
    protected CameraConfiguration configuration;

    public GenericUSBCameraSettables(CameraConfiguration configuration, UsbCamera camera) {
        super(configuration);

        this.configuration = configuration;
        this.camera = camera;

        // TODO - how should this work post-refactor???
        if (!configuration.cameraQuirks.hasQuirk(CameraQuirk.StickyFPS)) {
            if (!videoModes.isEmpty()) {
                setVideoMode(videoModes.get(0)); // fixes double FPS set
            }
        }
    }

    protected void setUpWhiteBalanceProperties() {
        wbTempProp = findProperty("white_balance_temperature", "WhiteBalance").orElse(null);
        if (wbTempProp != null) {
            this.minWhiteBalanceTemp = wbTempProp.getMin();
            this.maxWhiteBalanceTemp = wbTempProp.getMax();
        }
    }

    protected void setUpExposureProperties() {
        // Photonvision needs to be able to control absolute exposure. Make sure we can
        // first.
        var expProp =
                findProperty(
                        "raw_exposure_absolute",
                        "raw_exposure_time_absolute",
                        "exposure",
                        "raw_Exposure");

        if (expProp.isEmpty()) {
            logger.warn("Could not find exposure property");
            return;
        } else {
            exposureAbsProp = expProp.get();
            this.minExposure = exposureAbsProp.getMin();
            this.maxExposure = exposureAbsProp.getMax();
        }

        // Photonvision needs to be able to control auto exposure. Make sure we can
        // first.
        var autoExpProp = findProperty("exposure_auto", "auto_exposure");

        if (autoExpProp.isPresent()) {
            autoExposureProp = autoExpProp.get();
        }
    }

    public void setAllCamDefaults() {
        // Common settings for all cameras to attempt to get their image
        // as close as possible to what we want for image processing
        softSet(
                "image_stabilization",
                0); // No image stabilization, as this will throw off odometry
        softSet("power_line_frequency", 2); // Assume 60Hz USA
        softSet("scene_mode", 0); // no presets
        softSet("exposure_metering_mode", 0);
        softSet("exposure_dynamic_framerate", 0);
        softSet("focus_auto", 0);
        softSet("focus_absolute", 0); // Focus into infinity
    }

    @Override
    public void setWhiteBalanceTemp(double tempNumber) {
        if (wbTempProp == null) {
            // bail
            return;
        }

        try {
            int temp = (int) Math.round(tempNumber);

            softSet("white_balance_automatic", 0);

            int propVal = (int) Math.clamp(temp, minWhiteBalanceTemp, maxWhiteBalanceTemp);

            logger.debug(
                    "Setting property "
                            + wbTempProp.getName()
                            + " to "
                            + propVal
                            + " (user requested "
                            + temp
                            + " degrees)");

            wbTempProp.set(propVal);

            this.lastWhiteBalanceTemp = temp;

        } catch (VideoException e) {
            logger.error("Failed to set camera exposure!", e);
        }
    }

    @Override
    public void setAutoWhiteBalance(boolean autoWB) {
        logger.debug("Setting auto white balance to " + autoWB);

        if (autoWB) {
            // Seems to be a rpi-specific property?
            softSet("white_balance_automatic", 1);
        } else {
            softSet("white_balance_automatic", 0);

            if (wbTempProp != null) {
                wbTempProp.set(this.lastWhiteBalanceTemp);
            }
        }
    }

    @Override
    public void setAutoExposure(boolean cameraAutoExposure) {
        if ((configuration.cameraQuirks.hasQuirk(CameraQuirk.ArduOV9281Controls)
                        || configuration.cameraQuirks.hasQuirk(CameraQuirk.ArduOV9782Controls)
                        || configuration.cameraQuirks.hasQuirk(CameraQuirk.ArduOV2311Controls))
                && !cameraAutoExposure) {
            // OV9281, OV9782, and OV2311 on Linux seems to sometimes ignore our exposure requests
            // on first boot if we're in manual mode. Poking the camera into and out of auto
            // exposure seems to fix it.
            try {
                setAutoExposureImpl(false);
                Thread.sleep(2000);
                setAutoExposureImpl(true);
                Thread.sleep(2000);
                setAutoExposureImpl(false);
            } catch (InterruptedException e) {
                logger.error("Thread interrupted while setting OV9281 or OV9782 exposure!", e);
            }
        } else {
            setAutoExposureImpl(cameraAutoExposure);
        }
    }

    public void setAutoExposureImpl(boolean cameraAutoExposure) {
        logger.debug("Setting auto exposure to " + cameraAutoExposure);

        if (!cameraAutoExposure) {
            // Pick a bunch of reasonable setting defaults for vision processing
            softSet("auto_exposure_bias", 0);
            softSet("iso_sensitivity_auto", 0); // Disable auto ISO adjustment
            softSet("iso_sensitivity", 0); // Manual ISO adjustment
            if (autoExposureProp != null) autoExposureProp.set(PROP_AUTO_EXPOSURE_DISABLED);

            // Most cameras leave exposure time absolute at the last value from their AE
            // algorithm.
            // Set it back to the exposure slider value
            setExposureRaw(this.lastExposureRaw);

        } else {
            // Pick a bunch of reasonable setting to make the picture nice-for-humans
            softSet("auto_exposure_bias", 12);
            softSet("iso_sensitivity_auto", 1);
            softSet("iso_sensitivity", 1); // Manual ISO adjustment by default
            if (autoExposureProp != null) autoExposureProp.set(PROP_AUTO_EXPOSURE_ENABLED);
        }
    }

    @Override
    public double getMinExposureRaw() {
        return minExposure;
    }

    @Override
    public double getMaxExposureRaw() {
        return maxExposure;
    }

    @Override
    public void setExposureRaw(double exposureRaw) {
        if (exposureRaw >= 0.0) {
            try {
                if (autoExposureProp != null) autoExposureProp.set(PROP_AUTO_EXPOSURE_DISABLED);

                int propVal = (int) Math.clamp(exposureRaw, minExposure, maxExposure);

                logger.debug(
                        "Setting property "
                                + exposureAbsProp.getName()
                                + " to "
                                + propVal
                                + " (user requested "
                                + exposureRaw
                                + " μs)");

                exposureAbsProp.set(propVal);

                this.lastExposureRaw = exposureRaw;

            } catch (VideoException e) {
                logger.error("Failed to set camera exposure!", e);
            }
        }
    }

    @Override
    public void setBrightness(int brightness) {
        // A raw sensor (a CSI/GMSL head behind a VI node, say) has no brightness control at all.
        // cscore still creates a placeholder "brightness" property for it, and writing that fails
        // with an ioctl error every time a pipeline is applied. Skip it like any other absent
        // property rather than log an exception for a control that does not exist.
        VideoProperty prop = camera.getProperty("brightness");
        if (prop.getKind() == VideoProperty.Kind.NONE) {
            logger.debug("No property brightness for " + camera.getName() + " , skipping.");
            this.lastBrightness = brightness;
            return;
        }

        try {
            camera.setBrightness(brightness);
            this.lastBrightness = brightness;
        } catch (VideoException e) {
            logger.error("Failed to set camera brightness!", e);
        }
    }

    @Override
    public void setGain(int gain) {
        softSet("gain_automatic", 0);
        softSet("gain", gain);
    }

    // The AR0234 GMSL heads' driver (jetson-gmsl-quad-ar0234) adds this control; any camera that
    // has it runs its auto exposure on the sensor, with brightness as its target.
    private static final String PROP_AE_MAX_EXPOSURE = "ae_max_exposure";
    private static final String PROP_AE_PREFERRED_EXPOSURE = "ae_preferred_exposure";
    // The AR0234's AE stops raising analog gain at 10.67x (its 0x38 code), short of the 16x the
    // sensor has in manual mode.
    private static final double AE_MAX_GAIN = 10.67;

    @Override
    public boolean hasSensorAutoExposure() {
        return camera.getProperty(PROP_AE_MAX_EXPOSURE).getKind() != VideoProperty.Kind.NONE;
    }

    @Override
    public void setAutoExposureMaxRaw(double maxRaw) {
        if (!hasSensorAutoExposure()) return;
        // Exposure is in microseconds on these heads, as is the cap; 0 lets the AE use the frame.
        int us = maxRaw <= 0 || maxRaw >= maxExposure ? 0 : (int) Math.max(maxRaw, minExposure);
        logger.debug("Setting auto exposure cap to " + us + " us (0 = the whole frame)");
        softSet(PROP_AE_MAX_EXPOSURE, us);
    }

    @Override
    public void setAutoExposurePreferredRaw(double preferredRaw) {
        if (camera.getProperty(PROP_AE_PREFERRED_EXPOSURE).getKind() == VideoProperty.Kind.NONE)
            return;
        int us = preferredRaw <= 0 ? 0 : (int) Math.clamp(preferredRaw, minExposure, maxExposure);
        logger.debug("Setting auto exposure's preferred exposure to " + us + " us (0 = none)");
        softSet(PROP_AE_PREFERRED_EXPOSURE, us);
    }

    @Override
    public double getAutoExposureGain() {
        double g = readAeSysfs("ae_gain");
        return g > 0 ? g / 100.0 : -1;
    }

    @Override
    public double getAutoExposureMaxGain() {
        return hasSensorAutoExposure() ? AE_MAX_GAIN : -1;
    }

    @Override
    public void setAutoExposureTargetRaw(int target) {
        if (!hasSensorAutoExposure()) return;
        // cscore's "brightness" is a percentage (0 to 100) of the control's range; the control's
        // own value is "raw_brightness".
        softSet("raw_brightness", target);
    }

    // What the sensor's AE is using now. cscore caches control values when it opens the camera, so
    // the driver's volatile ae_exposure control cannot reach here; the driver also puts the AE's
    // exposure (us) and gain (x100) in sysfs on the sensor's I2C device, which the V4L2 name ends
    // with ("... 9-0013").
    private java.nio.file.Path aeSysfsDir = null;
    private boolean aeSysfsLooked = false;

    @Override
    public double getAutoExposureUsedRaw() {
        return readAeSysfs("ae_exposure_us");
    }

    private double readAeSysfs(String name) {
        if (!aeSysfsLooked) {
            aeSysfsLooked = true;
            var m =
                    java.util.regex.Pattern.compile("(\\d+-[0-9a-f]{4})$")
                            .matcher(camera.getInfo().name);
            if (m.find()) {
                var dir = java.nio.file.Path.of("/sys/bus/i2c/devices", m.group(1));
                if (java.nio.file.Files.isReadable(dir.resolve("ae_exposure_us"))) aeSysfsDir = dir;
            }
        }
        if (aeSysfsDir == null) return -1;
        try {
            return Double.parseDouble(
                    java.nio.file.Files.readString(aeSysfsDir.resolve(name)).trim());
        } catch (Exception e) {
            return -1;
        }
    }

    @Override
    public VideoMode getCurrentVideoMode() {
        // This returns the current video mode even if the camera is disconnected
        return camera.getVideoMode();
    }

    @Override
    public void setVideoModeInternal(VideoMode videoMode) {
        try {
            if (videoMode == null) {
                logger.error("Got a null video mode! Doing nothing...");
                return;
            }
            if (camera.setVideoMode(videoMode)) logger.debug("Failed to set video mode!");
        } catch (Exception e) {
            logger.error("Failed to set video mode!", e);
        }
    }

    private void cacheVideoModes() {
        List<VideoMode> videoModesList = new ArrayList<>();
        try {
            for (VideoMode videoMode : camera.enumerateVideoModes()) {
                // Filter grey modes
                if (videoMode.pixelFormat == PixelFormat.GRAY
                        || videoMode.pixelFormat == PixelFormat.UNKNOWN) {
                    continue;
                }

                if (configuration.cameraQuirks.hasQuirk(CameraQuirk.FPSCap100)
                        && videoMode.fps > 100) {
                    continue;
                }

                if (configuration.cameraQuirks.hasQuirk(CameraQuirk.MJPEGOnly)
                        && videoMode.pixelFormat != PixelFormat.MJPEG) {
                    continue;
                }

                videoModesList.add(videoMode);
            }
        } catch (Exception e) {
            logger.error("Exception while enumerating video modes!", e);
            videoModesList = List.of();
        }

        // Sort by resolution
        var sortedList =
                videoModesList.stream()
                        .distinct() // remove redundant video mode entries
                        .sorted(((a, b) -> (b.width + b.height) - (a.width + a.height)))
                        .collect(Collectors.toList());
        // The ordering is usually more logical when done like this. It typically puts higher FPSes
        // closer to the bottom.
        Collections.reverse(sortedList);
        videoModes = sortedList;

        // If after all that we still have no video modes, not much we can do besides
        // throw up our hands
        if (videoModes.isEmpty()) {
            logger.info(
                    "Camera " + camera.getPath() + " has no video modes supported by PhotonVision");
        }
    }

    @Override
    public List<VideoMode> getAllVideoModes() {
        if (!cameraPropertiesCached) {
            // Device hasn't connected at least once, best I can do is given up
            logger.warn("Device hasn't connected, cannot enumerate video modes");
            return new ArrayList<>();
        }

        return videoModes;
    }

    /**
     * Forgiving "set this property" action. Produces a debug message but skips properties if they
     * aren't supported Errors if the property exists but the set fails.
     *
     * @param property
     * @param value
     */
    protected void softSet(String property, int value) {
        VideoProperty prop = camera.getProperty(property);
        if (prop.getKind() == VideoProperty.Kind.NONE) {
            logger.debug("No property " + property + " for " + camera.getName() + " , skipping.");
        } else {
            try {
                prop.set(value);
            } catch (VideoException e) {
                logger.error("Failed to set " + property + " for " + camera.getName() + " !", e);
            }
        }
    }

    /**
     * Returns the first property with a name in the list. Useful to find gandolf property that goes
     * by many names in different os/releases/whatever
     *
     * @param options
     * @return
     */
    protected Optional<VideoProperty> findProperty(String... options) {
        VideoProperty retProp = null;
        boolean found = false;
        for (var option : options) {
            retProp = camera.getProperty(option);
            if (retProp.getKind() != VideoProperty.Kind.NONE) {
                // got em
                found = true;
                break;
            }
        }

        if (!found) {
            logger.warn(
                    "Expected at least one of the following properties to be available: "
                            + Arrays.toString(options));
            retProp = null;
        }

        return Optional.ofNullable(retProp);
    }

    @Override
    public double getMaxWhiteBalanceTemp() {
        return maxWhiteBalanceTemp;
    }

    @Override
    public double getMinWhiteBalanceTemp() {
        return minWhiteBalanceTemp;
    }

    @Override
    public void onCameraConnected() {
        super.onCameraConnected();

        logger.info("Caching cscore properties");

        // Now that our device is actually connected, we can enumerate properties/video modes
        setUpExposureProperties();
        setUpWhiteBalanceProperties();
        cacheVideoModes();

        setAllCamDefaults();

        calculateFrameStaticProps();
    }
}
