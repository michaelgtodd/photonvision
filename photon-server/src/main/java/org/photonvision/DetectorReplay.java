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

package org.photonvision;

import com.sun.management.OperatingSystemMXBean;
import java.io.IOException;
import java.io.PrintWriter;
import java.lang.management.ManagementFactory;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.function.Function;
import org.opencv.core.Mat;
import org.opencv.imgcodecs.Imgcodecs;
import org.photonvision.common.LoadJNI;
import org.photonvision.common.LoadJNI.JNITypes;
import org.photonvision.jni.GpuAprilTagJNI;
import org.photonvision.vision.apriltag.AprilTagFamily;
import org.photonvision.vision.frame.Frame;
import org.photonvision.vision.frame.FrameStaticProperties;
import org.photonvision.vision.frame.FrameThresholdType;
import org.photonvision.vision.opencv.CVMat;
import org.photonvision.vision.pipe.impl.AprilTagDetectionGpuPipe;
import org.photonvision.vision.pipe.impl.AprilTagDetectionGpuPipe.AprilTagDetectionGpuPipeParams;
import org.photonvision.vision.pipe.impl.NapaDetectionPipe;
import org.photonvision.vision.pipe.impl.UmichDetectionPipe;
import org.photonvision.vision.pipeline.AprilTagPipelineSettings;
import org.wpilib.vision.apriltag.AprilTagDetection;

/**
 * Runs AprilTag detectors over recorded images and compares their speed, processor time and tags.
 *
 * <pre>
 * java -cp photonvision.jar org.photonvision.DetectorReplay IMAGES [options]
 *   --detectors LIST  of umich1, umich2, gpu, gpu-full, napa&lt;px&gt;, napa&lt;px&gt;-fit
 *                     (default: gpu,gpu-full,napa22,napa16)
 *   --threads N       processor threads per detector (default 2)
 *   --every N         use every Nth image, in path order (default 1)
 *   --limit N         stop after N images (default 1000)
 *   --margin N        decision margin a tag needs to count in the summary (default 15)
 *   --hamming N       corrected bits a tag may have to count in the summary (default 1)
 *   --csv FILE        write every decoded tag, whatever its margin or corrected bits
 * </pre>
 *
 * <p>The first detector listed is the reference that the others' tags are compared with. It does
 * not open PhotonVision's settings, so it cannot migrate or change them; it only writes a log file
 * in photonvision_config/logs under the working directory. Stop the PhotonVision service first: the
 * two would compete for the processor and the GPU. The GPU detectors copy each image to the GPU
 * here, which live capture does not.
 */
public final class DetectorReplay {
    private static final int BATCH = 16;

    private record Image(Path path, Frame frame) {}

    private static final class Detector {
        final String name;
        final Function<Frame, List<AprilTagDetection>> detect;
        final Runnable release;
        final List<Double> wallMs = new ArrayList<>();
        long cpuNanos = 0;
        int tags = 0;
        int inReference = 0;
        int notInReference = 0;

        Detector(String name, Function<Frame, List<AprilTagDetection>> detect, Runnable release) {
            this.name = name;
            this.detect = detect;
            this.release = release;
        }
    }

    private DetectorReplay() {}

