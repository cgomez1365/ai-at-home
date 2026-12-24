package com.brokengear.aiathome;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/** Small strict JSON reader for the recognizer's output. Pure Java. */
public final class Json {
    private Json() {}

    /** Hard cap on input size. */
    public static final int MAX_CHARS = 2_000_000;
    private static final int MAX_DEPTH = 32;

    /** Parses any JSON value; returns null on any error. */
    public static Object parse(String s) {
        if (s == null || s.length() > MAX_CHARS) return null;
        try {
            P p = new P(s);
            p.ws();
            Object v = p.value(0);
            p.ws();
            return p.i == s.length() ? v : null;
        } catch (RuntimeException e) {
            return null;
        }
    }

    @SuppressWarnings("unchecked")
    public static Map<String, Object> obj(String s) {
        Object o = parse(s);
        return o instanceof Map ? (Map<String, Object>) o : null;
    }

    /* ---------------- typed getters (null-safe) ---------------- */

    @SuppressWarnings("unchecked")
    public static Map<String, Object> map(Object o, String k) {
        if (!(o instanceof Map)) return null;
        Object v = ((Map<String, Object>) o).get(k);
        return v instanceof Map ? (Map<String, Object>) v : null;
    }

    @SuppressWarnings("unchecked")
    public static List<Object> list(Object o, String k) {
        if (!(o instanceof Map)) return new ArrayList<>();
        Object v = ((Map<String, Object>) o).get(k);
        return v instanceof List ? (List<Object>) v : new ArrayList<>();
    }

    @SuppressWarnings("unchecked")
    public static String str(Object o, String k) {
        if (!(o instanceof Map)) return null;
        Object v = ((Map<String, Object>) o).get(k);
        return v instanceof String ? (String) v : null;
    }

    public static String str(Object o, String k, String def) {
        String v = str(o, k);
        return v == null ? def : v;
    }

    /** Number or NaN. */
    @SuppressWarnings("unchecked")
    public static double num(Object o, String k) {
        if (!(o instanceof Map)) return Double.NaN;
        Object v = ((Map<String, Object>) o).get(k);
        return v instanceof Number ? ((Number) v).doubleValue() : Double.NaN;   // parsed numbers are Double; built maps may hold Integer/Long
    }

    @SuppressWarnings("unchecked")
    public static boolean bool(Object o, String k) {
        if (!(o instanceof Map)) return false;
        Object v = ((Map<String, Object>) o).get(k);
        return v instanceof Boolean && (Boolean) v;
    }

    /* ---------------- writer ---------------- */

