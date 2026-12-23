package com.vanvatcorporation.doubleclips;

import com.vanvatcorporation.doubleclips.data.storage.StorageHelper;
import javafx.application.Platform;

import java.io.BufferedReader;
import java.io.File;
import java.io.IOException;
import java.io.InputStreamReader;
import java.lang.foreign.Arena;
import java.lang.foreign.FunctionDescriptor;
import java.lang.foreign.Linker;
import java.lang.foreign.MemorySegment;
import java.lang.foreign.SymbolLookup;
import java.lang.foreign.ValueLayout;
import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import java.util.function.Consumer;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Links to a template or an asset: {@code openeditz://template/<id>}, {@code openeditz://asset/<id>} (what the web's "Open in OpenEditz"
 * button opens), or the address of its page on the web. The same on Android (TemplateLink) and iOS (TemplateLinks). Anybody can make such a
 * link: it only ever names one of the two.
 * <p>
 * How a link gets here: macOS sends the running app (starting it if needed) an Apple event; the scheme is in the packaged app's Info.plist
 * (packaging/macos/Info.plist). Windows and Linux start the app again with the link as its argument: that second start hands it to the
 * running app over a loopback socket and ends. There the packaged app registers the scheme itself, for this user, when it starts.
 */
public final class AppLinks {
    private static final Pattern LINK = Pattern.compile(
            "(?:openeditz://template/|https://app\\.vanvatcorp\\.com/double-clips/templates/|https://openeditz\\.vanvatcorp\\.com/templates/)([A-Za-z0-9_-]{1,64})/?(?:[?#].*)?",
            Pattern.CASE_INSENSITIVE);
    private static final Pattern ASSET = Pattern.compile(
            "(?:openeditz://asset/|https://app\\.vanvatcorp\\.com/double-clips/assets/)([0-9a-f]{8}(?:-[0-9a-f]{4}){3}-[0-9a-f]{12})/?(?:[?#].*)?",
            Pattern.CASE_INSENSITIVE);
    private static final String OS = System.getProperty("os.name", "").toLowerCase(Locale.ROOT);

    private static Consumer<String> opener;
    /** A link that came before the window was there. */
    private static String waiting;

    private AppLinks() { }

    /** The template's id, or null when it isn't a link to a template. */
    public static String idOf(String link) {
        if (link == null) return null;
        Matcher m = LINK.matcher(link.trim());
        return m.matches() ? m.group(1) : null;
    }

    /** The asset's id, or null when it isn't a link to an asset. */
    public static String assetIdOf(String link) {
        if (link == null) return null;
        Matcher m = ASSET.matcher(link.trim());
        return m.matches() ? m.group(1).toLowerCase(Locale.ROOT) : null;
    }

    private static boolean isLink(String text) { return idOf(text) != null || assetIdOf(text) != null; }

    /** The window is ready: {@code open} gets every link that comes ({@link #idOf} or {@link #assetIdOf} reads it), on the JavaFX thread. */
    public static void setOpener(Consumer<String> open) {
        String first;
        synchronized (AppLinks.class) { opener = open; first = waiting; waiting = null; }
        if (first != null) open.accept(first);
    }

    static void receive(String link) {
        if (!isLink(link)) return;
        Consumer<String> open;
        synchronized (AppLinks.class) { open = opener; if (open == null) waiting = link; }
        if (open != null) Platform.runLater(() -> open.accept(link));
    }

    /**
     * First thing in main. Returns true when this start only had a link to hand to the app that is already running: the process should end.
     */
    public static boolean start(String[] args) {
        String link = null;
        for (String a : args) if (isLink(a)) link = a;
        try {
            if (OS.contains("mac")) listenForAppleEvents();
            else {
                if (link != null && handOver(link)) return true;
                listen();
                Thread t = new Thread(AppLinks::register, "link-scheme");
                t.setDaemon(true);
                t.start();
            }
        } catch (Throwable e) {
            System.err.println("[AppLinks] links from the web won't open here: " + e);
        }
        if (link != null) receive(link);
        return false;
    }

    // ---- one running app (Windows, Linux) ------------------------------------------------------------------------

    /** Where the running app listens: its port and a word only this user's programs can read. */
    private static File portFile() { return new File(StorageHelper.getAppDirectory(), "link.port"); }

    static boolean handOver(String link) {
        try {
            List<String> at = Files.readAllLines(portFile().toPath(), StandardCharsets.UTF_8);
            try (Socket s = new Socket()) {
                s.connect(new InetSocketAddress(InetAddress.getLoopbackAddress(), Integer.parseInt(at.get(0))), 1000);
                s.setSoTimeout(2000);
                s.getOutputStream().write((at.get(1) + "\n" + link + "\n").getBytes(StandardCharsets.UTF_8));
                s.getOutputStream().flush();
                return "ok".equals(new BufferedReader(new InputStreamReader(s.getInputStream(), StandardCharsets.UTF_8)).readLine());
            }
        } catch (IOException | RuntimeException e) {
            return false;       // nobody there: this start opens the link itself
        }
    }

