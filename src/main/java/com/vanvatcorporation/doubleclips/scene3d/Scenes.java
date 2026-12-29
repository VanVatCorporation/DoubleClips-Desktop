package com.vanvatcorporation.doubleclips.scene3d;

import com.vanvatcorporation.doubleclips.MediaLinks;
import com.vanvatcorporation.doubleclips.data.editing.Clip;
import com.vanvatcorporation.doubleclips.data.editing.ClipType;
import com.vanvatcorporation.doubleclips.data.editing.Timeline;
import com.vanvatcorporation.doubleclips.data.editing.Track;

import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.function.DoubleConsumer;

/** The desktop side of 3D scene clips: their files, and their pictures for an FFmpeg export. */
public final class Scenes {
    private static final int MAX_TEXTURE = 2048;

    private Scenes() { }

    public static Scene3dSource source(String projectPath, Consumer<String> log) {
        return new Scene3dSource(name -> MediaLinks.resolveFile(projectPath, name), Scenes::read, log);
    }

    private static Mesh3d.Texture read(byte[] file) throws IOException {
        BufferedImage image = javax.imageio.ImageIO.read(new ByteArrayInputStream(file));
        if (image == null) throw new IOException("This picture can't be read.");
        double k = Math.min(1.0, MAX_TEXTURE / (double) Math.max(image.getWidth(), image.getHeight()));
        int w = Math.max(1, (int) Math.round(image.getWidth() * k)), h = Math.max(1, (int) Math.round(image.getHeight() * k));
        BufferedImage plain = new BufferedImage(w, h, BufferedImage.TYPE_INT_ARGB);
        Graphics2D g = plain.createGraphics();
        g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR);
        g.drawImage(image, 0, 0, w, h, null);
        g.dispose();
        return new Mesh3d.Texture(w, h, plain.getRGB(0, 0, w, h, null, 0, w));
    }

    public static List<Clip> in(Timeline timeline) {
        List<Clip> out = new ArrayList<>();
        for (Track t : timeline.tracks) for (Clip c : t.clips) if (c.type == ClipType.SCENE_3D) out.add(c);
        return out;
    }

    public static File framesFolder(String projectPath, Clip clip) { return Scene3dSource.framesFolder(projectPath, clip.trackIndex, clip.startTime); }

    /** Seconds of the scene the clip plays, whatever its speed. */
    public static double sourceSeconds(Clip clip) { return Math.max(0.01, clip.timeMap().sourceOffset(clip.duration)); }

    /** Draws every 3D clip to pictures, which the FFmpeg command reads. False = cancelled. */
    public static boolean writeFrames(Timeline timeline, String projectPath, int frameRate, DoubleConsumer progress, BooleanSupplier cancelled, Consumer<String> log) throws IOException {
        List<Clip> scenes = in(timeline);
        Scene3dSource source = source(projectPath, log);
        for (int i = 0; i < scenes.size(); i++) {
            Clip c = scenes.get(i);
            final int done = i;
            if (!source.writeFrames(c.sceneConfig, framesFolder(projectPath, c), c.startClipTrim, sourceSeconds(c), frameRate, Math.max(2, c.width), Math.max(2, c.height),
                    f -> progress.accept((done + f) / scenes.size()), cancelled)) return false;
        }
        return true;
    }

    public static void removeFrames(Timeline timeline, String projectPath) {
        for (Clip c : in(timeline)) Scene3dSource.removeFrames(framesFolder(projectPath, c));
        new File(projectPath, "temp_scenes").delete();
    }
}