    public static String quote(String s) {
        if (s == null) return "null";
        StringBuilder b = new StringBuilder(s.length() + 8).append('"');
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            switch (c) {
                case '"': b.append("\\\""); break;
                case '\\': b.append("\\\\"); break;
                case '\n': b.append("\\n"); break;
                case '\r': b.append("\\r"); break;
                case '\t': b.append("\\t"); break;
                default:
                    if (c < 0x20 || c == 0x2028 || c == 0x2029) b.append(String.format(Locale.US, "\\u%04x", (int) c));
                    else b.append(c);
            }
        }
        return b.append('"').toString();
    }

    /** Flat object from key/value pairs; null values are skipped. Values: String, Number, Boolean. */
    public static String object(Object... kv) {
        StringBuilder b = new StringBuilder("{");
        boolean first = true;
        for (int i = 0; i + 1 < kv.length; i += 2) {
            Object v = kv[i + 1];
            if (v == null) continue;
            if (!first) b.append(',');
            first = false;
            b.append(quote(String.valueOf(kv[i]))).append(':');
            if (v instanceof String) b.append(quote((String) v));
            else b.append(v);
        }
        return b.append('}').toString();
    }

    /**
     * Any value: Map (String keys), List, String, Number, Boolean or null (written as null, unlike object()).
     * Whole doubles are written without ".0" (the parser gives every number back as a Double).
     */
    public static String write(Object v) {
        StringBuilder b = new StringBuilder();
        write(b, v, 0);
        return b.toString();
    }

    @SuppressWarnings("unchecked")
    private static void write(StringBuilder b, Object v, int depth) {
        if (depth > MAX_DEPTH) throw new IllegalArgumentException("too deep");
        if (v == null) b.append("null");
        else if (v instanceof String) b.append(quote((String) v));
        else if (v instanceof Boolean) b.append(v);
        else if (v instanceof Double || v instanceof Float) {
            double d = ((Number) v).doubleValue();
            if (Double.isNaN(d) || Double.isInfinite(d)) b.append("null");
            else if (d == Math.rint(d) && Math.abs(d) < 9.0e15) b.append((long) d);
            else b.append(d);
        } else if (v instanceof Number) b.append(((Number) v).longValue());
        else if (v instanceof Map) {
            b.append('{');
            boolean first = true;
            for (Map.Entry<String, Object> e : ((Map<String, Object>) v).entrySet()) {
                if (!first) b.append(',');
                first = false;
                b.append(quote(String.valueOf(e.getKey()))).append(':');
                write(b, e.getValue(), depth + 1);
            }
            b.append('}');
        } else if (v instanceof List) {
            b.append('[');
            boolean first = true;
            for (Object o : (List<Object>) v) {
                if (!first) b.append(',');
                first = false;
                write(b, o, depth + 1);
            }
            b.append(']');
        } else b.append(quote(String.valueOf(v)));
    }

    /** Mutable map from key/value pairs (keeps nulls: for write()). */
    public static Map<String, Object> m(Object... kv) {
        Map<String, Object> out = new LinkedHashMap<>();
        for (int i = 0; i + 1 < kv.length; i += 2) out.put(String.valueOf(kv[i]), kv[i + 1]);
        return out;
    }

    /* ---------------- parser ---------------- */

    private static final class P {
        final String s;
        int i = 0;
        P(String s) { this.s = s; }

        char peek() { if (i >= s.length()) throw new IllegalStateException("eof"); return s.charAt(i); }
        char next() { char c = peek(); i++; return c; }
        void ws() { while (i < s.length() && (s.charAt(i) == ' ' || s.charAt(i) == '\t' || s.charAt(i) == '\n' || s.charAt(i) == '\r')) i++; }
        void expect(char c) { if (next() != c) throw new IllegalStateException("expected " + c); }

        Object value(int depth) {
            if (depth > MAX_DEPTH) throw new IllegalStateException("too deep");
            char c = peek();
            if (c == '{') return object(depth);
            if (c == '[') return array(depth);
            if (c == '"') return string();
            if (s.startsWith("true", i)) { i += 4; return Boolean.TRUE; }
            if (s.startsWith("false", i)) { i += 5; return Boolean.FALSE; }
            if (s.startsWith("null", i)) { i += 4; return null; }
            return number();
        }

        Map<String, Object> object(int depth) {
            expect('{');
            Map<String, Object> m = new LinkedHashMap<>();
            ws();
            if (peek() == '}') { i++; return m; }
            while (true) {
                ws();
                String k = string();
                ws();
                expect(':');
                ws();
                m.put(k, value(depth + 1));
                ws();
                char c = next();
                if (c == ',') continue;
                if (c == '}') return m;
                throw new IllegalStateException("bad object");
            }
        }

        List<Object> array(int depth) {
            expect('[');
            List<Object> l = new ArrayList<>();
            ws();
            if (peek() == ']') { i++; return l; }
            while (true) {
                ws();
                l.add(value(depth + 1));
                ws();
                char c = next();
                if (c == ',') continue;
                if (c == ']') return l;
                throw new IllegalStateException("bad array");
            }
        }

        String string() {
            expect('"');
            StringBuilder b = new StringBuilder();
            while (true) {
                char c = next();
                if (c == '"') return b.toString();
                if (c < 0x20) throw new IllegalStateException("control char");
                if (c != '\\') { b.append(c); continue; }
                char e = next();
                switch (e) {
                    case '"': b.append('"'); break;
                    case '\\': b.append('\\'); break;
                    case '/': b.append('/'); break;
                    case 'n': b.append('\n'); break;
                    case 't': b.append('\t'); break;
                    case 'r': b.append('\r'); break;
                    case 'b': b.append('\b'); break;
                    case 'f': b.append('\f'); break;
                    case 'u':
                        if (i + 4 > s.length()) throw new IllegalStateException("bad \\u");
                        b.append((char) Integer.parseInt(s.substring(i, i + 4), 16));
                        i += 4;
                        break;
                    default: throw new IllegalStateException("bad escape");
                }
            }
        }

        Double number() {
            int st = i;
            if (i < s.length() && s.charAt(i) == '-') i++;
            while (i < s.length() && (Character.isDigit(s.charAt(i)) || s.charAt(i) == '.' || s.charAt(i) == 'e'
                    || s.charAt(i) == 'E' || s.charAt(i) == '+' || s.charAt(i) == '-')) i++;
            if (st == i) throw new IllegalStateException("bad value");
            return Double.parseDouble(s.substring(st, i));
        }
    }
}