    /** The app started last gets the links. */
    static void listen() throws IOException {
        ServerSocket server = new ServerSocket(0, 5, InetAddress.getLoopbackAddress());
        String word = UUID.randomUUID().toString();
        Files.writeString(portFile().toPath(), server.getLocalPort() + "\n" + word + "\n");
        Thread t = new Thread(() -> {
            while (true) {
                try (Socket s = server.accept()) {
                    s.setSoTimeout(2000);
                    BufferedReader in = new BufferedReader(new InputStreamReader(s.getInputStream(), StandardCharsets.UTF_8));
                    if (!word.equals(in.readLine())) continue;
                    String link = in.readLine();
                    s.getOutputStream().write("ok\n".getBytes(StandardCharsets.UTF_8));
                    receive(link);
                } catch (IOException e) {
                    if (server.isClosed()) return;
                }
            }
        }, "link-listener");
        t.setDaemon(true);
        t.start();
    }

    /** Tells the system that openeditz:// links are this app's, for this user. Only the packaged app: a run from the source has no launcher. */
    private static void register() {
        String app = System.getProperty("jpackage.app-path");
        if (app == null) return;
        try {
            if (OS.contains("win")) {
                String key = "HKCU\\Software\\Classes\\openeditz";
                run("reg", "add", key, "/ve", "/d", "URL:OpenEditz", "/f");
                run("reg", "add", key, "/v", "URL Protocol", "/d", "", "/f");
                run("reg", "add", key + "\\shell\\open\\command", "/ve", "/d", "\\\"" + app + "\\\" \\\"%1\\\"", "/f");
            } else {
                File folder = new File(System.getProperty("user.home"), ".local/share/applications");
                File entry = new File(folder, "openeditz-links.desktop");
                String text = "[Desktop Entry]\nType=Application\nName=OpenEditz\nExec=\"" + app + "\" %u\nNoDisplay=true\nMimeType=x-scheme-handler/openeditz;\n";
                if (entry.isFile() && Files.readString(entry.toPath()).equals(text)) return;
                folder.mkdirs();
                Files.writeString(entry.toPath(), text);
                run("xdg-mime", "default", entry.getName(), "x-scheme-handler/openeditz");
            }
        } catch (IOException | InterruptedException e) {
            System.err.println("[AppLinks] couldn't register openeditz:// links: " + e);
        }
    }

    private static void run(String... command) throws IOException, InterruptedException {
        new ProcessBuilder(command).redirectErrorStream(true).redirectOutput(ProcessBuilder.Redirect.DISCARD).start().waitFor();
    }

    // ---- macOS -----------------------------------------------------------------------------------------------------

    private static final int GURL = 0x4755524C /* 'GURL' */, DIRECT_OBJECT = 0x2D2D2D2D /* '----' */, UTF8 = 0x75746638 /* 'utf8' */;
    private static MethodHandle getParam;

    /**
     * "Open this address" is the Apple event GURL/GURL. JavaFX has no way to hear it and java.awt.Desktop's works only in an AWT app, so the
     * handler is put in the process's event table directly (AEInstallEventHandler).
     */
    private static void listenForAppleEvents() throws Throwable {
        Linker linker = Linker.nativeLinker();
        SymbolLookup lib = SymbolLookup.libraryLookup("/System/Library/Frameworks/ApplicationServices.framework/ApplicationServices", Arena.global());
        getParam = linker.downcallHandle(lib.find("AEGetParamPtr").orElseThrow(), FunctionDescriptor.of(ValueLayout.JAVA_INT, ValueLayout.ADDRESS,
                ValueLayout.JAVA_INT, ValueLayout.JAVA_INT, ValueLayout.ADDRESS, ValueLayout.ADDRESS, ValueLayout.JAVA_LONG, ValueLayout.ADDRESS));
        MemorySegment handler = linker.upcallStub(
                MethodHandles.lookup().findStatic(AppLinks.class, "onAppleEvent", MethodType.methodType(short.class, MemorySegment.class, MemorySegment.class, MemorySegment.class)),
                FunctionDescriptor.of(ValueLayout.JAVA_SHORT, ValueLayout.ADDRESS, ValueLayout.ADDRESS, ValueLayout.ADDRESS), Arena.global());
        MethodHandle install = linker.downcallHandle(lib.find("AEInstallEventHandler").orElseThrow(), FunctionDescriptor.of(ValueLayout.JAVA_SHORT,
                ValueLayout.JAVA_INT, ValueLayout.JAVA_INT, ValueLayout.ADDRESS, ValueLayout.ADDRESS, ValueLayout.JAVA_BYTE));
        short result = (short) install.invokeExact(GURL, GURL, handler, MemorySegment.NULL, (byte) 0);
        if (result != 0) throw new IOException("AEInstallEventHandler: " + result);
    }

    @SuppressWarnings("unused")   // called by macOS
    private static short onAppleEvent(MemorySegment event, MemorySegment reply, MemorySegment context) {
        try (Arena arena = Arena.ofConfined()) {
            MemorySegment text = arena.allocate(2048), type = arena.allocate(8), size = arena.allocate(8);
            int result = (int) getParam.invokeExact(event, DIRECT_OBJECT, UTF8, type, text, 2048L, size);
            long length = size.get(ValueLayout.JAVA_LONG, 0);
            if (result == 0 && length > 0 && length <= 2048) {
                receive(new String(text.asSlice(0, length).toArray(ValueLayout.JAVA_BYTE), StandardCharsets.UTF_8));
            }
        } catch (Throwable e) {
            System.err.println("[AppLinks] " + e);     // nothing may be thrown into the system's event loop
        }
        return 0;
    }
}
