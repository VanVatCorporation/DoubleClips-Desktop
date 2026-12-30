package com.vanvatcorporation.doubleclips;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Advanced editing, script language v3 (experimental): statements around the formula expressions of {@link Expression}.
 * Python-flavoured, not Python: indentation blocks, if / elif / else, while, for (or foreach) name in range(...) / list / text / enum,
 * break, continue, switch / case / default, name = value, name: type = value, object.property = value, list[i] = value, calls, pass,
 * def with default values and types, class with fields and methods (no inheritance), enum, # comments. No import, files or network.
 *
 * What a script can reach is only what the editor hands to run() (names -> numbers, text, booleans and {@link Expression.Host} objects).
 * Everything shares one step budget, loops and calls have their own caps, so a script always ends. def, class and enum are known in the
 * whole script, also above the line they stand on. The same source gives the same result on every platform (Script.swift on iOS).
 */
public final class Script {
    public static final int MAX_SOURCE = 20_000;
    public static final int MAX_LINES = 500;
    public static final int MAX_NEST = 8;
    public static final int MAX_STEPS = 50_000;
    public static final int MAX_WRITES = 1_000;
    public static final int MAX_LOOP = 1_000;
    public static final int MAX_CALLS = 32;    // functions inside functions
    static final int MAX_DEPTH = 600;          // nested blocks and expressions over all running functions (protects the stack)

    public static final class ScriptException extends Exception {
        public final int line;   // 1-based, 0 when not known
        public final String detail;
        public ScriptException(String detail, int line) {
            super(line > 0 ? "Line " + line + ": " + detail : detail);
            this.line = line;
            this.detail = detail;
        }
    }

    // ---- statements ---------------------------------------------------------------------------------------------

    /** What a statement tells the block around it. */
    private static final int NEXT = 0, BREAK = 1, CONTINUE = 2, RETURN = 3;

    private abstract static class Stmt {
        final int line;
        Stmt(int line) { this.line = line; }
        abstract int run(Run r) throws ScriptException;
    }

    /** pass, break, continue. */
    private static final class Signal extends Stmt {
        final int signal;
        Signal(int signal, int line) { super(line); this.signal = signal; }
        int run(Run r) throws ScriptException { r.step(line); return signal; }
    }

    private static final class Return extends Stmt {
        final Expression value;   // null for a bare return
        Return(Expression value, int line) { super(line); this.value = value; }
        int run(Run r) throws ScriptException {
            r.step(line);
            r.returned = value == null ? null : r.eval(value, line);
            return RETURN;
        }
    }

    private static final class Global extends Stmt {
        final List<String> names;
        Global(List<String> names, int line) { super(line); this.names = names; }
        int run(Run r) throws ScriptException { r.step(line); r.scope.globals.addAll(names); return NEXT; }
    }

    private static final class ExprStmt extends Stmt {
        final Expression e;
        ExprStmt(Expression e, int line) { super(line); this.e = e; }
        int run(Run r) throws ScriptException { r.step(line); r.eval(e, line); return NEXT; }
    }

    private static final class Assign extends Stmt {
        final String local;          // set for "name = ..."
        final String type;           // set for "name: type = ..."
        final Expression receiver;   // set for "receiver.attr = ..." and "receiver[index] = ..."
        final String attr;
        final Expression index;
        final String op;             // "=", "+", "-", "*", "/"
        final Expression value;
        Assign(String local, String type, Expression receiver, String attr, Expression index, String op, Expression value, int line) {
            super(line); this.local = local; this.type = type; this.receiver = receiver; this.attr = attr; this.index = index; this.op = op; this.value = value;
        }
        int run(Run r) throws ScriptException {
            r.step(line);
            if (local != null) {
                Object v = r.eval(value, line);
                if (!op.equals("=")) v = combine(op, r.current(local, line), v, line);
                if (type != null) r.declare(local, type, line);
                r.setLocal(local, v, line);
                return NEXT;
            }
            Object target = r.eval(receiver, line);
            try {
                if (index != null) {
                    if (!(target instanceof Expression.ListValue)) throw new ScriptException("Cannot set [ ] on " + Expression.typeName(target) + ".", line);
                    Object i = r.eval(index, line), v = r.eval(value, line);
                    if (!op.equals("=")) v = combine(op, Expression.index(target, i, -1), v, line);
                    ((Expression.ListValue) target).put(i, v);
                    return NEXT;
                }
                if (!(target instanceof Expression.Host)) throw new ScriptException("Cannot set ." + attr + " on " + Expression.typeName(target) + ".", line);
                Expression.Host h = (Expression.Host) target;
                Object v = r.eval(value, line);
                if (!op.equals("=")) v = combine(op, h.get(attr), v, line);
                if (!(h instanceof Instance)) r.write(line);   // the cap is on changes to the project's objects, not to the script's own
                h.set(attr, v);
            } catch (Expression.ExprException e) { throw new ScriptException(e.detail, line); }
            return NEXT;
        }
    }

    private static final class If extends Stmt {
        final List<Expression> tests = new ArrayList<>();
        final List<List<Stmt>> blocks = new ArrayList<>();
        List<Stmt> otherwise;
        If(int line) { super(line); }
        int run(Run r) throws ScriptException {
            r.step(line);
            for (int i = 0; i < tests.size(); i++) {
                if (Expression.truthy(r.eval(tests.get(i), line))) return r.runAll(blocks.get(i));
            }
            return otherwise != null ? r.runAll(otherwise) : NEXT;
        }
    }

