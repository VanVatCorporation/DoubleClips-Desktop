package com.vanvatcorporation.doubleclips.i18n;

import java.io.StringReader;
import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Plain-Java checks of {@link AppLanguage} and {@link I18n}: prints "ok" or fails. */
public final class I18nSelfTest {

    private static void check(boolean ok, String what) {
        if (!ok) throw new AssertionError(what);
    }

    public static void main(String[] args) throws Exception {
        // the picker: alphabetical by the language's own name
        check(AppLanguage.sortedForPicker().get(0).code.equals("en") && AppLanguage.sortedForPicker().get(1).code.equals("vi"), "picker order");

        // resolve: a supported choice wins, "system" follows the computer, anything else is English
        check(AppLanguage.resolve("vi", Arrays.asList("en-US")).equals("vi"), "explicit choice");
        check(AppLanguage.resolve("system", Arrays.asList("vi-VN", "en")).equals("vi"), "system -> first supported (vi-VN)");
        check(AppLanguage.resolve("system", Arrays.asList("fr_FR", "vi")).equals("vi"), "system skips unsupported");
        check(AppLanguage.resolve("system", Arrays.asList("fr", "de")).equals("en"), "system, none ours -> English");
        check(AppLanguage.resolve("xx", Arrays.asList("vi")).equals("vi"), "unknown stored choice acts as system");
        check(AppLanguage.resolve(null, null).equals("en"), "null");

        // the .strings format
        Map<String, String> t = I18n.parse(new StringReader(
                "/* header */\n\"Cancel\" = \"Hủy\";\n// note\n\"Say \\\"hi\\\"\" = \"Nói \\\"xin chào\\\"\";\n"
                        + "\"Line\\nbreak\" = \"Dòng\\nmới\";\n\"Dot \\u2022 here\" = \"Chấm \\u2022 đây\";\n\"A = B;\" = \"x = y;\";\n"));
        check("Hủy".equals(t.get("Cancel")), "plain");
        check("Nói \"xin chào\"".equals(t.get("Say \"hi\"")), "escaped quotes");
        check("Dòng\nmới".equals(t.get("Line\nbreak")), "newline");
        check("Chấm \u2022 đây".equals(t.get("Dot \u2022 here")), "unicode escape");
        check("x = y;".equals(t.get("A = B;")), "= and ; inside a string");
        check(t.size() == 5, "5 entries, got " + t.size());

        // the real Vietnamese table: loads, and every key keeps the placeholders of its English text
        I18n.setLanguage("vi");
        check("vi".equals(I18n.currentCode()), "vi active");
        check(!"Cancel".equals(I18n.t("Cancel")), "Cancel is translated: " + I18n.t("Cancel"));
        check("Some text nobody translated".equals(I18n.t("Some text nobody translated")), "missing = English");
        int[] changes = {0};
        Runnable r = () -> changes[0]++;
        I18n.addChangeListener(r);
        I18n.setLanguage("vi");
        check(changes[0] == 0, "same language: no notification");
        I18n.setLanguage("en");
        check(changes[0] == 1 && "Cancel".equals(I18n.t("Cancel")), "back to English notifies once");
        I18n.setLanguage("zz");
        check("en".equals(I18n.currentCode()), "unknown code = English");
        I18n.removeChangeListener(r);

        // format: a bad translation falls back to the English pattern instead of throwing
        check("3 of 5".equals(I18n.f("%d of %d", 3, 5)), "format");

        // the source (run from the project's folder): no text typed into the code, each text and each built-in style has its Vietnamese
        File source = new File("src/main/java");
        if (source.isDirectory()) {
            String typed = hardcoded(source, new HashSet<>(Arrays.asList("OpenEditz", "DoubleClips", "DoubleClips Desktop", "FFmpeg", "OpenGL")));
            check(typed.isEmpty(), "use I18n.t for:" + typed);
            Map<String, String> vi;
            try (java.io.Reader in = Files.newBufferedReader(new File("src/main/resources/i18n/vi.strings").toPath(), StandardCharsets.UTF_8)) { vi = I18n.parse(in); }
            String missing = untranslated(source, vi);
            check(missing.isEmpty(), "vi.strings:" + missing);
            String unnamed = unnamedStyles(new File("src/main/resources/animations"));
            check(unnamed.isEmpty(), "styles without a Vietnamese name:" + unnamed);
        }
        System.out.println("ok");
    }

    private static final Pattern SCREEN_CALL = Pattern.compile(
            "(?:\\.(?:setText|setTitle|setHeaderText|setContentText|setPromptText)\\(\\s*|new (?:Label|Button|CheckBox|ToggleButton|RadioButton|Tooltip|MenuItem|Menu|CheckMenuItem|Hyperlink|Tab|TitledPane)\\(\\s*)"
                    + "(\"(?:[^\"\\\\\\n]|\\\\.)*\")(?!\\s*\\.equals)");

