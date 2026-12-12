package com.vanvatcorporation.doubleclips;

import java.io.BufferedReader;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.Map;

/** Runs expression-tests.tsv through Expression. `java ... ExpressionSelfTest` prints "ok" or the failures. */
public class ExpressionSelfTest {
    public static void main(String[] args) throws Exception {
        InputStream in = ExpressionSelfTest.class.getResourceAsStream("/expression-tests.tsv");
        BufferedReader r = new BufferedReader(new InputStreamReader(in, StandardCharsets.UTF_8));
        String line; int n = 0, bad = 0;
        while ((line = r.readLine()) != null) {
            if (line.startsWith("#") || line.isEmpty()) continue;
            String[] p = line.split("\t", 3);
            if (p.length < 3) { System.out.println("BAD LINE: " + line); bad++; continue; }
            n++;
            String got;
            try {
                Expression e = Expression.compile(p[2]);
                got = Expression.str(e.eval(vars(p[1])));
            } catch (Expression.ExprException ex) { got = "!"; }
            if (!got.equals(p[0])) { bad++; System.out.println("FAIL  " + p[2] + "  expected [" + p[0] + "] got [" + got + "]"); }
        }
        // limits
        StringBuilder deep = new StringBuilder();
        for (int i = 0; i < 100; i++) deep.append('(');
        deep.append('1');
        for (int i = 0; i < 100; i++) deep.append(')');
        bad += mustFail(deep.toString(), "deep nesting");
        bad += mustFail("1" + "+1".repeat(600), "too many nodes / long");
        bad += mustFail("x".repeat(1001), "too long");
        // determinism of random
        double a = Expression.random(7), b = Expression.random(7), c = Expression.random(8);
        if (a != b || a == c || a < 0 || a >= 1) { bad++; System.out.println("FAIL random"); }
        System.out.println(bad == 0 ? "ok (" + n + " cases)" : bad + " failure(s)");
        if (bad != 0) System.exit(1);
    }

    static int mustFail(String src, String what) {
        try { Expression.compile(src).eval(new HashMap<String, Object>()); System.out.println("FAIL should be refused: " + what); return 1; }
        catch (Expression.ExprException e) { return 0; }
    }

    static Map<String, Object> vars(String s) {
        Map<String, Object> m = new HashMap<>();
        if (s.isEmpty()) return m;
        for (String kv : s.split(";")) {
            int i = kv.indexOf('=');
            String k = kv.substring(0, i), v = kv.substring(i + 1);
            if (v.startsWith("\"")) m.put(k, v.substring(1, v.length() - 1));
            else if (v.equals("True")) m.put(k, Boolean.TRUE);
            else if (v.equals("False")) m.put(k, Boolean.FALSE);
            else m.put(k, Double.parseDouble(v));
        }
        return m;
    }
}
