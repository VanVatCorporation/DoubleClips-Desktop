package com.vanvatcorporation.doubleclips.mcp;

import com.google.gson.JsonObject;
import javafx.embed.swing.SwingFXUtils;
import javafx.scene.image.Image;

import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.util.Base64;
import java.util.concurrent.CompletableFuture;

/**
 * The "provide more context for AI" picture: a frame of the preview as a JPEG, shrunk so its longest side is the size chosen in Settings.
 * Off by default (see {@link McpSettings#contextFrames()}); a picture costs the AI many tokens and shows what is in the project.
 */
final class McpFrames {
    private McpFrames() {}

    /** Starts the capture (JavaFX thread). The future completes with {"__image": base64, "__mime": ..., ...} or fails with a ToolError. */
    static CompletableFuture<JsonObject> start(JsonObject args, McpEditor editor) {
        McpSettings st = McpSettings.get();
        if (!st.contextFrames()) throw new McpTools.ToolError("The user has not allowed pictures for AI apps (Settings > AI (MCP) > Frames).");
        float at = args != null && args.has("at") ? args.get("at").getAsFloat() : editor.mcpPlayhead();
        float end = Math.max(0f, editor.mcpTimeline().duration);
        if (!Float.isFinite(at) || at < 0 || at > end) throw new McpTools.ToolError("\"at\" must be 0 to " + Math.round(end * 100) / 100.0 + " seconds.");
        CompletableFuture<JsonObject> future = new CompletableFuture<>();
        final int side = st.frameSize();
        boolean started = editor.mcpCaptureFrame(at, image -> {
            try {
                future.complete(encode(image, side, at));
            } catch (RuntimeException e) {
                future.completeExceptionally(new McpTools.ToolError("Could not make the picture: " + e.getMessage()));
            }
        });
        if (!started) throw new McpTools.ToolError("The preview is not running, so there is no picture to give. Ask the user to open the project's preview.");
        return future;
    }

    static JsonObject encode(Image image, int maxSide, float at) {
        if (image == null) throw new McpTools.ToolError("The preview has no picture yet.");
        BufferedImage src = SwingFXUtils.fromFXImage(image, null);
        double scale = Math.min(1.0, maxSide / (double) Math.max(src.getWidth(), src.getHeight()));
        int w = Math.max(1, (int) Math.round(src.getWidth() * scale)), h = Math.max(1, (int) Math.round(src.getHeight() * scale));
        BufferedImage rgb = new BufferedImage(w, h, BufferedImage.TYPE_INT_RGB);   // JPEG has no alpha
        Graphics2D g = rgb.createGraphics();
        try {
            g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR);
            g.setColor(java.awt.Color.BLACK);
            g.fillRect(0, 0, w, h);
            g.drawImage(src, 0, 0, w, h, null);
        } finally { g.dispose(); }
        try {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            javax.imageio.ImageWriter writer = javax.imageio.ImageIO.getImageWritersByFormatName("jpeg").next();
            javax.imageio.ImageWriteParam param = writer.getDefaultWriteParam();
            param.setCompressionMode(javax.imageio.ImageWriteParam.MODE_EXPLICIT);
            param.setCompressionQuality(0.8f);
            try (javax.imageio.stream.ImageOutputStream ios = javax.imageio.ImageIO.createImageOutputStream(out)) {
                writer.setOutput(ios);
                writer.write(null, new javax.imageio.IIOImage(rgb, null, null), param);
            } finally { writer.dispose(); }
            JsonObject o = new JsonObject();
            o.addProperty("__image", Base64.getEncoder().encodeToString(out.toByteArray()));
            o.addProperty("__mime", "image/jpeg");
            o.addProperty("atSeconds", Math.round(at * 1000) / 1000.0);
            o.addProperty("width", w);
            o.addProperty("height", h);
            return o;
        } catch (java.io.IOException e) {
            throw new McpTools.ToolError("Could not encode the picture: " + e.getMessage());
        }
    }
}
