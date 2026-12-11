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

package org.photonvision.vision.pipeline.result;

/**
 * How bright the AprilTags in one frame are, for the tag-aware auto exposure. Levels are 8-bit (0
 * to 255) grey values.
 *
 * @param tags tags measured (those big enough to sample)
 * @param tagWhite median, over the tags, of each tag's white border level; NaN with no tags
 * @param tagBlack median, over the tags, of each tag's black border level; NaN with no tags
 * @param maxTagWhite the brightest tag's white level; NaN with no tags
 * @param frameMean mean level of the whole frame
 * @param frameClipped fraction of the frame at 250 or above
 * @param nanos when it was taken (System.nanoTime)
 */
public record TagExposureSample(
        int tags,
        double tagWhite,
        double tagBlack,
        double maxTagWhite,
        double frameMean,
        double frameClipped,
        long nanos) {}