    private static Detector create(String name, int threads) throws IOException {
        var settings = new AprilTagPipelineSettings();
        settings.tagFamily = AprilTagFamily.kTag36h11;
        settings.threads = threads;
        settings.refineEdges = true;
        settings.blur = 0;

        if (name.equals("umich1") || name.equals("umich2")) {
            settings.decimate = name.equals("umich1") ? 1 : 2;
            var pipe = new UmichDetectionPipe();
            pipe.setParams(settings);
            return new Detector(name, f -> pipe.run(f).output, pipe::release);
        }
        if (name.equals("gpu") || name.equals("gpu-full")) {
            if (!GpuAprilTagJNI.isAvailable()) {
                throw new IllegalArgumentException(name + ": the GPU library is not installed");
            }
            boolean full = name.equals("gpu-full");
            var pipe = new AprilTagDetectionGpuPipe();
            // The settings the robot runs: the full-resolution feeds use a coarser blob filter.
            pipe.setParams(
                    new AprilTagDetectionGpuPipeParams(
                            settings.tagFamily,
                            1,
                            threads,
                            full ? 20 : 5,
                            full ? 100 : 25,
                            true,
                            0.25f,
                            full));
            return new Detector(name, f -> pipe.run(f.processedImage).output, pipe::release);
        }
        if (name.matches("napa\\d+(-fit)?")) {
            LoadJNI.forceLoad(JNITypes.NAPA);
            settings.napaFitTagEdges = name.endsWith("-fit");
            settings.napaMinTagPx = Integer.parseInt(name.replaceAll("\\D", ""));
            var pipe = new NapaDetectionPipe();
            pipe.setParams(settings);
            return new Detector(name, f -> pipe.run(f).output, pipe::release);
        }
        throw new IllegalArgumentException("unknown detector " + name);
    }

    private static List<Path> findImages(Path root, int every, int limit) throws IOException {
        try (var files = Files.walk(root)) {
            var all =
                    files.filter(
                                    p ->
                                            p.toString()
                                                    .toLowerCase(Locale.ROOT)
                                                    .matches(".*\\.(jpe?g|png)"))
                            .sorted()
                            .toList();
            var chosen = new ArrayList<Path>();
            for (int i = 0; i < all.size() && chosen.size() < limit; i += every) {
                chosen.add(all.get(i));
            }
            return chosen;
        }
    }

    private static Image load(Path path) {
        Mat grey = Imgcodecs.imread(path.toString(), Imgcodecs.IMREAD_GRAYSCALE);
        if (grey.empty()) {
            grey.release();
            return null;
        }
        var properties = new FrameStaticProperties(grey.cols(), grey.rows(), 70, null);
        return new Image(
                path,
                new Frame(
                        0,
                        new CVMat(),
                        new CVMat(grey),
                        FrameThresholdType.GREYSCALE,
                        0,
                        properties));
    }

    private static double percentile(List<Double> sorted, double q) {
        return sorted.get((int) Math.min(sorted.size() - 1, Math.floor(q * sorted.size())));
    }

    public static void main(String[] args) {
        int status = 0;
        try {
            run(args);
        } catch (Exception e) {
            System.err.println("DetectorReplay: " + e);
            status = 1;
        }
        // PhotonVision's logger and the JNI libraries leave non-daemon threads behind
        System.exit(status);
    }

