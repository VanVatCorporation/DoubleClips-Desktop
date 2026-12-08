package com.vanvatcorporation.doubleclips.helper;

import com.vanvatcorporation.doubleclips.FFmpegEditNative;
import com.vanvatcorporation.doubleclips.data.ProjectData;
import com.vanvatcorporation.doubleclips.data.editing.Clip;
import com.vanvatcorporation.doubleclips.data.editing.ClipType;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.awt.image.DataBufferByte;
import java.io.BufferedReader;
import java.io.File;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.function.DoubleConsumer;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Makes the cut-out of a clip (Remove Background) in two steps, so the Edge sliders and the brush are quick to change:
 * <ol>
 *   <li><b>The model</b> (slow, kept): the model is downloaded on first use, then finds the subject. What it found is kept as the
 *       RAW mask of the MEDIA FILE (shared by every clip of it): a grey picture for a still ({@code <name>_cutout_raw.png}), a
 *       folder of grey frames for a video ({@code <name>_cutout_raw/}, frame {@code frame_<n>.png} is the picture at
 *       {@code (n - 1) / maskFps} seconds). A video is only worked out where a clip needs it: the part of the file the clip shows
 *       (or the whole file, {@link Clip#removeBackgroundWhole}); frames that exist are never worked out again, so a second clip of the
 *       same media, or the same clip made longer, only pays for what is new.</li>
 *   <li><b>The finish</b> (quick, as often as needed): the raw mask goes through {@link MaskEdge} (the clip's Feather / Edge /
 *       Sharpness and its brush strokes) and becomes the cut-out itself, named after what it was made from
 *       ({@link Clip#getCutoutKey}):
 *       <ul>
 *         <li>a picture becomes a PNG with its background transparent ({@link Clip#getCutoutPath});</li>
 *         <li>a video becomes a black-and-white MASK video (white = keep) next to it, {@code <cutout path>.mp4}, as long as the file
 *             is (black where nothing was cut out, which costs next to nothing) so it lines up with the file's own time. The
 *             FFmpeg export joins it to the picture with {@code alphamerge}, the preview and the OpenGL export do the same while
 *             decoding (see {@code OpenGLFrameIO.ClipFrameSource}).</li>
 *       </ul></li>
 * </ol>
 * A video is cut out at {@link #MASK_FPS} frames a second at most and at a reduced size (the model sees 320x320 anyway); the mask
 * is enlarged and held to the video's own size and frame rate when it is encoded, so the two always line up.
 * Same idea as Android's VideoMaskGenerator.
 */
public final class BackgroundCutout {
    private BackgroundCutout() {}

    /** Frames a second the mask is worked out at. The model needs about a second a frame, so a full 30 would take half a minute per second of video. */
    static final int MASK_FPS = 12;
    /** The longest side of the frames given to the model; the mask is enlarged to the video's size afterwards. */
    static final int WORK_EDGE = 512;
    /** The longest side of the picture the model looks at, for a still. */
    static final int STILL_EDGE = 1024;

    private static String baseOf(Clip clip) {
        return clip.getCutoutBase();
    }

    private static File folderOf(Clip clip, ProjectData project) {
        return new File(project.getProjectPath(), "Cutouts");
    }

    /** The finished cut-out (a picture's PNG; for a video the mask video is this path + ".mp4"). */
    private static File cutoutOf(Clip clip, ProjectData project) {
        return new File(clip.getCutoutPath(project.getProjectPath()));
    }

    /** The raw mask of the media file: a file for a still, a folder for a video. Shared by every clip of the media. */
    public static File rawOf(Clip clip, ProjectData project) {
        return new File(folderOf(clip, project), baseOf(clip) + (clip.type == ClipType.VIDEO ? "_cutout_raw" : "_cutout_raw.png"));
    }

    /** The clip's brush strokes: a PNG, red = erase, green = keep, the alpha is the strength; drawn on the clip's own picture. null = none. */
    public static File strokesFile(Clip clip, ProjectData project) {
        if (clip.removeBackgroundStrokes == null || clip.removeBackgroundStrokes.isEmpty()) return null;
        return new File(folderOf(clip, project), baseOf(clip) + "_strokes_" + clip.removeBackgroundStrokes + ".png");
    }

    /**
     * Saves brush strokes (PNG bytes) under a name made from their content, so they are never overwritten (an undo just points the
     * clip at the old key again). Returns the key to put in {@link Clip#removeBackgroundStrokes}.
     */
    public static String saveStrokes(Clip clip, ProjectData project, byte[] png) throws IOException {
        java.util.zip.CRC32 crc = new java.util.zip.CRC32();
        crc.update(png);
        String key = String.format(java.util.Locale.US, "%08x%x", crc.getValue(), png.length);
        File folder = folderOf(clip, project);
        folder.mkdirs();
        File file = new File(folder, baseOf(clip) + "_strokes_" + key + ".png");
        if (!file.isFile()) Files.write(file.toPath(), png);
        return key;
    }

    /**
     * True when the cut-out is the clip's own brush work (Manual Remove Background): no model is involved, everything is kept except
     * where the strokes erase. A clip with brush strokes is manual; one without, with the cut-out on, is automatic.
     */
    public static boolean isManual(Clip clip) {
        return clip.removeBackgroundStrokes != null && !clip.removeBackgroundStrokes.isEmpty();
    }

    public static boolean rawExists(Clip clip, ProjectData project) {
        File raw = rawOf(clip, project);
        return clip.type == ClipType.VIDEO ? new File(raw, "info.txt").isFile() : raw.isFile();
    }

    /** True when this clip's cut-out is already made (for what it is now: its settings, strokes and, for a video, its part of the file). */
    public static boolean exists(Clip clip, ProjectData project) {
        File out = cutoutOf(clip, project);
        if (clip.type == ClipType.VIDEO) return new File(out.getPath() + ".mp4").isFile();
        return out.isFile();
    }

    /**
     * Makes (or, when only the Edge settings or the strokes changed, just re-finishes) the cut-out; blocks, so call it off the UI
     * thread. {@code progress} gets 0 ... 1 for the whole job (the model download counts for the first part when it has to happen).
     */
    public static void run(Clip clip, ProjectData project, DoubleConsumer progress) throws Exception {
        if (clip.type != ClipType.IMAGE && clip.type != ClipType.VIDEO) throw new IOException("Only pictures and videos can be cut out");
        File folder = folderOf(clip, project);
        folder.mkdirs();
        if (isManual(clip)) {
            finish(clip, project, progress); // the brush alone: no model, nothing to download
            return;
        }
        boolean needsRaw = clip.type == ClipType.IMAGE ? !rawExists(clip, project) : !rawComplete(clip, project);
        if (!needsRaw) {
            finish(clip, project, progress);
            return;
        }
        boolean needsModel = !BackgroundModel.isReady();
        double modelShare = needsModel ? 0.12 : 0.0;
        double finishShare = 0.15;
        File model = BackgroundModel.ensure(fraction -> progress.accept(fraction * modelShare));
        double span = 1.0 - modelShare - finishShare;
        try (BackgroundSegmenter segmenter = new BackgroundSegmenter(model)) {
            DoubleConsumer scaled = f -> progress.accept(modelShare + f * span);
            if (clip.type == ClipType.IMAGE) {
                rawImage(clip.getAbsolutePath(project), rawOf(clip, project), segmenter, scaled);
            } else {
                rawVideo(clip, project, segmenter, scaled);
            }
        }
        finish(clip, project, f -> progress.accept(1.0 - finishShare + f * finishShare));
    }

    // ───────────────────────────── step 1: the model ─────────────────────────────

    private static void rawImage(String source, File raw, BackgroundSegmenter segmenter, DoubleConsumer progress) throws Exception {
        BufferedImage picture = decodeStill(source);
        progress.accept(0.2);
        int w = picture.getWidth(), h = picture.getHeight();
        double scale = Math.min(1.0, STILL_EDGE / (double) Math.max(w, h));
        int rw = Math.max(1, (int) Math.round(w * scale)), rh = Math.max(1, (int) Math.round(h * scale));
        BufferedImage work = new BufferedImage(rw, rh, BufferedImage.TYPE_INT_ARGB);
        java.awt.Graphics2D g = work.createGraphics();
        g.setRenderingHint(java.awt.RenderingHints.KEY_INTERPOLATION, java.awt.RenderingHints.VALUE_INTERPOLATION_BILINEAR);
        g.drawImage(picture, 0, 0, rw, rh, null);
        g.dispose();
        float[] mask = segmenter.mask(work.getRGB(0, 0, rw, rh, null, 0, rw), rw, rh);
        writeGray(mask, rw, rh, raw);
        progress.accept(1.0);
    }

    /** What a video's raw mask folder says about itself ({@code info.txt}). */
    private static final class RawInfo {
        int width, height;            // the video's own size, upright
        double sourceFps, maskFps;
        int workW, workH;             // the size of the frames the model saw
    }

    private static RawInfo readInfo(File rawDir) {
        try {
            String[] t = Files.readString(new File(rawDir, "info.txt").toPath()).trim().split("\\s+");
            RawInfo info = new RawInfo();
            info.width = Integer.parseInt(t[0]);
            info.height = Integer.parseInt(t[1]);
            info.sourceFps = Double.parseDouble(t[2]);
            info.maskFps = Double.parseDouble(t[3]);
            info.workW = Integer.parseInt(t[4]);
            info.workH = Integer.parseInt(t[5]);
            return info;
        } catch (IOException | RuntimeException e) {
            return null;
        }
    }

    private static File rawFrame(File rawDir, long index) {
        return new File(rawDir, String.format(java.util.Locale.US, "frame_%05d.png", index));
    }

    /**
     * The numbers of the raw frames the clip's cut-out needs: {@code [first, last]}; frame n is the picture at (n - 1) / maskFps. last is
     * Long.MAX_VALUE when the clip needs the file to its end and its length isn't known.
     */
    private static long[] neededFrames(Clip clip, double maskFps) {
        double[] range = clip.getCutoutRange();
        if (range == null) {
            long last = clip.originalDuration > 0 ? (long) Math.ceil(clip.originalDuration * maskFps) : Long.MAX_VALUE;
            return new long[]{1, last};
        }
        return new long[]{(long) Math.floor(range[0] * maskFps) + 1, (long) Math.ceil(range[1] * maskFps)};
    }

    /** True when every raw frame the clip's cut-out needs exists (so only the finish step has to run). */
    private static boolean rawComplete(Clip clip, ProjectData project) {
        File rawDir = rawOf(clip, project);
        RawInfo info = readInfo(rawDir);
        if (info == null) return false;
        long[] need = neededFrames(clip, info.maskFps);
        if (need[1] == Long.MAX_VALUE) return false; // the end isn't known: ask the extraction, it stops where the file stops
        for (long n = need[0]; n <= need[1]; n++) {
            if (!rawFrame(rawDir, n).isFile()) {
                // a file that ends before the clip's wanted last frame (the range is rounded up) is complete up to its end
                return n > need[0] && clip.originalDuration > 0 && (n - 1) / info.maskFps >= clip.originalDuration - 1.5 / info.maskFps;
            }
        }
        return true;
    }

    /**
     * Works the model over the raw frames the clip needs and that don't exist yet; the others are left as they are. The extraction runs
     * once over the stretch from the first missing frame to the last missing one.
     */
    private static void rawVideo(Clip clip, ProjectData project, BackgroundSegmenter segmenter, DoubleConsumer progress) throws Exception {
        String source = clip.getAbsolutePath(project);
        File rawDir = rawOf(clip, project);
        rawDir.mkdirs();
        RawInfo info = readInfo(rawDir);
        if (info == null) {
            // The size the finished mask must have: what ffmpeg decodes the video to (turned upright, like the editor sees it)
            BufferedImage firstFrame = decodeStill(source);
            info = new RawInfo();
            info.width = firstFrame.getWidth();
            info.height = firstFrame.getHeight();
            info.sourceFps = readFps(source);
            info.maskFps = Math.min(info.sourceFps, MASK_FPS);
            double scale = Math.min(1.0, WORK_EDGE / (double) Math.max(info.width, info.height));
            info.workW = Math.max(2, (int) Math.round(info.width * scale) / 2 * 2);
            info.workH = Math.max(2, (int) Math.round(info.height * scale) / 2 * 2);
            Files.writeString(new File(rawDir, "info.txt").toPath(), info.width + " " + info.height + " " + info.sourceFps + " "
                    + info.maskFps + " " + info.workW + " " + info.workH + "\n");
        }
        long[] need = neededFrames(clip, info.maskFps);
        long firstMissing = -1, lastMissing = -1;
        long count = 0;
        long scanLast = need[1] == Long.MAX_VALUE ? need[0] : need[1];
        for (long n = need[0]; n <= scanLast; n++) {
            if (rawFrame(rawDir, n).isFile()) continue;
            if (firstMissing < 0) firstMissing = n;
            lastMissing = n;
            count++;
        }
        if (need[1] == Long.MAX_VALUE) {
            // length unknown: from the first frame that doesn't exist to the end of the file
            while (rawFrame(rawDir, scanLast).isFile()) scanLast++;
            firstMissing = scanLast;
            lastMissing = Long.MAX_VALUE;
            count = 0;
        }
        if (firstMissing < 0) return; // everything is there

        File work = new File(rawDir.getParentFile(), rawDir.getName() + "_work");
        deleteFolder(work);
        if (!work.mkdirs()) throw new IOException("Could not create " + work);
        try {
            List<String> args = new ArrayList<>();
            args.add("-y");
            args.add("-ss");
            args.add(String.format(java.util.Locale.US, "%.6f", (firstMissing - 1) / info.maskFps));
            if (lastMissing != Long.MAX_VALUE) {
                args.add("-t");
                args.add(String.format(java.util.Locale.US, "%.6f", (lastMissing - firstMissing + 1) / info.maskFps));
            }
            args.add("-i");
            args.add(source);
            args.add("-vf");
            args.add("fps=" + info.maskFps + ",scale=" + info.workW + ":" + info.workH + ":flags=area");
            args.add("-start_number");
            args.add(String.valueOf(firstMissing));
            args.add(new File(work, "frame_%05d.png").getPath());
            ffmpeg(args);
            File[] files = work.listFiles((d, name) -> name.endsWith(".png"));
            if (files == null || files.length == 0) {
                if (rawFrame(rawDir, firstMissing - 1).isFile() || firstMissing > need[0]) return; // the file ended before this frame
                throw new IOException("No frames could be read from the video");
            }
            Arrays.sort(files);
            long total = count > 0 ? count : files.length;
            long done = 0;
            for (File file : files) {
                File target = new File(rawDir, file.getName());
                if (target.isFile()) continue;
                BufferedImage frame = ImageIO.read(file);
                if (frame == null) throw new IOException("Could not read " + file.getName());
                int w = frame.getWidth(), h = frame.getHeight();
                File temp = new File(rawDir, file.getName() + ".part");
                writeGray(segmenter.mask(frame.getRGB(0, 0, w, h, null, 0, w), w, h), w, h, temp);
                if (!temp.renameTo(target)) throw new IOException("Could not save the raw mask");
                progress.accept(Math.min(1.0, ++done / (double) total));
            }
        } finally {
            deleteFolder(work);
        }
    }

    // ───────────────────────────── step 2: the finish ─────────────────────────────

    /** The raw mask, with the clip's Edge settings and brush strokes, made into the cut-out files. */
    public static void finish(Clip clip, ProjectData project, DoubleConsumer progress) throws Exception {
        File out = cutoutOf(clip, project);
        File strokesPng = strokesFile(clip, project);
        BufferedImage strokesImage = strokesPng != null && strokesPng.isFile() ? ImageIO.read(strokesPng) : null;
        int[] strokes = strokesImage == null ? null : strokesImage.getRGB(0, 0, strokesImage.getWidth(), strokesImage.getHeight(), null, 0, strokesImage.getWidth());
        int sw = strokesImage == null ? 0 : strokesImage.getWidth(), sh = strokesImage == null ? 0 : strokesImage.getHeight();
        if (clip.type == ClipType.IMAGE) {
            finishImage(clip, project, out, strokes, sw, sh);
            progress.accept(1.0);
        } else {
            finishVideo(clip, project, out, strokes, sw, sh, progress);
        }
    }

    private static void finishImage(Clip clip, ProjectData project, File out, int[] strokes, int sw, int sh) throws Exception {
        BufferedImage picture = decodeStill(clip.getAbsolutePath(project));
        int w = picture.getWidth(), h = picture.getHeight();
        int rw, rh;
        float[] mask;
        int[] fitted;
        if (isManual(clip) && strokes != null) {
            // Manual: everything is kept (a white mask as large as the strokes' picture); the brush erases what it marked
            rw = sw;
            rh = sh;
            mask = new float[rw * rh];
            java.util.Arrays.fill(mask, 1f);
            fitted = strokes;
        } else {
            BufferedImage raw = ImageIO.read(rawOf(clip, project));
            if (raw == null) throw new IOException("The raw mask is unreadable");
            rw = raw.getWidth();
            rh = raw.getHeight();
            mask = readGray(raw);
            fitted = strokes == null ? null : MaskEdge.fitStrokes(strokes, sw, sh, rw, rh);
        }
        mask = MaskEdge.apply(mask, rw, rh, clip.removeBackgroundFeather, clip.removeBackgroundShift, clip.removeBackgroundSharpness, fitted);
        float[] alpha = MaskEdge.resize(mask, rw, rh, w, h);
        int[] argb = picture.getRGB(0, 0, w, h, null, 0, w);
        for (int i = 0; i < argb.length; i++) {
            int a = Math.round(Math.max(0f, Math.min(1f, alpha[i])) * 255f);
            argb[i] = (a << 24) | (argb[i] & 0xFFFFFF);
        }
        BufferedImage cut = new BufferedImage(w, h, BufferedImage.TYPE_INT_ARGB);
        cut.setRGB(0, 0, w, h, argb, 0, w);
        if (out.getParentFile() != null) out.getParentFile().mkdirs();
        if (!ImageIO.write(cut, "png", out)) throw new IOException("Could not write the cut-out");
    }

    /** Manual Remove Background of a video: one still mask (everything kept except the strokes), held for the whole length of the file. */
    private static void finishManualVideo(Clip clip, ProjectData project, File out, int[] strokes, int sw, int sh) throws Exception {
        String source = clip.getAbsolutePath(project);
        BufferedImage first = decodeStill(source);
        int width = first.getWidth(), height = first.getHeight();
        double fps = readFps(source);
        double duration = clip.originalDuration > 0 ? clip.originalDuration : readDuration(source);
        float[] mask = new float[sw * sh];
        java.util.Arrays.fill(mask, 1f);
        mask = MaskEdge.apply(mask, sw, sh, clip.removeBackgroundFeather, clip.removeBackgroundShift, clip.removeBackgroundSharpness, strokes);
        File work = new File(folderOf(clip, project), baseOf(clip) + "_cutout_manual_" + Long.toHexString(System.nanoTime()));
        if (!work.mkdirs()) throw new IOException("Could not create " + work);
        try {
            File still = new File(work, "mask.png");
            writeGray(mask, sw, sh, still);
            File mp4 = new File(out.getPath() + ".mp4");
            File part = new File(mp4.getPath() + ".part.mp4");
            List<String> args = new ArrayList<>(List.of("-y", "-loop", "1", "-framerate", String.valueOf(fps), "-t",
                    String.format(java.util.Locale.US, "%.3f", duration + 1.0), "-i", still.getPath(), "-vf",
                    "format=gray,scale=" + width + ":" + height + ":flags=bicubic:in_range=full:out_range=full,fps=" + fps + ",format=yuv420p",
                    "-c:v", "libx264", "-preset", "veryfast", "-crf", "10", "-color_range", "pc", part.getPath()));
            ffmpeg(args);
            Files.move(part.toPath(), mp4.toPath(), java.nio.file.StandardCopyOption.REPLACE_EXISTING);
        } finally {
            deleteFolder(work);
        }
    }

    /** The video's length in seconds (0 when unknown). */
    static double readDuration(String source) {
        try {
            List<String> command = new ArrayList<>(List.of(FFmpegEditNative.getFfmpegPath(), "-hide_banner", "-i", source));
            Process process = new ProcessBuilder(command).redirectErrorStream(true).start();
            StringBuilder text = new StringBuilder();
            try (BufferedReader reader = new BufferedReader(new InputStreamReader(process.getInputStream(), StandardCharsets.UTF_8))) {
                String line;
                while ((line = reader.readLine()) != null) text.append(line).append('\n');
            }
            process.waitFor();
            Matcher m = Pattern.compile("Duration: (\\d+):(\\d+):(\\d+(?:\\.\\d+)?)").matcher(text);
            if (m.find()) return Integer.parseInt(m.group(1)) * 3600.0 + Integer.parseInt(m.group(2)) * 60.0 + Double.parseDouble(m.group(3));
        } catch (IOException | InterruptedException | RuntimeException ignored) {
            // unknown
        }
        return 0.0;
    }

    private static void finishVideo(Clip clip, ProjectData project, File out, int[] strokes, int sw, int sh, DoubleConsumer progress) throws Exception {
        if (isManual(clip) && strokes != null) {
            finishManualVideo(clip, project, out, strokes, sw, sh);
            progress.accept(1.0);
            return;
        }
        File rawDir = rawOf(clip, project);
        RawInfo info = readInfo(rawDir);
        if (info == null) throw new IOException("The raw mask is missing");
        long[] need = neededFrames(clip, info.maskFps);
        // The frames that exist from the first needed one on, up to the last needed one (a file's end may come sooner)
        List<File> frames = new ArrayList<>();
        for (long n = need[0]; n <= need[1]; n++) {
            File f = rawFrame(rawDir, n);
            if (!f.isFile()) break;
            frames.add(f);
        }
        if (frames.isEmpty()) throw new IOException("The raw mask has no frames for this clip");
        File work = new File(rawDir.getParentFile(), rawDir.getName() + "_finish_" + Long.toHexString(System.nanoTime()));
        deleteFolder(work);
        if (!work.mkdirs()) throw new IOException("Could not create " + work);
        try {
            int[] fitted = null;
            int w = 0, h = 0;
            for (int i = 0; i < frames.size(); i++) {
                BufferedImage raw = ImageIO.read(frames.get(i));
                if (raw == null) throw new IOException("Could not read " + frames.get(i).getName());
                w = raw.getWidth();
                h = raw.getHeight();
                if (strokes != null && fitted == null) fitted = MaskEdge.fitStrokes(strokes, sw, sh, w, h);
                float[] mask = MaskEdge.apply(readGray(raw), w, h, clip.removeBackgroundFeather, clip.removeBackgroundShift,
                        clip.removeBackgroundSharpness, fitted);
                writeGray(mask, w, h, new File(work, String.format(java.util.Locale.US, "frame_%05d.png", i + 1)));
                progress.accept(0.7 * (i + 1) / frames.size());
            }
            // Before the first frame the mask is black (nothing kept): the video is as long as the file, so it lines up with the
            // file's own time. A black picture looped for that long costs next to nothing.
            double padSeconds = (need[0] - 1) / info.maskFps;
            List<String> args = new ArrayList<>();
            args.add("-y");
            String chain = "scale=" + info.width + ":" + info.height + ":flags=bicubic:in_range=full:out_range=full,fps=" + info.sourceFps + ",format=yuv420p";
            if (padSeconds > 0) {
                File black = new File(work, "black.png");
                writeGray(new float[w * h], w, h, black);
                args.addAll(List.of("-loop", "1", "-framerate", String.valueOf(info.maskFps), "-t", String.format(java.util.Locale.US, "%.6f", padSeconds),
                        "-i", black.getPath()));
            }
            args.addAll(List.of("-framerate", String.valueOf(info.maskFps), "-i", new File(work, "frame_%05d.png").getPath()));
            if (padSeconds > 0) {
                args.addAll(List.of("-filter_complex", "[0:v]format=gray[a];[1:v]format=gray[b];[a][b]concat=n=2:v=1:a=0," + chain));
            } else {
                args.addAll(List.of("-vf", "format=gray," + chain));
            }
            // The mask's grey is stored as it is (full range, no squeeze to 16...235)
            File mask = new File(out.getPath() + ".mp4");
            File part = new File(mask.getPath() + ".part.mp4");
            args.addAll(List.of("-c:v", "libx264", "-preset", "veryfast", "-crf", "10", "-color_range", "pc", part.getPath()));
            ffmpeg(args);
            Files.move(part.toPath(), mask.toPath(), java.nio.file.StandardCopyOption.REPLACE_EXISTING);
            progress.accept(1.0);
        } finally {
            deleteFolder(work);
        }
    }

    /**
     * Deletes the cut-outs of the clip's media that no clip of {@code all} uses any more (an Edge slider moved, strokes changed, the
     * clip was trimmed...). They can always be made again quickly from the raw mask, so nothing is lost; the raw mask and the strokes stay.
     */
    public static void pruneUnused(Clip clip, ProjectData project, Iterable<Clip> all) {
        File folder = folderOf(clip, project);
        File[] files = folder.listFiles();
        if (files == null) return;
        java.util.Set<String> keep = new java.util.HashSet<>();
        for (Clip other : all) {
            if (other == null || !other.removeBackground || !other.getClipName().equals(clip.getClipName())) continue;
            File made = cutoutOf(other, project);
            keep.add(made.getName());
            keep.add(made.getName() + ".mp4");
        }
        Pattern finished = Pattern.compile(Pattern.quote(baseOf(clip)) + "_cutout_[0-9a-f]{8}\\.(png|mov\\.mp4)");
        for (File f : files) {
            if (f.isFile() && finished.matcher(f.getName()).matches() && !keep.contains(f.getName())) f.delete();
        }
    }

    // ───────────────────────────── helpers ─────────────────────────────

    /** Whatever the file is (webp, heic, a rotated jpeg, a video's first frame...), as ffmpeg sees it upright. */
    public static BufferedImage decodeStill(String source) throws Exception {
        File decoded = File.createTempFile("cutout_src", ".png");
        try {
            ffmpeg(List.of("-y", "-i", source, "-frames:v", "1", decoded.getPath()));
            BufferedImage picture = ImageIO.read(decoded);
            if (picture == null) throw new IOException("Could not read " + source);
            return picture;
        } finally {
            decoded.delete();
        }
    }

    /** One frame of a video (or the picture itself, for a still) at {@code seconds}, upright; keeps transparency when the file has it. */
    public static BufferedImage frameAt(String source, double seconds) throws Exception {
        File decoded = File.createTempFile("cutout_frame", ".png");
        try {
            ffmpeg(List.of("-y", "-ss", String.valueOf(Math.max(0.0, seconds)), "-i", source, "-frames:v", "1", decoded.getPath()));
            BufferedImage picture = ImageIO.read(decoded);
            if (picture == null) throw new IOException("Could not read a frame of " + source);
            return picture;
        } finally {
            decoded.delete();
        }
    }

    /** One frame of the clip's finished cut-out (picture with transparency) at {@code seconds} of the file; null when it isn't made. */
    public static BufferedImage cutFrameAt(Clip clip, ProjectData project, double seconds) throws Exception {
        if (clip.type != ClipType.VIDEO) {
            File made = cutoutOf(clip, project);
            return made.isFile() ? frameAt(made.getPath(), 0) : null;
        }
        String mask = clip.getCutoutMaskPath(project);
        if (mask == null) return null;
        File decoded = File.createTempFile("cutout_cut", ".png");
        try {
            String t = String.format(java.util.Locale.US, "%.6f", Math.max(0.0, seconds));
            ffmpeg(List.of("-y", "-ss", t, "-i", clip.getAbsolutePath(project), "-ss", t, "-i", mask,
                    "-filter_complex", "[0:v][1:v]alphamerge", "-frames:v", "1", decoded.getPath()));
            return ImageIO.read(decoded);
        } finally {
            decoded.delete();
        }
    }

    private static void writeGray(float[] mask, int w, int h, File to) throws IOException {
        BufferedImage gray = new BufferedImage(w, h, BufferedImage.TYPE_BYTE_GRAY);
        byte[] pixels = ((DataBufferByte) gray.getRaster().getDataBuffer()).getData();
        for (int p = 0; p < pixels.length; p++) pixels[p] = (byte) Math.round(Math.max(0f, Math.min(1f, mask[p])) * 255f);
        if (to.getParentFile() != null) to.getParentFile().mkdirs();
        if (!ImageIO.write(gray, "png", to)) throw new IOException("Could not write " + to);
    }

    private static float[] readGray(BufferedImage image) {
        int w = image.getWidth(), h = image.getHeight();
        int[] argb = image.getRGB(0, 0, w, h, null, 0, w);
        float[] out = new float[w * h];
        for (int i = 0; i < out.length; i++) out[i] = (argb[i] & 0xFF) / 255f;
        return out;
    }

    /** The video's frame rate as ffmpeg prints it ("30 fps"); 30 when it can't be told. */
    static double readFps(String source) {
        try {
            List<String> command = new ArrayList<>();
            command.add(FFmpegEditNative.getFfmpegPath());
            command.add("-hide_banner");
            command.add("-i");
            command.add(source);
            Process process = new ProcessBuilder(command).redirectErrorStream(true).start();
            StringBuilder text = new StringBuilder();
            try (BufferedReader reader = new BufferedReader(new InputStreamReader(process.getInputStream(), StandardCharsets.UTF_8))) {
                String line;
                while ((line = reader.readLine()) != null) text.append(line).append('\n');
            }
            process.waitFor();
            Matcher m = Pattern.compile("(\\d+(?:\\.\\d+)?) fps").matcher(text);
            if (m.find()) {
                double fps = Double.parseDouble(m.group(1));
                if (fps >= 1 && fps <= 240) return fps;
            }
        } catch (IOException | InterruptedException | RuntimeException ignored) {
            // fall through to the default
        }
        return 30.0;
    }

    private static void ffmpeg(List<String> arguments) throws IOException, InterruptedException {
        List<String> command = new ArrayList<>();
        command.add(FFmpegEditNative.getFfmpegPath());
        command.add("-hide_banner");
        command.add("-loglevel");
        command.add("error");
        command.add("-nostdin");
        command.addAll(arguments);
        Process process = new ProcessBuilder(command).redirectErrorStream(true).start();
        StringBuilder text = new StringBuilder();
        try (BufferedReader reader = new BufferedReader(new InputStreamReader(process.getInputStream(), StandardCharsets.UTF_8))) {
            String line;
            while ((line = reader.readLine()) != null && text.length() < 4000) text.append(line).append('\n');
        }
        if (process.waitFor() != 0) throw new IOException("ffmpeg failed: " + text.toString().trim());
    }

    private static void deleteFolder(File folder) {
        File[] children = folder.listFiles();
        if (children != null) for (File child : children) {
            if (child.isDirectory()) deleteFolder(child); else child.delete();
        }
        folder.delete();
    }
}
