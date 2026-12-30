package com.vanvatcorporation.doubleclips;

import java.util.LinkedHashMap;
import java.util.Map;

public class ScriptAssetSelfTest {
    static int bad;
    static void refuses(String what, String json) {
        try { ScriptAsset.parse(json); bad++; System.out.println("FAIL accepted: " + what); } catch (ScriptAsset.BadScript e) { /* good */ }
    }
    public static void main(String[] a) throws Exception {
        Map<String, String> f = new LinkedHashMap<>();
        f.put("Opacity", "clamp(progress * 4, 0, 1)");
        f.put("PosY", "20 * sin(time * 6)");
        f.put("text", "\"t=\" + format(time, 1)");
        String json = ScriptAsset.toJson("Wobble", "me", "d", f);
        ScriptAsset s = ScriptAsset.parse(json);
        if (!s.name.equals("Wobble") || s.formulas.size() != 3 || !s.formulas.get("PosY").equals("20 * sin(time * 6)")) { bad++; System.out.println("FAIL round trip"); }
        refuses("not json", "hello");
        refuses("array", "[]");
        refuses("wrong format", "{\"schema\":1,\"format\":\"x\",\"formulas\":{\"PosX\":\"1\"}}");
        refuses("newer schema", "{\"schema\":2,\"format\":\"openeditz-script\",\"formulas\":{\"PosX\":\"1\"}}");
        refuses("no formulas", "{\"schema\":1,\"format\":\"openeditz-script\",\"formulas\":{}}");
        refuses("unknown property", "{\"schema\":1,\"format\":\"openeditz-script\",\"formulas\":{\"Pivot\":\"1\"}}");
        refuses("bad formula", "{\"schema\":1,\"format\":\"openeditz-script\",\"formulas\":{\"PosX\":\"1 +\"}}");
        refuses("unknown name", "{\"schema\":1,\"format\":\"openeditz-script\",\"formulas\":{\"PosX\":\"secret + 1\"}}");
        refuses("not a string", "{\"schema\":1,\"format\":\"openeditz-script\",\"formulas\":{\"PosX\":5}}");
        refuses("text formula for a number", "{\"schema\":1,\"format\":\"openeditz-script\",\"formulas\":{\"PosX\":\"\\\"a\\\"\"}}");
        refuses("number formula for text kept ok?", "{\"schema\":1,\"format\":\"openeditz-script\",\"formulas\":{\"PosX\":\"__import__('os')\"}}");
        System.out.println(bad == 0 ? "ok" : bad + " failure(s)");
        if (bad != 0) System.exit(1);
    }
}
