package com.kxinha.claudecompanion.know;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Lenient SNBT reader for quest files. FTB Quests writes one entry per line without commas and with bare keys
 * like 3DC008A578A93CCF, which the vanilla parser refuses. Compounds become maps, lists become lists, numbers keep
 * their value without the type letter, everything else is a string.
 */
public final class Snbt {
    private final String s;
    private int i;

    private Snbt(String s) {
        this.s = s;
    }

    public static Object parse(String text) {
        Snbt p = new Snbt(text);
        p.ws();
        return p.value();
    }

    @SuppressWarnings("unchecked")
    public static Map<String, Object> map(Object o) {
        return o instanceof Map<?, ?> m ? (Map<String, Object>) m : Map.of();
    }

    @SuppressWarnings("unchecked")
    public static List<Object> list(Object o) {
        return o instanceof List<?> l ? (List<Object>) l : List.of();
    }

    public static String str(Object o) {
        return o == null ? "" : o instanceof Double d && d == Math.rint(d) ? String.valueOf(d.longValue()) : String.valueOf(o);
    }

    private void ws() {
        while (i < s.length()) {
            char c = s.charAt(i);
            if (Character.isWhitespace(c) || c == ',') {
                i++;
            } else if (c == '/' && i + 1 < s.length() && s.charAt(i + 1) == '/') {
                while (i < s.length() && s.charAt(i) != '\n') i++;
            } else {
                break;
            }
        }
    }

    private Object value() {
        if (i >= s.length()) return "";
        char c = s.charAt(i);
        if (c == '{') return compound();
        if (c == '[') return list();
        if (c == '"' || c == '\'') return quoted();
        return scalar(bare());
    }

    private Map<String, Object> compound() {
        Map<String, Object> m = new LinkedHashMap<>();
        i++;
        ws();
        while (i < s.length() && s.charAt(i) != '}') {
            String k = s.charAt(i) == '"' || s.charAt(i) == '\'' ? quoted() : bare();
            ws();
            if (i < s.length() && s.charAt(i) == ':') i++;
            ws();
            m.put(k, value());
            ws();
            if (k.isEmpty() && i < s.length() && s.charAt(i) != '}') i++;
        }
        i++;
        return m;
    }

    private List<Object> list() {
        List<Object> l = new ArrayList<>();
        i++;
        ws();
        // Typed arrays like [I; 1, 2] and [L; ...].
        if (i + 1 < s.length() && s.charAt(i + 1) == ';') {
            i += 2;
            ws();
        }
        while (i < s.length() && s.charAt(i) != ']') {
            int at = i;
            l.add(value());
            ws();
            if (i == at) i++;
        }
        i++;
        return l;
    }

    private String quoted() {
        char q = s.charAt(i++);
        StringBuilder b = new StringBuilder();
        while (i < s.length() && s.charAt(i) != q) {
            char c = s.charAt(i++);
            if (c == '\\' && i < s.length()) {
                char n = s.charAt(i++);
                b.append(n == 'n' ? '\n' : n == 't' ? '\t' : n);
            } else {
                b.append(c);
            }
        }
        i++;
        return b.toString();
    }

    private String bare() {
        int st = i;
        while (i < s.length()) {
            char c = s.charAt(i);
            if (Character.isWhitespace(c) || c == ',' || c == ':' || c == '}' || c == ']' || c == '{' || c == '[') break;
            i++;
        }
        return s.substring(st, i);
    }

    private static Object scalar(String t) {
        if (t.equals("true")) return Boolean.TRUE;
        if (t.equals("false")) return Boolean.FALSE;
        // Quest ids: 16 hex digits, even when they look like a number such as 1234567890E12345.
        if (t.length() == 16 && t.matches("[0-9A-Fa-f]{16}")) return t;
        String n = t;
        if (!n.isEmpty() && "bBsSlLfFdD".indexOf(n.charAt(n.length() - 1)) >= 0 && n.length() > 1) n = n.substring(0, n.length() - 1);
        if (n.matches("-?\\d+")) {
            try {
                return Long.parseLong(n);
            } catch (NumberFormatException e) {
                return t;
            }
        }
        if (n.matches("-?\\d*\\.\\d+([eE]-?\\d+)?|-?\\d+[eE]-?\\d+")) {
            try {
                return Double.parseDouble(n);
            } catch (NumberFormatException e) {
                return t;
            }
        }
        return t;
    }
}
