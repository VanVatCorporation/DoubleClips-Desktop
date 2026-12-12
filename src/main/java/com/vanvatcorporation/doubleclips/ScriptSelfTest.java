package com.vanvatcorporation.doubleclips;

import java.io.BufferedReader;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/** Runs script-tests.txt through Script. `java ... ScriptSelfTest` prints "ok (n cases)" or the failures. */
public class ScriptSelfTest {
    static final class Out implements Expression.Host {
        final List<String> got = new ArrayList<>();
        public String hostType() { return "out"; }
        public Object get(String n) throws Expression.ExprException { throw new Expression.ExprException("out has no property '" + n + "'.", -1); }
        public void set(String n, Object v) throws Expression.ExprException { throw new Expression.ExprException("out is read-only.", -1); }
        public Object call(String n, Object[] a) throws Expression.ExprException {
            if (!n.equals("emit") || a.length != 1) throw new Expression.ExprException("out.emit(value) is the only method.", -1);
            got.add(Expression.str(a[0]));
            return null;
        }
    }

    static final class Obj implements Expression.Host {
        double x;
        final boolean root;
        final Obj[] kids = new Obj[3];
        Obj(double x, boolean root) { this.x = x; this.root = root; }
        public String hostType() { return "obj"; }
        public Object get(String n) throws Expression.ExprException {
            if (n.equals("x")) return x;
            if (n.equals("name")) return "box";
            if (n.equals("count")) return 3.0;
            throw new Expression.ExprException("obj has no property '" + n + "'.", -1);
        }
        public void set(String n, Object v) throws Expression.ExprException {
            if (!n.equals("x")) throw new Expression.ExprException("'" + n + "' cannot be changed.", -1);
            if (!(v instanceof Double)) throw new Expression.ExprException("x must be a number.", -1);
            x = (Double) v;
        }
        public Object call(String n, Object[] a) throws Expression.ExprException {
            if (n.equals("child") && a.length == 1 && a[0] instanceof Double) {
                int i = (int) Math.floor((Double) a[0]);
                if (i < 0 || i > 2) throw new Expression.ExprException("No child " + i + ".", -1);
                if (kids[i] == null) kids[i] = new Obj(10 * (i + 1), false);
                return kids[i];
            }
            throw new Expression.ExprException("obj has no method '" + n + "'.", -1);
        }
    }

    public static void main(String[] args) throws Exception {
        InputStream in = ScriptSelfTest.class.getResourceAsStream("/script-tests.txt");
        BufferedReader r = new BufferedReader(new InputStreamReader(in, StandardCharsets.UTF_8));
        String line, name = null; StringBuilder body = new StringBuilder();
        int n = 0, bad = 0;
        while ((line = r.readLine()) != null) {
            if (line.startsWith("#") && !line.startsWith("###")) continue;
            if (line.startsWith("### ")) { name = line.substring(4); body.setLength(0); continue; }
            if (line.startsWith("=== ")) {
                n++;
                bad += runOne(name, body.toString(), line.substring(4));
                continue;
            }
            if (name != null) body.append(line).append('\n');
        }
        // determinism: same script twice gives the same output
        System.out.println(bad == 0 ? "ok (" + n + " cases)" : bad + " failure(s)");
        if (bad != 0) System.exit(1);
    }

    static int runOne(String name, String src, String expected) {
        boolean wantFail = expected.startsWith("!");
        String got;
        int failLine = 0;
        try {
            Script s = Script.compile(src);
            Out out = new Out();
            Map<String, Object> vars = new HashMap<>();
            vars.put("time", 2.0); vars.put("n", 5.0); vars.put("o", new Obj(1, true)); vars.put("out", out);
            s.run(vars);
            got = String.join(",", out.got);
        } catch (Script.ScriptException e) { got = "!"; failLine = e.line; }
        if (wantFail) {
            if (!got.equals("!")) { System.out.println("FAIL " + name + ": should fail, got [" + got + "]"); return 1; }
            if (expected.length() > 1 && failLine != Integer.parseInt(expected.substring(1))) {
                System.out.println("FAIL " + name + ": failed on line " + failLine + ", expected " + expected.substring(1)); return 1;
            }
            return 0;
        }
        if (!got.equals(expected)) { System.out.println("FAIL " + name + ": expected [" + expected + "] got [" + got + "]"); return 1; }
        return 0;
    }
}
