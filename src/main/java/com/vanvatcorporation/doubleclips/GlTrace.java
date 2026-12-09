package com.vanvatcorporation.doubleclips;

import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * DOUBLECLIPS_GLTRACE=1: each kind of GPU pass says its name once, right before its first draw. A driver message that is logged
 * once (macOS: "UNSUPPORTED (log once): POSSIBLE ISSUE: unit 1 ...") then comes right after the name of the pass that caused it.
 * Off by default: costs nothing then.
 */
final class GlTrace {

    private GlTrace() {}

    private static final boolean ON = "1".equals(System.getenv("DOUBLECLIPS_GLTRACE"));
    private static final Set<String> SEEN = ConcurrentHashMap.newKeySet();

    static void pass(String name) {
        if (ON && SEEN.add(name)) {
            System.err.println("LOG GL pass: " + name);
            System.err.flush();
        }
    }
}
