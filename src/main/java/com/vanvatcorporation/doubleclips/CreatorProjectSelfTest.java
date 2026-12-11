package com.vanvatcorporation.doubleclips;

import java.io.File;
import java.nio.file.Files;
import java.util.List;

/** Checks {@link CreatorProject}: {@code java ...CreatorProjectSelfTest} prints "ok" or fails. */
public final class CreatorProjectSelfTest {
    private static void check(boolean ok, String what) { if (!ok) throw new AssertionError(what); }

    public static void main(String[] args) throws Exception {
        ClipAnimationAssets.loadBuiltIns();
        File dir = Files.createTempDirectory("cptest").toFile();

        check(CreatorProject.slug("My Neon Pack!") .equals("my-neon-pack"), "slug");
        check(CreatorProject.slug("  ").equals("my-package"), "slug empty");

        String d = CreatorProject.create("Cool Pack", "Me");
        check(CreatorProject.check(d, dir).itemCount() == 1, "fresh draft is valid");
        check(CreatorProject.meta(d, "id").equals("cool-pack"), "id");

        // every kind of starter, added one after another, keeps the draft valid
        for (String s : CreatorProject.SECTIONS) d = CreatorProject.addStarter(d, s);
        d = CreatorProject.addStarter(d, "animations");
        SharedPackage.Info info = CreatorProject.check(d, dir);
        check(info.animations == 2 && info.effects == 1 && info.transitions == 1 && info.textAnimations == 2, "counts " + info.itemCount());
        List<CreatorProject.Item> items = CreatorProject.items(d);
        check(items.size() == 6, "items");

        // edit one item through its own text
        CreatorProject.Item fx = null;
        for (CreatorProject.Item i : items) if (i.section.equals("effects")) fx = i;
        String text = CreatorProject.itemJson(d, "effects", fx.id);
        check(text.contains("blur"), "item json");
        d = CreatorProject.putItem(d, "effects", fx.id, text.replace("0.01", "0.02").replace("\"id\": \"" + fx.id + "\"", "\"id\": \"cool-glow\""));
        check(CreatorProject.itemJson(d, "effects", "cool-glow").contains("0.02"), "renamed + edited");
        check(CreatorProject.itemJson(d, "effects", fx.id) == null, "old id gone");
        CreatorProject.check(d, dir);

        // errors are readable and change nothing
        try { CreatorProject.putItem(d, "effects", "cool-glow", "{\"id\":\"Bad Id\"}"); check(false, "bad id"); } catch (ClipAnimationLoader.FormatException e) { check(e.getMessage().contains("id"), e.getMessage()); }
        try { CreatorProject.putItem(d, "effects", "cool-glow", "not json"); check(false, "bad json"); } catch (ClipAnimationLoader.FormatException e) { /* ok */ }
        String broken = CreatorProject.putItem(d, "effects", "cool-glow", "{\"id\":\"cool-glow\",\"name\":\"x\",\"filters\":[{\"op\":\"nope\"}]}");
        try { CreatorProject.check(broken, dir); check(false, "invalid item must fail the check"); } catch (ClipAnimationLoader.FormatException e) { check(e.getMessage().contains("effects[0]"), e.getMessage()); }
        try { CreatorProject.exportBundle(broken, null, new File(dir, "x.zip"), dir); check(false, "export of invalid"); } catch (ClipAnimationLoader.FormatException e) { /* ok */ }
        check(!new File(dir, "x.zip").exists(), "no file for an invalid draft");

        // a duplicate id is refused inside one section
        try { CreatorProject.putItem(d, "animations", null, CreatorProject.itemJson(d, "animations", items.get(1).id)); check(false, "dup"); } catch (ClipAnimationLoader.FormatException e) { check(e.getMessage().contains("already"), e.getMessage()); }

        // meta
        d = CreatorProject.setMeta(d, null, "Cool Pack 2", "", "About", 3);
        info = CreatorProject.check(d, dir);
        check(info.version == 3 && info.name.equals("Cool Pack 2") && (info.author == null || info.author.isEmpty()), "meta");

        // remove
        String removed = CreatorProject.removeItem(d, "transitions", items.get(3).id);
        check(CreatorProject.check(removed, dir).transitions == 0, "removed");

        // export -> import round trip
        File zip = new File(dir, "cool.zip");
        byte[] preview = new byte[]{1, 2, 3};
        CreatorProject.exportBundle(d, preview, zip, dir);
        check(CreatorProject.readBundlePreview(zip).length == 3, "preview in bundle");
        File target = Files.createTempDirectory("cpinstall").toFile();
        SharedPackage.Info installed = CreatorProject.importBundle(zip, target);
        check(installed.id.equals("cool-pack") && installed.itemCount() == info.itemCount(), "installed");
        check(SharedPackage.textAnimation(CreatorProject.items(d).get(CreatorProject.items(d).size() - 1).id) != null
                || SharedPackage.textAnimations().size() >= 1, "text animation visible");

        check(CreatorProject.isBundle(zip), "isBundle");
        check("a-b".equals(CreatorProject.idOfItem("{\"id\":\"a-b\"}")) && CreatorProject.idOfItem("{\"id\":\"A B\"}") == null, "idOfItem");

        // a plain zip is not a bundle
        File junk = new File(dir, "junk.zip");
        try (java.util.zip.ZipOutputStream z = new java.util.zip.ZipOutputStream(new java.io.FileOutputStream(junk))) {
            z.putNextEntry(new java.util.zip.ZipEntry("a.txt")); z.write(1); z.closeEntry();
        }
        check(!CreatorProject.isBundle(junk), "junk is no bundle");
        try { CreatorProject.importBundle(junk, target); check(false, "junk"); } catch (ClipAnimationLoader.FormatException e) { /* ok */ }
        System.out.println("ok");
    }
}
