package org.chuma.homecontroller.extensions.external.photoframe;

import java.nio.file.Path;
import java.time.LocalTime;

/**
 * Settings of the photo frame, set by the deployment configurator.
 *
 * @param script       photoFrame.py
 * @param folderConfig file with the included and excluded photo folders
 * @param dir          photo-frame directory on the flash drive (index, sets, cache, GeoNames)
 * @param nightlyRun   time of the nightly preparation of the daily set
 * @param setSize      photos in the daily set
 * @param maxPerDay    most photos of one day in the set
 * @param dayEnd       a photo taken before this time belongs to the previous day
 * @param width        photo width in pixels
 * @param height       photo height in pixels
 * @param cacheLimitMb size limit of the resized photos on the flash drive
 * @param batchSize    photos resized by one request of the day view, on each side of the photo
 */
public record PhotoFrameConfig(Path script, Path folderConfig, Path dir, LocalTime nightlyRun, int setSize,
                               int maxPerDay, LocalTime dayEnd, int width, int height, int cacheLimitMb,
                               int batchSize) {
}
