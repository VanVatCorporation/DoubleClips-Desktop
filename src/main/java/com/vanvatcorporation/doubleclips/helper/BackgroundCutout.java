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
 *   <li><b>The model</b> (slow, once): the model is downloaded on first use, then finds the subject. What it found is kept as the
 *       RAW mask: a grey picture for a still ({@code <name>_cutout_raw.png}), a folder of grey frames for a video
 *       ({@code <name>_cutout_raw/}).</li>
 *   <li><b>The finish</b> (quick, as often as needed): the raw mask goes through {@link MaskEdge} (the clip's Feather / Edge /
 *       Sharpness and the brush strokes of {@link #strokesFile}) and becomes the cut-out itself:
 *       <ul>
 *         <li>a picture becomes a PNG with its background transparent ({@link Clip#getCutoutPath});</li>
 *         <li>a video becomes a black-and-white MASK video (white = keep) next to it, {@code <cutout path>.mp4}, which the FFmpeg
 *             export joins to the picture with {@code alphamerge}, plus a ProRes 4444 copy WITH transparency at the cut-out path
 *             itself, which the preview and the OpenGL export decode.</li>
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

    private static String stem(File cutout) {
        String name = cutout.getName();
        return name.contains(".") ? name.substring(0, name.lastIndexOf('.')) : name;
    }

    private static File cutoutOf(Clip clip, ProjectData project) {
        return new File(clip.getCutoutPath(project.getProjectPath()));
    }

    /** The raw mask: a file for a still, a folder for a video. */
    public static File rawOf(Clip clip, ProjectData project) {
        File out = cutoutOf(clip, project);
        return new File(out.getParentFile(), stem(out) + (clip.type == ClipType.VIDEO ? "_raw" : "_raw.png"));
    }

    /** The brush strokes of the clip: a PNG, red = erase, green = keep, the alpha is the strength; drawn on the clip's own picture. */
    public static File strokesFile(Clip clip, ProjectData project) {
        File out = cutoutOf(clip, project);
        return new File(out.getParentFile(), stem(out) + "_strokes.png");
    }

    public static boolean rawExists(Clip clip, ProjectData project) {
        File raw = rawOf(clip, project);
        return clip.type == ClipType.VIDEO ? new File(raw, "info.txt").isFile() : raw.isFile();
    }

    /** True when this clip's cut-out is already made. */
    public static boolean exists(Clip clip, ProjectData project) {
        File out = cutoutOf(clip, project);
        if (clip.type == ClipType.VIDEO) return out.isFile() && new File(out.getPath() + ".mp4").isFile();
        return out.isFile();
    }

    /**
     * Makes (or, when only the Edge settings or the strokes changed, just re-finishes) the cut-out; blocks, so call it off the UI
     * thread. {@code progress} gets 0 ... 1 for the whole job (the model download counts for the first part when it has to happen).
     */
    public static void run(Clip clip, ProjectData project, DoubleConsumer progress) throws Exception {
        if (clip.type != ClipType.IMAGE && clip.type != ClipType.VIDEO) throw new IOException("Only pictures and videos can be cut out");
        File folder = cutoutOf(clip, project).getParentFile();
        if (folder != null) folder.mkdirs();
        if (rawExists(clip, project)) {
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
                rawVideo(clip.getAbsolutePath(project), rawOf(clip, project), segmenter, scaled);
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

    private static void rawVideo(String source, File rawDir, BackgroundSegmenter segmenter, DoubleConsumer progress) throws Exception {
        File work = new File(rawDir.getParentFile(), rawDir.getName() + "_work");
        deleteFolder(work);
        deleteFolder(rawDir);
        if (!work.mkdirs()) throw new IOException("Could not create " + work);
        try {
            // The size the finished mask must have: what ffmpeg decodes the video to (turned upright, like the editor sees it)
            BufferedImage firstFrame = decodeStill(source);
            int width = firstFrame.getWidth(), height = firstFrame.getHeight();
            double sourceFps = readFps(source);
            double maskFps = Math.min(sourceFps, MASK_FPS);

            // The frames the model looks at
            double scale = Math.min(1.0, WORK_EDGE / (double) Math.max(width, height));
            int workW = Math.max(2, (int) Math.round(width * scale) / 2 * 2);
            int workH = Math.max(2, (int) Math.round(height * scale) / 2 * 2);
            ffmpeg(List.of("-y", "-i", source, "-vf", "fps=" + maskFps + ",scale=" + workW + ":" + workH + ":flags=area",
                    new File(work, "frame_%05d.png").getPath()));
            File[] files = work.listFiles((d, name) -> name.endsWith(".png"));
            if (files == null || files.length == 0) throw new IOException("No frames could be read from the video");
            Arrays.sort(files);

            File out = new File(rawDir.getPath() + "_tmp");
            deleteFolder(out);
            out.mkdirs();
            for (int i = 0; i < files.length; i++) {
                BufferedImage frame = ImageIO.read(files[i]);
                if (frame == null) throw new IOException("Could not read " + files[i].getName());
                int w = frame.getWidth(), h = frame.getHeight();
                writeGray(segmenter.mask(frame.getRGB(0, 0, w, h, null, 0, w), w, h), w, h, new File(out, files[i].getName()));
                progress.accept((i + 1) / (double) files.length);
            }
            Files.writeString(new File(out, "info.txt").toPath(), width + " " + height + " " + sourceFps + " " + maskFps + " " + workW + " " + workH + "\n");
            if (!out.renameTo(rawDir)) throw new IOException("Could not save the raw mask");
        } finally {
            deleteFolder(work);
        }
    }

    // ───────────────────────────── step 2: the finish ─────────────────────────────

    /** The raw mask, with the clip's Edge settings and brush strokes, made into the cut-out files. */
    public static void finish(Clip clip, ProjectData project, DoubleConsumer progress) throws Exception {
        File out = cutoutOf(clip, project);
        File strokesPng = strokesFile(clip, project);
        BufferedImage strokesImage = strokesPng.isFile() ? ImageIO.read(strokesPng) : null;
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
        BufferedImage raw = ImageIO.read(rawOf(clip, project));
        if (raw == null) throw new IOException("The raw mask is unreadable");
        int rw = raw.getWidth(), rh = raw.getHeight();
        float[] mask = readGray(raw);
        int[] fitted = strokes == null ? null : MaskEdge.fitStrokes(strokes, sw, sh, rw, rh);
        mask = MaskEdge.apply(mask, rw, rh, clip.removeBackgroundFeather, clip.removeBackgroundShift, clip.removeBackgroundSharpness, fitted);
        float[] alpha = MaskEdge.resize(mask, rw, rh, w, h);
        int[] argb = picture.getRGB(0, 0, w, h, null, 0, w);
        for (int i = 0; i < argb.length; i++) {
            int a = Math.round(Math.max(0f, Math.min(1f, alpha[i])) * 255f);
            argb[i] = (a << 24) | (argb[i] & 0xFFFFFF);
        }
        BufferedImage cut = new BufferedImage(w, h, BufferedImage.TYPE_INT_ARGB);
        cut.setRGB(0, 0, w, h, argb, 0, w);
        if (!ImageIO.write(cut, "png", out)) throw new IOException("Could not write the cut-out");
    }

    private static void finishVideo(Clip clip, ProjectData project, File out, int[] strokes, int sw, int sh, DoubleConsumer progress) throws Exception {
        File rawDir = rawOf(clip, project);
        String[] info = Files.readString(new File(rawDir, "info.txt").toPath()).trim().split("\\s+");
        int width = Integer.parseInt(info[0]), height = Integer.parseInt(info[1]);
        double sourceFps = Double.parseDouble(info[2]), maskFps = Double.parseDouble(info[3]);
        File[] files = rawDir.listFiles((d, name) -> name.startsWith("frame_") && name.endsWith(".png"));
        if (files == null || files.length == 0) throw new IOException("The raw mask has no frames");
        Arrays.sort(files);
        File work = new File(rawDir.getParentFile(), rawDir.getName() + "_finish");
        deleteFolder(work);
        if (!work.mkdirs()) throw new IOException("Could not create " + work);
        try {
            int[] fitted = null;
            for (int i = 0; i < files.length; i++) {
                BufferedImage raw = ImageIO.read(files[i]);
                if (raw == null) throw new IOException("Could not read " + files[i].getName());
                int w = raw.getWidth(), h = raw.getHeight();
                if (strokes != null && fitted == null) fitted = MaskEdge.fitStrokes(strokes, sw, sh, w, h);
                float[] mask = MaskEdge.apply(readGray(raw), w, h, clip.removeBackgroundFeather, clip.removeBackgroundShift,
                        clip.removeBackgroundSharpness, fitted);
                writeGray(mask, w, h, new File(work, files[i].getName()));
                progress.accept(0.7 * (i + 1) / files.length);
            }
            // The mask video: the video's own size and frame rate; the mask's grey is stored as it is (full range, no squeeze to 16...235)
            File mask = new File(out.getPath() + ".mp4");
            ffmpeg(List.of("-y", "-framerate", String.valueOf(maskFps), "-i", new File(work, "frame_%05d.png").getPath(),
                    "-vf", "format=gray,scale=" + width + ":" + height + ":flags=bicubic:in_range=full:out_range=full,format=yuv420p,fps=" + sourceFps,
                    "-c:v", "libx264", "-preset", "veryfast", "-crf", "10", "-color_range", "pc", mask.getPath()));
            progress.accept(0.8);
            // The picture with its transparency, for the preview and the OpenGL export
            ffmpeg(List.of("-y", "-i", clip.getAbsolutePath(project), "-i", mask.getPath(),
                    "-filter_complex", "[0:v][1:v]alphamerge,format=yuva444p10le",
                    "-c:v", "prores_ks", "-profile:v", "4444", "-qscale:v", "9", "-an", out.getPath()));
            progress.accept(1.0);
        } finally {
            deleteFolder(work);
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

    private static void writeGray(float[] mask, int w, int h, File to) throws IOException {
        BufferedImage gray = new BufferedImage(w, h, BufferedImage.TYPE_BYTE_GRAY);
        byte[] pixels = ((DataBufferByte) gray.getRaster().getDataBuffer()).getData();
        for (int p = 0; p < pixels.length; p++) pixels[p] = (byte) Math.round(Math.max(0f, Math.min(1f, mask[p])) * 255f);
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
