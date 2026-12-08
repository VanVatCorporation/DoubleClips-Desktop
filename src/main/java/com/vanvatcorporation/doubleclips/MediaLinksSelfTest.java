package com.vanvatcorporation.doubleclips;

import java.io.File;
import java.nio.file.Files;
import java.util.List;

/** Plain-Java checks of {@link MediaLinks} and the pointer side of {@link ProjectLibrary}: {@code java ...MediaLinksSelfTest} prints "ok" or fails. */
public final class MediaLinksSelfTest {

    private static void check(boolean ok, String what) {
        if (!ok) throw new AssertionError(what);
    }

    public static void main(String[] args) throws Exception {
        File root = Files.createTempDirectory("medialinks").toFile();
        File project = new File(root, "project");
        new File(project, "Clips").mkdirs();
        File outside = new File(root, "outside");
        outside.mkdirs();
        File a = new File(outside, "a.mp4"), b = new File(outside, "b.png");
        Files.write(a.toPath(), new byte[1000]);
        Files.write(b.toPath(), new byte[50]);
        String path = project.getPath();

        MediaLinks links = MediaLinks.of(path);
        check(links.copyImports() && links.links().isEmpty(), "a project starts copying, with no pointers");
        check(!new File(project, MediaLinks.FILE_NAME).exists(), "the default writes no file");

        // import as pointers
        links.setCopyImports(false);
        String nameA = ProjectLibrary.linkIn(a, path, "", 12.5);
        String nameB = ProjectLibrary.linkIn(b, path, "", 0);
        check(nameA.equals("a.mp4") && nameB.equals("b.png"), "pointers take the file's name: " + nameA + " " + nameB);
        check(ProjectLibrary.linkIn(a, path, "", 12.5).equals(nameA) && links.links().size() == 2, "the same file imported again reuses its pointer");
        check(!new File(project, "Clips/a.mp4").exists(), "nothing was copied");
        check(MediaLinks.resolveFile(path, "a.mp4").equals(a.getAbsoluteFile()), "the clip reads the original");
        check(ProjectLibrary.scan(path).size() == 2, "pointers are in the library");

        // a different file with a taken name gets another name
        File other = new File(root, "other"); other.mkdirs();
        File a2 = new File(other, "a.mp4"); Files.write(a2.toPath(), new byte[7]);
        check(ProjectLibrary.linkIn(a2, path, "", 1).equals("a (1).mp4"), "a taken name is made unique");

        // saved and read back by a fresh instance
        MediaLinks.close(path);
        MediaLinks again = MediaLinks.of(path);
        check(!again.copyImports() && again.links().size() == 3 && again.get("a.mp4").duration == 12.5, "reloaded from MediaLinks.json");

        // holding does not stop reading
        again.holdAll();
        check(Files.readAllBytes(a.toPath()).length == 1000, "a held file can still be read");

        // lost: deleted, then changed
        again.releaseAll();
        check(again.lostLinks().isEmpty(), "nothing is lost yet");
        check(a.delete(), "delete the original");
        Thread.sleep(1600);
        check(MediaLinks.isLost(path, "a.mp4") && again.lostLinks().size() == 1, "a deleted file is lost");
        Files.write(b.toPath(), new byte[51]);
        Thread.sleep(1600);
        check(again.lostLinks().size() == 2, "a file whose size changed is lost too");

        // link it again
        File moved = new File(other, "moved-a.mp4"); Files.write(moved.toPath(), new byte[300]);
        again.relink("a.mp4", moved, 13);
        check(!MediaLinks.isLost(path, "a.mp4") && MediaLinks.resolveFile(path, "a.mp4").equals(moved.getAbsoluteFile()), "relinked");
        check(again.get("a.mp4").size == 300 && again.get("a.mp4").duration == 13, "what is recorded follows the new file");

        // rename and delete a pointer
        ProjectLibrary.rename("a.mp4", "renamed.mp4", path);
        check(again.isLink("renamed.mp4") && !again.isLink("a.mp4"), "renamed");
        ProjectLibrary.delete("a (1).mp4", path);
        check(!again.isLink("a (1).mp4") && a2.exists(), "deleting a pointer never touches the original");

        // a real copy of that name wins over a pointer
        Files.write(new File(project, "Clips/renamed.mp4").toPath(), new byte[5]);
        check(MediaLinks.resolveFile(path, "renamed.mp4").equals(new File(project, "Clips/renamed.mp4")), "a file in Clips wins");
        new File(project, "Clips/renamed.mp4").delete();

        // switching copying on copies the valid pointers (b is lost: it stays)
        int[] result = again.setCopyImports(true);
        check(result[0] == 1 && result[1] == 1, "one copied, one left: " + result[0] + "/" + result[1]);
        check(new File(project, "Clips/renamed.mp4").length() == 300 && !again.isLink("renamed.mp4") && again.isLink("b.png"), "the valid pointer became a copy");
        check(MediaLinks.resolveFile(path, "renamed.mp4").equals(new File(project, "Clips/renamed.mp4")), "and is read from Clips");

        // everything linked + copying on: no file is left behind
        again.remove("b.png");
        check(!new File(project, MediaLinks.FILE_NAME).exists(), "no pointers and copying: the file is gone");

        MediaLinks.close(path);
        System.out.println("ok");
    }
}