    /** switch value: with case a, b: blocks and an optional default:. The first case that is equal runs, and only that one. */
    private static final class Switch extends Stmt {
        final Expression value;
        final List<List<Expression>> cases = new ArrayList<>();
        final List<Integer> lines = new ArrayList<>();
        final List<List<Stmt>> blocks = new ArrayList<>();
        List<Stmt> otherwise;
        Switch(Expression value, int line) { super(line); this.value = value; }
        int run(Run r) throws ScriptException {
            r.step(line);
            Object v = r.eval(value, line);
            for (int i = 0; i < cases.size(); i++)
                for (Expression e : cases.get(i))
                    if (Expression.equal(v, r.eval(e, lines.get(i)))) return r.runAll(blocks.get(i));
            return otherwise != null ? r.runAll(otherwise) : NEXT;
        }
    }

    private static final class While extends Stmt {
        final Expression test;
        final List<Stmt> body;
        While(Expression test, List<Stmt> body, int line) { super(line); this.test = test; this.body = body; }
        int run(Run r) throws ScriptException {
            r.step(line);
            for (int n = 0; Expression.truthy(r.eval(test, line)); n++) {
                if (n >= MAX_LOOP) throw tooLong(line);
                int s = r.runAll(body);
                if (s == BREAK) break;
                if (s == RETURN) return s;
            }
            return NEXT;
        }
    }

    private static ScriptException tooLong(int line) { return new ScriptException("A loop may repeat at most " + MAX_LOOP + " times.", line); }

    private static final class For extends Stmt {
        final String var;
        final Expression from, to;   // range(to) or range(from, to); from may be null
        final Expression over;       // or anything that can be looped over
        final List<Stmt> body;
        For(String var, Expression from, Expression to, Expression over, List<Stmt> body, int line) {
            super(line); this.var = var; this.from = from; this.to = to; this.over = over; this.body = body;
        }
        int run(Run r) throws ScriptException {
            r.step(line);
            if (over != null) {
                for (Object v : items(r.eval(over, line))) {
                    r.setLocal(var, v, line);
                    int s = r.runAll(body);
                    if (s == BREAK) break;
                    if (s == RETURN) return s;
                }
                return NEXT;
            }
            long a = from == null ? 0 : whole(r.eval(from, line), line), b = whole(r.eval(to, line), line);
            if (b - a > MAX_LOOP) throw tooLong(line);
            for (long i = a; i < b; i++) {
                r.setLocal(var, (double) i, line);
                int s = r.runAll(body);
                if (s == BREAK) break;
                if (s == RETURN) return s;
            }
            return NEXT;
        }
        /** A copy, so the loop is not disturbed when its body changes the list. */
        private List<Object> items(Object v) throws ScriptException {
            List<Object> out;
            if (v instanceof Expression.Items) {
                List<Object> l = ((Expression.Items) v).items();
                if (l.size() > MAX_LOOP) throw tooLong(line);
                out = new ArrayList<>(l);
            } else if (v instanceof String) {
                out = new ArrayList<>();
                int[] cps = ((String) v).codePoints().toArray();
                for (int k = 0; k < cps.length; k++) out.add(new String(cps, k, 1));
                if (out.size() > MAX_LOOP) throw tooLong(line);
            } else throw new ScriptException("Cannot loop over " + Expression.typeName(v) + "; use range(...) or a list.", line);
            return out;
        }
    }

    private static long whole(Object v, int line) throws ScriptException {
        if (v instanceof Boolean) return ((Boolean) v) ? 1 : 0;
        if (!(v instanceof Double)) throw new ScriptException("range() needs numbers.", line);
        double d = (Double) v;
        if (Double.isNaN(d) || Math.abs(d) > 1e9) throw new ScriptException("range() value is out of range.", line);
        return (long) Math.floor(d);
    }

    private static Object combine(String op, Object l, Object r, int line) throws ScriptException {
        try { return Expression.binary(op, l, r, -1); }
        catch (Expression.ExprException e) { throw new ScriptException(e.detail, line); }
    }

    // ---- types --------------------------------------------------------------------------------------------------

    /** The types a script can name besides its own classes and enums. clip, track, timeline and trigger are the editor's objects. */
    private static final Set<String> TYPES = new HashSet<>(Arrays.asList("any", "number", "float", "int", "text", "str", "bool", "list", "object", "None",
            "clip", "track", "timeline", "trigger"));

    /** Nothing is converted: a value fits or it does not. None fits objects and lists, not numbers, text or booleans. */
    private static boolean fits(String type, Object v) {
        switch (type) {
            case "any": return true;
            case "number": case "float": return v instanceof Double;
            case "int": return v instanceof Double && (Double) v == Math.rint((Double) v) && !Double.isInfinite((Double) v);
            case "text": case "str": return v instanceof String;
            case "bool": return v instanceof Boolean;
            case "None": return v == null;
            case "object": return v == null || v instanceof Expression.Host;
            default: return v == null || (v instanceof Expression.Host && ((Expression.Host) v).hostType().equals(type));
        }
    }

    private static String mismatch(String what, String type, Object v) {
        String t;
        switch (type) {
            case "number": case "float": t = "a number"; break;
            case "int": t = "a whole number"; break;
            case "text": case "str": t = "text"; break;
            case "bool": t = "True or False"; break;
            case "list": t = "a list"; break;
            case "object": t = "an object"; break;
            default: t = type;
        }
        return what + " must be " + t + ", not " + (type.equals("int") && v instanceof Double ? Expression.str(v) : Expression.typeName(v)) + ".";
    }

    // ---- def, class, enum ---------------------------------------------------------------------------------------

    private static final class Param {
        final String name, type;        // type may be null
        final Expression otherwise;     // the default, may be null
        Param(String name, String type, Expression otherwise) { this.name = name; this.type = type; this.otherwise = otherwise; }
    }

    private abstract static class Def {
        final String name;
        final int line;
        int weight;   // how much of MAX_DEPTH one call takes
        Def(String name, int line) { this.name = name; this.line = line; }
    }

    private static final class FuncDef extends Def {
        final List<Param> params = new ArrayList<>();
        int required;
        String returns;   // may be null
        List<Stmt> body;
        FuncDef(String name, int line) { super(name, line); }
    }

