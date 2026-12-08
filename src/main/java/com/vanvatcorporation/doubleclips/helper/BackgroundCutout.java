package com.vanvatcorporation.doubleclips.helper;

import com.vanvatcorporation.doubleclips.FFmpegEditNative;
import com.vanvatcorporation.doubleclips.data.ProjectData;
import com.vanvatcorporation.doubleclips.data.editing.Clip;
import com.vanvatcorporation.doubleclips.data.editing.ClipType;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.BufferedReader;
import java.io.File;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.function.DoubleConsumer;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Makes the cut-out of a clip (Remove Background): the model is downloaded on first use, then
 * <ul>
 *   <li>a picture becomes a PNG with its background transparent ({@link Clip#getCutoutPath});</li>
 *   <li>a video becomes a black-and-white MASK video (white = keep) next to it, {@code <cutout path>.mp4}, which the FFmpeg export
 *       joins to the picture with {@code alphamerge}, plus a ProRes 4444 copy WITH transparency at the cut-out path itself, which
 *       the preview and the OpenGL export decode.</li>
 * </ul>
 * A video is cut out at {@link #MASK_FPS} frames a second at most and at a reduced size (the model sees 320x320 anyway); the
 * mask is enlarged and held to the video's own size and frame rate when it is encoded, so the two always line up.
 * Same idea as Android's VideoMaskGenerator.
 */
public final class BackgroundCutout {
    private BackgroundCutout() {}

    /** Frames a second the mask is worked out at. The model needs about a second a frame, so a full 30 would take half a minute per second of video. */
    static final int MASK_FPS = 12;
    /** The longest side of the frames given to the model; the mask is enlarged to the video's size afterwards. */
    static final int WORK_EDGE = 512;

    /** True when this clip's cut-out is already made. */
    public static boolean exists(Clip clip, ProjectData project) {
        File out = new File(clip.getCutoutPath(project.getProjectPath()));
        if (clip.type == ClipType.VIDEO) return out.isFile() && new File(out.getPath() + ".mp4").isFile();
        return out.isFile();
    }

    /**
     * Makes the cut-out; blocks, so call it off the UI thread. {@code progress} gets 0 ... 1 for the whole job (the model download
     * counts for the first part when it has to happen).
     */
    public static void make(Clip clip, ProjectData project, DoubleConsumer progress) throws Exception {
        if (clip.type != ClipType.IMAGE && clip.type != ClipType.VIDEO) throw new IOException("Only pictures and videos can be cut out");
        boolean needsModel = !BackgroundModel.isReady();
        double modelShare = needsModel ? 0.15 : 0.0;
        File model = BackgroundModel.ensure(fraction -> progress.accept(fraction * modelShare));
        File out = new File(clip.getCutoutPath(project.getProjectPath()));
        File folder = out.getParentFile();
        if (folder != null) folder.mkdirs();
        try (BackgroundSegmenter segmenter = new BackgroundSegmenter(model)) {
            if (clip.type == ClipType.IMAGE) {
                image(clip.getAbsolutePath(project), out, segmenter, fraction -> progress.accept(modelShare + fraction * (1 - modelShare)));
            } else {
                video(clip.getAbsolutePath(project), out, new File(project.getProjectPath(), "temp_masks" + File.separator
                        + clip.getClipName().replace('.', '_')), segmenter, fraction -> progress.accept(modelShare + fraction * (1 - modelShare)));
            }
        }
        progress.accept(1.0);
    }

    private static void image(String source, File out, BackgroundSegmenter segmenter, DoubleConsumer progress) throws Exception {
        File decoded = File.createTempFile("cutout_src", ".png");
        try {
            // ffmpeg reads whatever the picture is (webp, heic, rotated jpeg...) and hands over a plain PNG
            ffmpeg(List.of("-y", "-i", source, "-frames:v", "1", decoded.getPath()));
            BufferedImage picture = ImageIO.read(decoded);
            if (picture == null) throw new IOException("Could not read the picture");
            progress.accept(0.2);
            int w = picture.getWidth(), h = picture.getHeight();
            int[] argb = picture.getRGB(0, 0, w, h, null, 0, w);
            float[] alpha = segmenter.mask(argb, w, h);
            progress.accept(0.9);
            for (int i = 0; i < argb.length; i++) {
                int a = Math.round(Math.max(0f, Math.min(1f, alpha[i])) * 255f);
                argb[i] = (a << 24) | (argb[i] & 0xFFFFFF);
            }
            BufferedImage cut = new BufferedImage(w, h, BufferedImage.TYPE_INT_ARGB);
            cut.setRGB(0, 0, w, h, argb, 0, w);
            if (!ImageIO.write(cut, "png", out)) throw new IOException("Could not write the cut-out");
        } finally {
            decoded.delete();
        }
    }

    private static void video(String source, File out, File work, BackgroundSegmenter segmenter, DoubleConsumer progress) throws Exception {
        deleteFolder(work);
        if (!work.mkdirs()) throw new IOException("Could not create " + work);
        try {
            // The size the finished mask must have: what ffmpeg decodes the video to (turned upright, like the editor sees it)
            File first = new File(work, "first.png");
            ffmpeg(List.of("-y", "-i", source, "-frames:v", "1", first.getPath()));
            BufferedImage firstFrame = ImageIO.read(first);
            if (firstFrame == null) throw new IOException("Could not read the video");
            int width = firstFrame.getWidth(), height = firstFrame.getHeight();
            first.delete();
            double sourceFps = readFps(source);
            double maskFps = Math.min(sourceFps, MASK_FPS);

            // The frames the model looks at
            double scale = Math.min(1.0, WORK_EDGE / (double) Math.max(width, height));
            int workW = Math.max(2, (int) Math.round(width * scale) / 2 * 2);
            int workH = Math.max(2, (int) Math.round(height * scale) / 2 * 2);
            File frames = new File(work, "frames");
            frames.mkdirs();
            ffmpeg(List.of("-y", "-i", source, "-vf", "fps=" + maskFps + ",scale=" + workW + ":" + workH + ":flags=area",
                    new File(frames, "frame_%05d.png").getPath()));
            File[] files = frames.listFiles((d, name) -> name.endsWith(".png"));
            if (files == null || files.length == 0) throw new IOException("No frames could be read from the video");
            Arrays.sort(files);

            for (int i = 0; i < files.length; i++) {
                BufferedImage frame = ImageIO.read(files[i]);
                if (frame == null) throw new IOException("Could not read " + files[i].getName());
                int w = frame.getWidth(), h = frame.getHeight();
                float[] alpha = segmenter.mask(frame.getRGB(0, 0, w, h, null, 0, w), w, h);
                BufferedImage gray = new BufferedImage(w, h, BufferedImage.TYPE_BYTE_GRAY);
                byte[] pixels = ((java.awt.image.DataBufferByte) gray.getRaster().getDataBuffer()).getData();
                for (int p = 0; p < pixels.length; p++) pixels[p] = (byte) Math.round(Math.max(0f, Math.min(1f, alpha[p])) * 255f);
                ImageIO.write(gray, "png", files[i]);
                progress.accept(0.9 * (i + 1) / files.length);
            }

            // The mask video: the video's own size and frame rate; the mask's grey is stored as it is (full range, no squeeze to 16...235)
            File mask = new File(out.getPath() + ".mp4");
            ffmpeg(List.of("-y", "-framerate", String.valueOf(maskFps), "-i", new File(frames, "frame_%05d.png").getPath(),
                    "-vf", "format=gray,scale=" + width + ":" + height + ":flags=bicubic:in_range=full:out_range=full,format=yuv420p,fps=" + sourceFps,
                    "-c:v", "libx264", "-preset", "veryfast", "-crf", "10", "-color_range", "pc", mask.getPath()));
            progress.accept(0.95);

            // The picture with its transparency, for the preview and the OpenGL export
            ffmpeg(List.of("-y", "-i", source, "-i", mask.getPath(),
                    "-filter_complex", "[0:v][1:v]alphamerge,format=yuva444p10le",
                    "-c:v", "prores_ks", "-profile:v", "4444", "-qscale:v", "9", "-an", out.getPath()));
        } finally {
            deleteFolder(work);
        }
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