    private static void run(String[] args) throws IOException {
        if (args.length == 0 || args[0].startsWith("--") || args.length % 2 == 0) {
            System.err.println(
                    "usage: DetectorReplay IMAGES [--detectors a,b] [--threads N] [--every N]"
                            + " [--limit N] [--margin N] [--hamming N] [--csv FILE]");
            System.exit(2);
        }
        String names = "gpu,gpu-full,napa22,napa16";
        int threads = 2, every = 1, limit = 1000, margin = 15, hamming = 1;
        Path csvPath = null;
        for (int i = 1; i < args.length; i += 2) {
            String value = args[i + 1];
            switch (args[i]) {
                case "--detectors" -> names = value;
                case "--threads" -> threads = Integer.parseInt(value);
                case "--every" -> every = Math.max(1, Integer.parseInt(value));
                case "--limit" -> limit = Integer.parseInt(value);
                case "--margin" -> margin = Integer.parseInt(value);
                case "--hamming" -> hamming = Integer.parseInt(value);
                case "--csv" -> csvPath = Path.of(value);
                default -> throw new IllegalArgumentException("unknown option " + args[i]);
            }
        }

        if (!LoadJNI.loadLibraries()) throw new IOException("could not load the native libraries");
        var images = findImages(Path.of(args[0]), every, limit);
        if (images.isEmpty()) throw new IOException("no images under " + args[0]);
        var detectors = new ArrayList<Detector>();
        for (var name : names.split(",")) detectors.add(create(name.trim(), threads));

        var os = (OperatingSystemMXBean) ManagementFactory.getOperatingSystemMXBean();
        int used = 0;
        boolean warm = false;
        try (var csv = csvPath == null ? null : new PrintWriter(Files.newBufferedWriter(csvPath))) {
            if (csv != null) {
                csv.println("image,detector,ms,id,hamming,margin,x0,y0,x1,y1,x2,y2,x3,y3");
            }
            for (int start = 0; start < images.size(); start += BATCH) {
                var batch = new ArrayList<Image>();
                for (var path : images.subList(start, Math.min(start + BATCH, images.size()))) {
                    var image = load(path);
                    if (image != null) batch.add(image);
                }
                if (batch.isEmpty()) continue;
                if (!warm) {
                    // Library start-up, JIT compilation and detector buffers, outside the timing
                    for (var d : detectors) {
                        for (int k = 0; k < 40; k++) {
                            d.detect.apply(batch.get(k % batch.size()).frame());
                        }
                    }
                    warm = true;
                }

                List<Set<Integer>> reference = null;
                for (var d : detectors) {
                    var found = new ArrayList<List<AprilTagDetection>>();
                    var times = new ArrayList<Double>();
                    long cpuStart = os.getProcessCpuTime();
                    for (var image : batch) {
                        long t = System.nanoTime();
                        found.add(d.detect.apply(image.frame()));
                        times.add((System.nanoTime() - t) / 1e6);
                    }
                    d.cpuNanos += os.getProcessCpuTime() - cpuStart;
                    d.wallMs.addAll(times);

                    var ids = new ArrayList<Set<Integer>>();
                    for (int i = 0; i < batch.size(); i++) {
                        var accepted = new HashSet<Integer>();
                        for (var tag : found.get(i)) {
                            if (tag.getHamming() <= hamming && tag.getDecisionMargin() >= margin) {
                                accepted.add(tag.getId());
                            }
                            if (csv != null) {
                                var row = new StringBuilder();
                                row.append('"').append(batch.get(i).path()).append("\",");
                                row.append(d.name).append(',');
                                row.append(String.format(Locale.ROOT, "%.3f,", times.get(i)));
                                row.append(tag.getId()).append(',').append(tag.getHamming());
                                row.append(',').append(tag.getDecisionMargin());
                                for (int c = 0; c < 4; c++) {
                                    row.append(
                                            String.format(
                                                    Locale.ROOT,
                                                    ",%.3f,%.3f",
                                                    tag.getCornerX(c),
                                                    tag.getCornerY(c)));
                                }
                                csv.println(row);
                            }
                        }
                        ids.add(accepted);
                    }
                    if (reference == null) reference = ids;
                    for (int i = 0; i < batch.size(); i++) {
                        d.tags += ids.get(i).size();
                        for (int id : ids.get(i)) {
                            if (reference.get(i).contains(id)) d.inReference++;
                            else d.notInReference++;
                        }
                    }
                }
                used += batch.size();
                for (var image : batch) image.frame().release();
            }
        }
        if (used == 0) throw new IOException("none of the images could be read");

        var first = detectors.get(0);
        System.out.printf(
                "%d images, %d threads per detector, reference %s, tags with margin >= %d and at most"
                        + " %d corrected bits%n",
                used, threads, first.name, margin, hamming);
        System.out.printf(
                "%-12s %9s %9s %9s %12s %7s %14s %10s%n",
                "detector",
                "median ms",
                "p95 ms",
                "max ms",
                "cpu ms/image",
                "tags",
                "ref tags kept",
                "extra tags");
        for (var d : detectors) {
            var sorted = d.wallMs.stream().sorted().toList();
            System.out.printf(
                    Locale.ROOT,
                    "%-12s %9.2f %9.2f %9.2f %12.2f %7d %14s %10d%n",
                    d.name,
                    percentile(sorted, 0.5),
                    percentile(sorted, 0.95),
                    sorted.get(sorted.size() - 1),
                    d.cpuNanos / 1e6 / used,
                    d.tags,
                    d.inReference + "/" + first.tags,
                    d.notInReference);
            d.release.run();
        }
    }
}