    private static final class Field {
        final String name, type;
        final Expression value;
        final int line;
        Field(String name, String type, Expression value, int line) { this.name = name; this.type = type; this.value = value; this.line = line; }
    }

    private static final class ClassDef extends Def {
        final Map<String, Field> fields = new LinkedHashMap<>();
        final Map<String, FuncDef> methods = new HashMap<>();
        ClassDef(String name, int line) { super(name, line); }
    }

    private static final class EnumDef extends Def {
        final List<Field> members = new ArrayList<>();   // value null: one more than the one before
        EnumDef(String name, int line) { super(name, line); }
    }

    private static Expression.ExprException err(String m) { return new Expression.ExprException(m, -1); }

    /** A def or class as a value: can be called, stored and handed on. */
    private static final class Function implements Expression.Callable {
        final Run run;
        final Def def;
        Function(Run run, Def def) { this.run = run; this.def = def; }
        public String hostType() { return def instanceof ClassDef ? "class" : "function"; }
        public Object get(String n) throws Expression.ExprException { throw err("'" + def.name + "' is a " + hostType() + " and has no property '" + n + "'."); }
        public void set(String n, Object v) throws Expression.ExprException { throw err("'" + def.name + "' is a " + hostType() + " and cannot be changed."); }
        public Object call(String n, Object[] a) throws Expression.ExprException { throw err("'" + def.name + "' is a " + hostType() + " and has no method '" + n + "'."); }
        public Object invoke(Object[] a) throws Expression.ExprException {
            return def instanceof ClassDef ? run.construct((ClassDef) def, a) : run.invoke((FuncDef) def, null, a);
        }
    }

    private static final class Instance implements Expression.Host {
        final Run run;
        final ClassDef def;
        final Map<String, Object> values = new HashMap<>();
        boolean constructing;
        Instance(Run run, ClassDef def) { this.run = run; this.def = def; }
        public String hostType() { return def.name; }
        public Object get(String n) throws Expression.ExprException {
            if (values.containsKey(n)) return values.get(n);
            throw err(def.methods.containsKey(n) ? "'" + n + "' is a method; call it with ()." : def.name + " has no field '" + n + "'.");
        }
        public void set(String n, Object v) throws Expression.ExprException {
            if (def.methods.containsKey(n)) throw err("'" + n + "' is a method and cannot be changed.");
            if (!values.containsKey(n) && !constructing) throw err(def.name + " has no field '" + n + "'; list it in the class or set it in __init__.");
            Field f = def.fields.get(n);
            if (f != null && f.type != null && !fits(f.type, v)) throw err(mismatch("'" + n + "'", f.type, v));
            values.put(n, v);
        }
        public Object call(String n, Object[] a) throws Expression.ExprException {
            FuncDef m = def.methods.get(n);
            if (m == null) throw err(def.name + " has no method '" + n + "'.");
            return run.invoke(m, this, a);
        }
    }

    private static final class EnumMember implements Expression.Named {
        final String type, name;
        final Object value;
        EnumMember(String type, String name, Object value) { this.type = type; this.name = name; this.value = value; }
        public String hostType() { return type; }
        public String text() { return type + "." + name; }
        public Object get(String n) throws Expression.ExprException {
            if (n.equals("name")) return name;
            if (n.equals("value")) return value;
            throw err(text() + " has only .name and .value.");
        }
        public void set(String n, Object v) throws Expression.ExprException { throw err("An enum cannot be changed."); }
        public Object call(String n, Object[] a) throws Expression.ExprException { throw err(text() + " has no method '" + n + "'."); }
    }

    private static final class EnumValue implements Expression.Items {
        final EnumDef def;
        final List<Object> members = new ArrayList<>();
        EnumValue(EnumDef def) { this.def = def; }
        public List<Object> items() { return members; }
        public String hostType() { return "enum"; }
        public Object get(String n) throws Expression.ExprException {
            for (Object m : members) if (((EnumMember) m).name.equals(n)) return m;
            throw err(def.name + " has no value '" + n + "'.");
        }
        public void set(String n, Object v) throws Expression.ExprException { throw err("An enum cannot be changed."); }
        public Object call(String n, Object[] a) throws Expression.ExprException { throw err(def.name + " has no method '" + n + "'."); }
    }

    // ---- running ------------------------------------------------------------------------------------------------

    /** The names of the script, or of one running function (which also sees the script's). */
    private static final class Scope extends HashMap<String, Object> {
        final Scope root;   // null for the script itself
        final Map<String, String> types = new HashMap<>();
        final Set<String> globals = new HashSet<>();
        Scope(Scope root) { this.root = root; }
        boolean own(String n) { return super.containsKey(n); }
        @Override public boolean containsKey(Object n) { return super.containsKey(n) || (root != null && root.containsKey(n)); }
        @Override public Object get(Object n) { return root == null || super.containsKey(n) ? super.get(n) : root.get(n); }
    }

    private static final class Run {
        final Scope root = new Scope(null);
        Scope scope = root;
        final Set<String> readOnly;
        final Expression.Budget budget = new Expression.Budget(MAX_STEPS);
        int writes, calls, depth;
        Object returned;

        Run(Map<String, ?> vars, List<Def> defs, int weight) throws ScriptException {
            for (Map.Entry<String, ?> e : vars.entrySet()) root.put(e.getKey(), e.getValue());
            depth = weight;
            for (Def d : defs) {
                if (vars.containsKey(d.name)) throw new ScriptException("'" + d.name + "' is already a name of the editor.", d.line);
                root.put(d.name, d instanceof EnumDef ? new EnumValue((EnumDef) d) : new Function(this, d));
            }
            readOnly = new HashSet<>(root.keySet());
            for (Def d : defs) if (d instanceof EnumDef) fill((EnumValue) root.get(d.name));
        }