    private static final Pattern LITERAL = Pattern.compile("\"((?:[^\"\\\\\\n]|\\\\.)*)\"");
    /** A literal, or literals glued with +, as the whole first argument of I18n.t / I18n.f. */
    private static final Pattern KEY = Pattern.compile("I18n\\.[tf]\\(\\s*(\"(?:[^\"\\\\\\n]|\\\\.)*\"(?:\\s*\\+\\s*\"(?:[^\"\\\\\\n]|\\\\.)*\")*)\\s*[,)]");
    private static final Pattern PLACEHOLDER = Pattern.compile("%(?:\\d+\\$)?[-+,0]*\\d*(?:\\.\\d+)?([a-zA-Z%])");

    /** The text of one or more glued literals. */
    private static String text(String literals) {
        StringBuilder out = new StringBuilder();
        Matcher m = LITERAL.matcher(literals);
        while (m.find()) out.append(m.group(1));
        String s = out.toString();
        Matcher u = Pattern.compile("\\\\u([0-9a-fA-F]{4})").matcher(s);
        StringBuffer b = new StringBuffer();
        while (u.find()) u.appendReplacement(b, Matcher.quoteReplacement(String.valueOf((char) Integer.parseInt(u.group(1), 16))));
        u.appendTail(b);
        return b.toString().replace("\\n", "\n").replace("\\t", "\t").replace("\\\"", "\"").replace("\\'", "'").replace("\\\\", "\\");
    }

    /** Something a person reads: a word of three letters or more once the placeholders are gone. */
    private static boolean hasWords(String s) {
        return Pattern.compile("[A-Za-z]{3}").matcher(PLACEHOLDER.matcher(s).replaceAll("")).find();
    }

    private static List<String> placeholders(String s) {
        List<String> out = new ArrayList<>();
        Matcher m = PLACEHOLDER.matcher(s);
        while (m.find()) out.add(m.group(1));
        Collections.sort(out);
        return out;
    }

    private static String withoutComments(String s) {
        s = Pattern.compile("/\\*.*?\\*/", Pattern.DOTALL).matcher(s).replaceAll("");
        return Pattern.compile("(?m)^\\s*//.*$").matcher(s).replaceAll("");
    }

    private static List<File> javaFiles(File dir) {
        List<File> out = new ArrayList<>();
        File[] all = dir.listFiles();
        if (all == null) return out;
        java.util.Arrays.sort(all);
        for (File f : all) {
            if (f.isDirectory()) out.addAll(javaFiles(f));
            else if (f.getName().endsWith(".java") && !f.getName().endsWith("SelfTest.java") && !f.getName().equals("I18n.java")) out.add(f);
        }
        return out;
    }

    private static String read(File f) throws Exception {
        return new String(Files.readAllBytes(f.toPath()), StandardCharsets.UTF_8);
    }

    /** Calls that put text on screen, given a plain literal. */
    private static String hardcoded(File source, Set<String> allowed) throws Exception {
        StringBuilder bad = new StringBuilder();
        for (File f : javaFiles(source)) {
            Matcher m = SCREEN_CALL.matcher(withoutComments(read(f)));
            while (m.find()) {
                String s = text(m.group(1));
                if (hasWords(s) && !allowed.contains(s)) bad.append("\n").append(f.getName()).append(": ").append(m.group());
            }
        }
        return bad.toString();
    }

    /** Keys without a translation, or whose translation has other placeholders. */
    private static String untranslated(File source, Map<String, String> vi) throws Exception {
        StringBuilder bad = new StringBuilder();
        for (File f : javaFiles(source)) {
            Matcher m = KEY.matcher(withoutComments(read(f)));
            while (m.find()) {
                String key = text(m.group(1));
                if (!hasWords(key)) continue;
                String value = vi.get(key);
                if (value == null) bad.append("\n").append(f.getName()).append(": no Vietnamese for \"").append(key).append('"');
                else if (m.group().startsWith("I18n.f") && !placeholders(key).equals(placeholders(value))) bad.append("\nother placeholders: ").append(key);
            }
        }
        return bad.toString();
    }

    /** Built-in styles without a Vietnamese name. */
    private static String unnamedStyles(File dir) throws Exception {
        StringBuilder bad = new StringBuilder();
        File[] all = dir.listFiles();
        if (all == null) return "\nno folder " + dir;
        for (File f : all) {
            if (f.isDirectory()) bad.append(unnamedStyles(f));
            else if (f.getName().endsWith(".json") && !Pattern.compile("\"names\"\\s*:\\s*\\{[^}]*\"vi\"").matcher(read(f)).find()) bad.append("\n").append(f.getName());
        }
        return bad.toString();
    }
}
