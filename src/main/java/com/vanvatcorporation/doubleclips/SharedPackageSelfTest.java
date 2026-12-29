package com.vanvatcorporation.doubleclips;

import java.io.File;
import java.nio.file.Files;

/** Checks {@link SharedPackage}: {@code java ...SharedPackageSelfTest} prints "ok" or fails. Uses the bundled animation files as samples. */
public final class SharedPackageSelfTest {
    private static void check(boolean ok, String what) { if (!ok) throw new AssertionError(what); }

    private static String res(String name) throws Exception {
        return new String(Files.readAllBytes(new File(System.getProperty("anim.dir", "src/main/resources/animations"), name).toPath()),
                java.nio.charset.StandardCharsets.UTF_8);
    }

    private static String rename(String json, String oldId, String newId) { return json.replace("\"id\": \"" + oldId + "\"", "\"id\": \"" + newId + "\"").replace("\"id\":\"" + oldId + "\"", "\"id\":\"" + newId + "\""); }

    private static boolean fails(String json, File dir, String contains) {
        try { SharedPackage.install(json, dir); return false; }
        catch (ClipAnimationLoader.FormatException e) {
            if (contains != null && !e.getMessage().contains(contains)) throw new AssertionError("wrong error: " + e.getMessage());
            return true;
        }
    }

    public static void main(String[] args) throws Exception {
        ClipAnimationAssets.loadBuiltIns();
        File dir = Files.createTempDirectory("pkgtest").toFile();
        String anim = rename(res("in/pop-in.json"), "pop-in", "neon-pop-in");
        String effect = rename(res("effects/blur.json"), "blur", "neon-blur");
        String trans = res("transitions/" + new File(System.getProperty("anim.dir", "src/main/resources/animations"), "transitions").list()[0]);
        String tid = trans.replaceAll("(?s).*\"id\"\\s*:\\s*\"([^\"]+)\".*", "$1");
        trans = rename(trans, tid, "neon-" + tid);

        String pkg = "{\"schema\":1,\"format\":\"openeditz-package\",\"id\":\"neon-pack\",\"name\":\"Neon\",\"version\":2,"
                + "\"animations\":[" + anim + "],\"effects\":[" + effect + "],\"transitions\":[" + trans + "],"
                + "\"textAnimations\":[{\"id\":\"wave\",\"name\":\"Wave\",\"look\":{\"colorHex\":\"#FFD60A\",\"outlineWidth\":3},"
                + "\"unit\":\"character\",\"stagger\":0.5,\"order\":\"centerOut\",\"in\":\"neon-pop-in\",\"out\":\"fade-out\"}]}";
        SharedPackage.Info info = SharedPackage.install(pkg, dir);
        check(info.itemCount() == 4 && info.version == 2, "counts");
        check(ClipAnimationLoader.get("neon-pop-in") != null, "animation registered");
        check(EffectStyleLoader.get("neon-blur") != null, "effect registered");
        check(SharedPackage.textAnimation("wave") != null && SharedPackage.textAnimation("wave").unit.equals("character"), "text registered");
        check(new File(dir, "neon-pack.json").isFile() && new File(dir, "neon-pack.json").exists(), "file stored");
        check(SharedPackage.list(dir).size() == 1, "listed");
        check(TextPresets.builtIns().stream().anyMatch(d -> "wave".equals(d.id) && "#FFD60A".equals(d.colorHex) && d.unitMode == null), "its look is a text style");
        check(SharedPackage.textAnimations(ClipAnimation.Direction.IN).stream().anyMatch(t -> "wave".equals(t.id)), "its movement is a text animation");

        SharedPackage.install(pkg, dir); // same package again = update, allowed

        // rejects, each leaving nothing behind
        check(fails(pkg.replace("\"id\":\"neon-pack\"", "\"id\":\"other\""), dir, "already used"), "another package can't take the ids");
        check(fails(rename(pkg, "neon-pop-in", "pop-in"), dir, null), "built-in id refused");
        check(fails(pkg.replace("\"schema\":1,\"format\"", "\"schema\":2,\"format\""), dir, "schema"), "schema");
        check(fails(pkg.replace("openeditz-package", "x"), dir, "format"), "format");
        check(fails(pkg.replace("\"stagger\":0.5", "\"stagger\":2"), dir, "stagger"), "stagger range");
        check(fails(pkg.replace("\"stagger\":0.5", "\"stagger\":0.5,\"echoes\":6"), dir, "echoes"), "echoes range");
        check(fails(pkg.replace("\"stagger\":0.5", "\"stagger\":0.5,\"echoes\":1.5"), dir, "echoes"), "echoes whole number");
        check(fails(pkg.replace("\"unit\":\"character\",\"stagger\":0.5", "\"unit\":\"none\",\"echoes\":2"), dir, "echoes"), "echoes need a unit");
        check(fails(pkg.replace("\"unit\":\"character\"", "\"unit\":\"letters\""), dir, "unit"), "unit");
        check(fails(pkg.replace("\"out\":\"fade-out\"", "\"out\":\"fade-in\""), dir, "out"), "direction mismatch");
        check(fails(pkg.replace("\"colorHex\":\"#FFD60A\"", "\"colorHex\":\"red\""), dir, "colour"), "colour");
        check(fails(pkg.replace("\"name\":\"Wave\",", "\"name\":\"Wave\",\"fontFile\":\"x.ttf\","), dir, "unknown key"), "unknown key");
        check(fails(pkg.replace("\"wave\"", "\"WAVE\""), dir, "a-z"), "id characters");
        check(fails("{\"schema\":1,\"format\":\"openeditz-package\",\"id\":\"empty\",\"name\":\"E\"}", dir, "nothing"), "empty");
        check(fails(pkg.replace("\"id\":\"neon-pack\"", "\"id\":\"dup\"").replace("\"neon-blur\"", "\"neon-pop-in\""), dir, null), "duplicate/unknown");
        check(!new File(dir, "dup.json").exists() && !new File(dir, "other.json").exists(), "nothing written for rejects");

        check(SharedPackage.remove("neon-pack", dir) && SharedPackage.list(dir).isEmpty(), "removed");
        System.out.println("ok");
    }
}