        private void fill(EnumValue e) throws ScriptException {
            Object last = -1.0;
            for (Field m : e.def.members) {
                step(m.line);
                if (m.value != null) last = eval(m.value, m.line);
                else if (last instanceof Double) last = (Double) last + 1;
                else throw new ScriptException("Give '" + m.name + "' a value: the one before it is not a number.", m.line);
                e.members.add(new EnumMember(e.def.name, m.name, last));
            }
        }

        void step(int line) throws ScriptException {
            if (++budget.used > budget.max) throw new ScriptException("The script is too long to run.", line);
        }
        void write(int line) throws ScriptException {
            if (++writes > MAX_WRITES) throw new ScriptException("A script may change at most " + MAX_WRITES + " values per run.", line);
        }
        Object eval(Expression e, int line) throws ScriptException {
            try { return e.eval(scope, budget); }
            catch (Expression.ExprException ex) { throw ex.line > 0 ? new ScriptException(ex.detail, ex.line) : new ScriptException(ex.getMessage(), line); }
        }

        private Scope home(String name) { return scope.globals.contains(name) ? root : scope; }

        /** The value "name += ..." starts from. */
        Object current(String name, int line) throws ScriptException {
            Scope s = home(name);
            if (s.own(name)) return s.get(name);
            if (s.containsKey(name) && !readOnly.contains(name))
                throw new ScriptException("'" + name + "' belongs to the script, not to this function; write 'global " + name + "' first.", line);
            if (!s.containsKey(name)) throw new ScriptException("Unknown name '" + name + "'.", line);
            return s.get(name);
        }

        void declare(String name, String type, int line) throws ScriptException { home(name).types.put(name, type); }

        void setLocal(String name, Object v, int line) throws ScriptException {
            Scope s = home(name);
            if (readOnly.contains(name) && (s == root || !s.own(name))) throw new ScriptException("'" + name + "' is read-only.", line);
            String type = s.types.get(name);
            if (type != null && !fits(type, v)) throw new ScriptException(mismatch("'" + name + "'", type, v), line);
            s.put(name, v);
        }

        int runAll(List<Stmt> block) throws ScriptException {
            for (Stmt s : block) { int signal = s.run(this); if (signal != NEXT) return signal; }
            return NEXT;
        }

        private void enter(Def d) throws Expression.ExprException {
            if (calls >= MAX_CALLS || depth + d.weight > MAX_DEPTH) throw err("Too many functions inside each other (at most " + MAX_CALLS + ").");
            calls++;
            depth += d.weight;
        }
        private void leave(Def d) { calls--; depth -= d.weight; }

        Object invoke(FuncDef f, Instance self, Object[] args) throws Expression.ExprException {
            int skip = self == null ? 0 : 1, max = f.params.size() - skip, min = f.required - skip;
            if (args.length < min || args.length > max)
                throw err(f.name + "() takes " + (max == 0 ? "no arguments" : (min == max ? String.valueOf(min) : min + " to " + max) + " argument" + (max == 1 ? "" : "s")) + ".");
            enter(f);
            Scope saved = scope;
            try {
                Scope local = new Scope(root);
                scope = root;   // defaults see the script's names, not the caller's
                for (int i = 0; i < f.params.size(); i++) {
                    Param p = f.params.get(i);
                    Object v = i < skip ? self : i - skip < args.length ? args[i - skip] : eval(p.otherwise, f.line);
                    if (p.type != null) {
                        if (!fits(p.type, v)) throw err(mismatch("'" + p.name + "' of " + f.name + "()", p.type, v));
                        local.types.put(p.name, p.type);
                    }
                    local.put(p.name, v);
                }
                scope = local;
                Object v = null;
                if (runAll(f.body) == RETURN) { v = returned; returned = null; }
                if (f.returns != null && !fits(f.returns, v)) throw new ScriptException(mismatch("The result of " + f.name + "()", f.returns, v), f.line);
                return v;
            } catch (ScriptException e) {
                throw new Expression.ExprException(e.detail, -1, e.line);
            } finally { scope = saved; leave(f); }
        }

        Object construct(ClassDef c, Object[] args) throws Expression.ExprException {
            enter(c);
            Scope saved = scope;
            try {
                Instance o = new Instance(this, c);
                scope = root;
                for (Field f : c.fields.values()) {
                    step(f.line);
                    Object v = eval(f.value, f.line);
                    if (f.type != null && !fits(f.type, v)) throw new ScriptException(mismatch("'" + f.name + "'", f.type, v), f.line);
                    o.values.put(f.name, v);
                }
                FuncDef init = c.methods.get("__init__");
                if (init == null) {
                    if (args.length > 0) throw err(c.name + "() takes no arguments; add an __init__ to the class.");
                    return o;
                }
                o.constructing = true;
                invoke(init, o, args);
                o.constructing = false;
                return o;
            } catch (ScriptException e) {
                throw new Expression.ExprException(e.detail, -1, e.line);
            } finally { scope = saved; leave(c); }
        }
    }

    private final List<Stmt> program;
    private final List<Def> defs;
    private final List<Expression> expressions;
    private final Set<String> locals;
    private final int weight;

    private Script(List<Stmt> program, Compiler c) {
        this.program = program; this.defs = c.defs; this.expressions = c.exprs; this.locals = c.locals; this.weight = c.weight;
    }

    /** Runs the script. vars: Double / String / Boolean / null / Expression.Host values (names are read-only inside the script). Returns the steps it took. */
    public int run(Map<String, ?> vars) throws ScriptException {
        Run r = new Run(vars, defs, weight);
        r.runAll(program);
        return r.budget.used;
    }

    /** Names the script reads that are neither in `allowed` nor assigned by the script itself (for "unknown name" warnings before running). */
    public List<String> unknownNames(Set<String> allowed) {
        List<String> out = new ArrayList<>();
        for (Expression e : expressions)
            for (String n : e.names())
                if (!allowed.contains(n) && !locals.contains(n) && !out.contains(n)) out.add(n);
        return out;
    }

    // ---- compiling ----------------------------------------------------------------------------------------------

    private static final class Line {
        final int no, indent;
        final String text;
        Line(int no, int indent, String text) { this.no = no; this.indent = indent; this.text = text; }
    }

    public static Script compile(String source) throws ScriptException {
        if (source == null || source.trim().isEmpty()) throw new ScriptException("The script is empty.", 0);
        if (source.length() > MAX_SOURCE) throw new ScriptException("The script is longer than " + MAX_SOURCE + " characters.", 0);
        String[] raw = source.replace("\r\n", "\n").replace('\r', '\n').split("\n", -1);
        if (raw.length > MAX_LINES) throw new ScriptException("The script has more than " + MAX_LINES + " lines.", 0);
        List<Line> lines = new ArrayList<>();
        for (int i = 0; i < raw.length; i++) {
            String t = stripComment(raw[i]);
            if (t.trim().isEmpty()) continue;
            int ind = 0;
            while (ind < t.length() && t.charAt(ind) == ' ') ind++;
            if (ind < t.length() && t.charAt(ind) == '\t') throw new ScriptException("Indent with spaces, not tabs.", i + 1);
            lines.add(new Line(i + 1, ind, t.trim()));
        }
        if (lines.isEmpty()) throw new ScriptException("The script is empty.", 0);
        Compiler c = new Compiler(lines);
        if (lines.get(0).indent != 0) throw new ScriptException("The first line must not be indented.", lines.get(0).no);
        List<Stmt> prog = c.block(0, 0);
        if (c.i < lines.size()) throw new ScriptException("Unexpected indentation.", lines.get(c.i).no);
        c.finish();
        return new Script(prog, c);
    }

    private static String stripComment(String s) {
        char q = 0;
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (q != 0) { if (c == '\\') i++; else if (c == q) q = 0; }
            else if (c == '"' || c == '\'') q = c;
            else if (c == '#') return s.substring(0, i);
        }
        return s;
    }

    private static final class Compiler {
        final List<Line> lines;
        final List<Expression> exprs = new ArrayList<>();
        final List<Integer> exprLines = new ArrayList<>();
        final Set<String> locals = new HashSet<>();
        final List<Def> defs = new ArrayList<>();
        final Map<String, Integer> usedTypes = new LinkedHashMap<>();
        int i;
        int weight, level;        // of the function being compiled (or the script): deepest nesting so far, blocks around this line
        int loops;                // loops around this line, inside the same function
        boolean inFunction;
        Compiler(List<Line> lines) { this.lines = lines; }

        Expression expr(String text, int line) throws ScriptException {
            try {
                Expression e = Expression.compile(text, true);
                exprs.add(e);
                exprLines.add(line);
                weight = Math.max(weight, 2 * level + e.height);
                return e;
            } catch (Expression.ExprException ex) { throw new ScriptException(ex.getMessage(), line); }
        }

        /** What can only be checked once every def, class and enum is known. */
        void finish() throws ScriptException {
            for (int k = 0; k < exprs.size(); k++)
                for (String n : exprs.get(k).calls())
                    if (!locals.contains(n)) throw new ScriptException("Unknown function '" + n + "'.", exprLines.get(k));
            for (Map.Entry<String, Integer> t : usedTypes.entrySet()) {
                boolean known = TYPES.contains(t.getKey());
                for (Def d : defs) if (!(d instanceof FuncDef) && d.name.equals(t.getKey())) known = true;
                if (!known) throw new ScriptException("Unknown type '" + t.getKey() + "'.", t.getValue());
            }
        }

        List<Stmt> block(int indent, int depth) throws ScriptException {
            if (depth > MAX_NEST) throw new ScriptException("Blocks are nested too deeply (at most " + MAX_NEST + ").", lines.get(Math.min(i, lines.size() - 1)).no);
            int outer = level;
            level = depth;
            List<Stmt> out = new ArrayList<>();
            while (i < lines.size() && lines.get(i).indent == indent) { Stmt s = statement(indent, depth); if (s != null) out.add(s); }
            if (i < lines.size() && lines.get(i).indent > indent) throw new ScriptException("Unexpected indentation.", lines.get(i).no);
            level = outer;
            return out;
        }

        /** Moves to the block under `head` and returns its indentation. */
        int inside(Line head, int indent) throws ScriptException {
            if (i >= lines.size() || lines.get(i).indent <= indent) throw new ScriptException("Expected an indented block after '" + head.text + "'.", head.no);
            return lines.get(i).indent;
        }

        List<Stmt> body(Line head, int indent, int depth) throws ScriptException {
            return block(inside(head, indent), depth + 1);
        }

        List<Stmt> loopBody(Line head, int indent, int depth) throws ScriptException {
            loops++;
            List<Stmt> b = body(head, indent, depth);
            loops--;
            return b;
        }

        /** The next line of a class, enum or switch, or null at its end. */
        Line item(int indent) throws ScriptException {
            if (i >= lines.size() || lines.get(i).indent < indent) return null;
            if (lines.get(i).indent > indent) throw new ScriptException("Unexpected indentation.", lines.get(i).no);
            return lines.get(i++);
        }

        String name(String s, int line) throws ScriptException {
            if (!ident(s)) throw new ScriptException("'" + s + "' is not a valid name.", line);
            return s;
        }

        String type(String s, int line) throws ScriptException {
            if (!s.equals("None") && !plain(s)) throw new ScriptException("'" + s + "' is not a valid type.", line);
            if (!usedTypes.containsKey(s)) usedTypes.put(s, line);
            return s;
        }

        <T extends Def> T define(T d) throws ScriptException {
            name(d.name, d.line);
            if (Expression.KNOWN.contains(d.name) || d.name.equals("range")) throw new ScriptException("'" + d.name + "' is already a built-in function.", d.line);
            if (!(d instanceof FuncDef) && TYPES.contains(d.name)) throw new ScriptException("'" + d.name + "' is already a type.", d.line);
            for (Def o : defs) if (o.name.equals(d.name)) throw new ScriptException("'" + d.name + "' is defined twice.", d.line);
            defs.add(d);
            locals.add(d.name);
            return d;
        }

        /** def name(a, b: number, c = 1) -> number: */
        FuncDef function(Line l, int indent, int depth, boolean method) throws ScriptException {
            String h = header(l.text, "def", l);
            int open = h.indexOf('('), close = open < 0 ? -1 : closing(h, open);
            if (close < 0) throw new ScriptException("Write: def name(a, b):", l.no);
            FuncDef f = new FuncDef(h.substring(0, open).trim(), l.no);
            if (method) name(f.name, l.no); else define(f);
            int outerWeight = weight, outerLoops = loops;
            weight = 0; loops = 0; inFunction = true;
            String after = h.substring(close + 1).trim(), inner = h.substring(open + 1, close).trim();
            if (!after.isEmpty()) {
                if (!after.startsWith("->")) throw new ScriptException("Unexpected '" + after + "' after ')'.", l.no);
                f.returns = type(after.substring(2).trim(), l.no);
            }
            Set<String> seen = new HashSet<>();
            if (!inner.isEmpty()) for (String part : splitTop(inner)) {
                int eq = assignAt(part), colon = topColon(eq < 0 ? part : part.substring(0, eq));
                String left = eq < 0 ? part : part.substring(0, eq);
                String n = name((colon < 0 ? left : left.substring(0, colon)).trim(), l.no);
                String t = colon < 0 ? null : type(left.substring(colon + 1).trim(), l.no);
                if (eq >= 0 && part.substring(eq + 1).trim().isEmpty()) throw new ScriptException("Nothing after '='.", l.no);
                Expression d = eq < 0 ? null : expr(part.substring(eq + 1).trim(), l.no);
                if (!seen.add(n)) throw new ScriptException("'" + n + "' is there twice.", l.no);
                if (d == null && f.required < f.params.size()) throw new ScriptException("'" + n + "' needs a default too, because the one before it has one.", l.no);
                if (d == null) f.required++;
                locals.add(n);
                f.params.add(new Param(n, t, d));
            }
            if (method) {
                Param self = f.params.isEmpty() ? null : f.params.get(0);
                if (self == null || !self.name.equals("self") || self.type != null || self.otherwise != null)
                    throw new ScriptException("The first name in the brackets of a method must be self.", l.no);
            }
            f.body = body(l, indent, depth);
            f.weight = weight;
            weight = outerWeight; loops = outerLoops; inFunction = false;
            return f;
        }

        void classDef(Line l, int indent, int depth) throws ScriptException {
            String h = header(l.text, "class", l);
            if (h.endsWith("()")) h = h.substring(0, h.length() - 2).trim();
            if (h.indexOf('(') >= 0) throw new ScriptException("A class cannot be based on another one here.", l.no);
            ClassDef c = define(new ClassDef(h, l.no));
            int outerWeight = weight, in = inside(l, indent);
            weight = 0;
            for (Line m; (m = item(in)) != null; ) {
                if (m.text.equals("pass")) continue;
                if (word(m.text, "def")) {
                    FuncDef f = function(m, in, depth + 1, true);
                    if (c.methods.containsKey(f.name) || c.fields.containsKey(f.name)) throw new ScriptException("'" + f.name + "' is defined twice.", m.no);
                    c.methods.put(f.name, f);
                    continue;
                }
                int eq = assignAt(m.text);
                if (eq < 0) throw new ScriptException("A class holds fields (name = value) and methods (def).", m.no);
                String left = m.text.substring(0, eq);
                int colon = topColon(left);
                String n = (colon < 0 ? left : left.substring(0, colon)).trim();
                if (!plain(n)) throw new ScriptException("'" + n + "' is not a valid name.", m.no);
                if (c.methods.containsKey(n) || c.fields.containsKey(n)) throw new ScriptException("'" + n + "' is defined twice.", m.no);
                String v = m.text.substring(eq + 1).trim();
                if (v.isEmpty()) throw new ScriptException("Nothing after '='.", m.no);
                c.fields.put(n, new Field(n, colon < 0 ? null : type(left.substring(colon + 1).trim(), m.no), expr(v, m.no), m.no));
            }
            c.weight = weight;
            weight = outerWeight;
        }

        void enumDef(Line l, int indent) throws ScriptException {
            EnumDef e = define(new EnumDef(header(l.text, "enum", l), l.no));
            int in = inside(l, indent);
            for (Line m; (m = item(in)) != null; ) {
                int eq = assignAt(m.text);
                String n = (eq < 0 ? m.text : m.text.substring(0, eq)).trim();
                if (!plain(n)) throw new ScriptException("'" + n + "' is not a valid name.", m.no);
                for (Field o : e.members) if (o.name.equals(n)) throw new ScriptException("'" + n + "' is defined twice.", m.no);
                String v = eq < 0 ? null : m.text.substring(eq + 1).trim();
                if (v != null && v.isEmpty()) throw new ScriptException("Nothing after '='.", m.no);
                e.members.add(new Field(n, null, v == null ? null : expr(v, m.no), m.no));
            }
        }

        Stmt switchCase(Line l, int indent, int depth) throws ScriptException {
            Switch s = new Switch(expr(header(l.text, "switch", l), l.no), l.no);
            int in = inside(l, indent);
            for (Line c; (c = item(in)) != null; ) {
                if (c.text.equals("default:")) {
                    if (s.otherwise != null) throw new ScriptException("A switch has only one 'default'.", c.no);
                    s.otherwise = body(c, in, depth + 1);
                } else if (word(c.text, "case")) {
                    List<Expression> values = new ArrayList<>();
                    for (String v : splitTop(header(c.text, "case", c))) values.add(expr(v, c.no));
                    s.cases.add(values);
                    s.lines.add(c.no);
                    s.blocks.add(body(c, in, depth + 1));
                } else throw new ScriptException("A switch holds only 'case value:' and 'default:'.", c.no);
            }
            return s;
        }

        /** null for def, class and enum, which are kept in defs. */
        Stmt statement(int indent, int depth) throws ScriptException {
            Line l = lines.get(i++);
            String t = l.text;
            if (word(t, "if")) {
                If st = new If(l.no);
                st.tests.add(expr(header(t, "if", l), l.no));
                st.blocks.add(body(l, indent, depth));
                while (i < lines.size() && lines.get(i).indent == indent && word(lines.get(i).text, "elif")) {
                    Line e = lines.get(i++);
                    st.tests.add(expr(header(e.text, "elif", e), e.no));
                    st.blocks.add(body(e, indent, depth));
                }
                if (i < lines.size() && lines.get(i).indent == indent && lines.get(i).text.equals("else:")) {
                    Line e = lines.get(i++);
                    st.otherwise = body(e, indent, depth);
                }
                return st;
            }
            if (word(t, "elif") || t.equals("else:")) throw new ScriptException("'" + (t.startsWith("elif") ? "elif" : "else") + "' without a matching 'if'.", l.no);
            if (word(t, "case") || t.equals("default:")) throw new ScriptException("'" + (t.startsWith("case") ? "case" : "default") + "' outside a 'switch'.", l.no);
            if (word(t, "switch")) return switchCase(l, indent, depth);
            if (word(t, "while")) {
                Expression test = expr(header(t, "while", l), l.no);
                return new While(test, loopBody(l, indent, depth), l.no);
            }
            if (word(t, "for") || word(t, "foreach")) {
                String h = header(t, word(t, "for") ? "for" : "foreach", l);
                int in = h.indexOf(" in ");
                if (in < 0) throw new ScriptException("Write: for name in range(...):", l.no);
                String var = name(h.substring(0, in).trim(), l.no), rng = h.substring(in + 4).trim();
                Expression from = null, to = null, over = null;
                if (rng.startsWith("range(") && closing(rng, 5) == rng.length() - 1) {
                    List<String> args = splitTop(rng.substring(6, rng.length() - 1));
                    if (args.size() < 1 || args.size() > 2) throw new ScriptException("range() takes 1 or 2 numbers.", l.no);
                    from = args.size() == 2 ? expr(args.get(0), l.no) : null;
                    to = expr(args.get(args.size() - 1), l.no);
                } else over = expr(rng, l.no);
                locals.add(var);
                return new For(var, from, to, over, loopBody(l, indent, depth), l.no);
            }
            if (word(t, "def") || word(t, "class") || word(t, "enum")) {
                if (depth > 0) throw new ScriptException("'" + t.split("[ (:]")[0] + "' only works at the left edge of the script, not inside a block.", l.no);
                if (word(t, "def")) function(l, indent, depth, false);
                else if (word(t, "class")) classDef(l, indent, depth);
                else enumDef(l, indent);
                return null;
            }
            if (t.equals("pass")) return new Signal(NEXT, l.no);
            if (t.equals("break") || t.equals("continue")) {
                if (loops == 0) throw new ScriptException("'" + t + "' outside a loop.", l.no);
                return new Signal(t.equals("break") ? BREAK : CONTINUE, l.no);
            }
            if (t.equals("return") || word(t, "return")) {
                if (!inFunction) throw new ScriptException("'return' outside a function.", l.no);
                String v = t.substring(6).trim();
                return new Return(v.isEmpty() ? null : expr(v, l.no), l.no);
            }
            if (word(t, "global")) {
                if (!inFunction) throw new ScriptException("'global' outside a function.", l.no);
                List<String> names = splitTop(t.substring(6).trim());
                for (String n : names) locals.add(name(n, l.no));
                return new Global(names, l.no);
            }
            for (String w : UNSUPPORTED)
                if (word(t, w)) throw new ScriptException("'" + w + "' is not supported in scripts" + (w.equals("match") ? "; use 'switch'." : "."), l.no);
            int eq = assignAt(t);
            int colon = topColon(eq < 0 ? t : t.substring(0, eq));
            if (colon >= 0 && ident(t.substring(0, colon).trim())) {
                String n = t.substring(0, colon).trim();
                if (eq < 0) throw new ScriptException("Give '" + n + "' a value: " + n + ": type = value", l.no);
                String type = type(t.substring(colon + 1, eq).trim(), l.no), v = t.substring(eq + 1).trim();
                if (v.isEmpty()) throw new ScriptException("Nothing after '='.", l.no);
                locals.add(n);
                return new Assign(n, type, null, null, null, "=", expr(v, l.no), l.no);
            }
            if (eq < 0) return new ExprStmt(expr(t, l.no), l.no);
            String op = "=";
            int lhsEnd = eq;
            if (eq > 0 && "+-*/".indexOf(t.charAt(eq - 1)) >= 0) { op = String.valueOf(t.charAt(eq - 1)); lhsEnd = eq - 1; }
            String lhs = t.substring(0, lhsEnd).trim(), rhs = t.substring(eq + 1).trim();
            if (rhs.isEmpty()) throw new ScriptException("Nothing after '='.", l.no);
            if (ident(lhs)) {
                locals.add(lhs);
                return new Assign(lhs, null, null, null, null, op, expr(rhs, l.no), l.no);
            }
            if (lhs.endsWith("]")) {
                int open = lastTopBracket(lhs);
                if (open <= 0) throw new ScriptException("Cannot assign to '" + lhs + "'.", l.no);
                Expression target = expr(lhs.substring(0, open), l.no);
                return new Assign(null, null, target, null, expr(lhs.substring(open + 1, lhs.length() - 1), l.no), op, expr(rhs, l.no), l.no);
            }
            int dot = lastTopDot(lhs);
            if (dot < 0) throw new ScriptException("Cannot assign to '" + lhs + "'.", l.no);
            String attr = lhs.substring(dot + 1).trim();
            if (!plain(attr)) throw new ScriptException("Cannot assign to '" + lhs + "'.", l.no);
            return new Assign(null, null, expr(lhs.substring(0, dot), l.no), attr, null, op, expr(rhs, l.no), l.no);
        }

        static final List<String> UNSUPPORTED = Arrays.asList("import", "from", "lambda", "try", "with", "match", "del", "raise", "assert", "async", "yield");

        static boolean word(String t, String w) {
            return t.startsWith(w) && t.length() > w.length() && (t.charAt(w.length()) == ' ' || t.charAt(w.length()) == '(' || t.charAt(w.length()) == ':');
        }

        static String header(String t, String kw, Line l) throws ScriptException {
            if (!t.endsWith(":")) throw new ScriptException("'" + kw + "' needs a ':' at the end.", l.no);
            String h = t.substring(kw.length(), t.length() - 1).trim();
            if (h.isEmpty()) throw new ScriptException("Nothing after '" + kw + "'.", l.no);
            return h;
        }

        static final Set<String> RESERVED = new HashSet<>(Arrays.asList("True", "False", "None", "pi", "and", "or", "not", "if", "elif", "else", "for", "foreach",
                "in", "while", "switch", "case", "default", "def", "class", "enum", "break", "continue", "return", "pass", "global"));

        /** A name the script may give to something of its own. */
        static boolean ident(String s) { return plain(s) && !RESERVED.contains(s); }

        /** Letters, digits and _, not starting with a digit (what may stand after a dot). */
        static boolean plain(String s) {
            if (s.isEmpty() || !(Character.isLetter(s.charAt(0)) || s.charAt(0) == '_')) return false;
            for (int k = 1; k < s.length(); k++) if (!(Character.isLetterOrDigit(s.charAt(k)) || s.charAt(k) == '_')) return false;
            return true;
        }

        /** Index of the bracket that closes the one at `open`, or -1. */
        static int closing(String t, int open) {
            char q = 0; int depth = 0;
            for (int k = open; k < t.length(); k++) {
                char c = t.charAt(k);
                if (q != 0) { if (c == '\\') k++; else if (c == q) q = 0; continue; }
                if (c == '"' || c == '\'') q = c;
                else if (c == '(' || c == '[') depth++;
                else if ((c == ')' || c == ']') && --depth == 0) return k;
            }
            return -1;
        }

        /** Index of the first ':' outside text and brackets, or -1. */
        static int topColon(String t) {
            char q = 0; int depth = 0;
            for (int k = 0; k < t.length(); k++) {
                char c = t.charAt(k);
                if (q != 0) { if (c == '\\') k++; else if (c == q) q = 0; continue; }
                if (c == '"' || c == '\'') q = c;
                else if (c == '(' || c == '[') depth++;
                else if (c == ')' || c == ']') depth--;
                else if (c == ':' && depth == 0) return k;
            }
            return -1;
        }

        /** Index of the '[' that the ']' at the end closes, or -1. */
        static int lastTopBracket(String t) {
            char q = 0; int depth = 0, last = -1;
            for (int k = 0; k < t.length(); k++) {
                char c = t.charAt(k);
                if (q != 0) { if (c == '\\') k++; else if (c == q) q = 0; continue; }
                if (c == '"' || c == '\'') q = c;
                else if (c == '(' || c == '[') { if (depth++ == 0 && c == '[') last = k; }
                else if (c == ')' || c == ']') depth--;
            }
            return last;
        }

        /** Index of the assignment '=' (not ==, !=, <=, >=), or -1. Ignores text and brackets. */
        static int assignAt(String t) {
            char q = 0; int depth = 0;
            for (int k = 0; k < t.length(); k++) {
                char c = t.charAt(k);
                if (q != 0) { if (c == '\\') k++; else if (c == q) q = 0; continue; }
                if (c == '"' || c == '\'') q = c;
                else if (c == '(' || c == '[') depth++;
                else if (c == ')' || c == ']') depth--;
                else if (c == '=' && depth == 0) {
                    char prev = k > 0 ? t.charAt(k - 1) : ' ', next = k + 1 < t.length() ? t.charAt(k + 1) : ' ';
                    if (next == '=') { k++; continue; }
                    if (prev == '!' || prev == '<' || prev == '>' ) continue;
                    return k;
                }
            }
            return -1;
        }

        static int lastTopDot(String t) {
            char q = 0; int depth = 0, last = -1;
            for (int k = 0; k < t.length(); k++) {
                char c = t.charAt(k);
                if (q != 0) { if (c == '\\') k++; else if (c == q) q = 0; continue; }
                if (c == '"' || c == '\'') q = c;
                else if (c == '(' || c == '[') depth++;
                else if (c == ')' || c == ']') depth--;
                else if (c == '.' && depth == 0 && !(k > 0 && Character.isDigit(t.charAt(k - 1)) && k + 1 < t.length() && Character.isDigit(t.charAt(k + 1)))) last = k;
            }
            return last;
        }

        static List<String> splitTop(String t) {
            List<String> out = new ArrayList<>();
            char q = 0; int depth = 0, start = 0;
            for (int k = 0; k < t.length(); k++) {
                char c = t.charAt(k);
                if (q != 0) { if (c == '\\') k++; else if (c == q) q = 0; continue; }
                if (c == '"' || c == '\'') q = c;
                else if (c == '(' || c == '[') depth++;
                else if (c == ')' || c == ']') depth--;
                else if (c == ',' && depth == 0) { out.add(t.substring(start, k).trim()); start = k + 1; }
            }
            out.add(t.substring(start).trim());
            return out;
        }
    }
}
