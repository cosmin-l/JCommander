package commander.edit;

import commander.Config;
import java.util.*;
import java.util.regex.Pattern;

/**
 * Table driven highlighter. A language lists its comment markers, string delimiters and keyword groups in
 * syntax.conf. The state carried between lines is the index of the open multi-line construct, 0 for none.
 */
public final class Syntax {
    public static final byte PLAIN = 0, KEYWORD = 1, TYPE = 2, STRING = 3, COMMENT = 4, NUMBER = 5, SYMBOL = 6, PREPROC = 7, TAG = 8, VARIABLE = 9;
    public static final String[] STYLES = {"editor._default_", "syntax.keyword", "syntax.type", "syntax.string", "syntax.comment", "syntax.number", "syntax.symbol", "syntax.preproc", "syntax.tag", "syntax.variable"};

    private record Span(String open, String close, byte style, boolean multi, boolean escape) {}

    public final String name;
    private Pattern files, first;
    private final List<String> lineComments = new ArrayList<>();
    private final List<Span> spans = new ArrayList<>();
    private final Map<String, Byte> words = new HashMap<>();
    private boolean ignoreCase, headings, keys;
    private String variable = "", preproc = "", wordChars = "_";

    private Syntax(String n) { name = n; }

    private static List<Syntax> all;

    public static List<Syntax> languages() {
        if (all != null) return all;
        all = new ArrayList<>();
        Syntax s = null;
        for (String raw : Config.text("syntax.conf").split("\r?\n")) {
            String l = raw.strip();
            if (l.isEmpty() || l.startsWith("#") && !l.startsWith("# ") && l.length() == 1 || l.startsWith("# ")) continue;
            if (l.startsWith("[") && l.endsWith("]")) { all.add(s = new Syntax(l.substring(1, l.length() - 1))); continue; }
            if (s == null) continue;
            String[] t = l.split("\\s+");
            try {
                switch (t[0]) {
                    case "files" -> s.files = Pattern.compile(t[1], Pattern.CASE_INSENSITIVE);
                    case "first" -> s.first = Pattern.compile(l.substring(6));
                    case "line" -> s.lineComments.addAll(List.of(t).subList(1, t.length));
                    case "block" -> s.spans.add(new Span(t[1], t[2], COMMENT, true, false));
                    case "string" -> s.spans.add(new Span(t[1], t[1], STRING, false, true));
                    case "rawstring" -> s.spans.add(new Span(t[1], t[1], STRING, true, false));
                    case "span" -> s.spans.add(new Span(t[1], t[2], style(t[3]), true, false));
                    case "keyword", "type", "symbol", "preprocword" -> { byte b = style(t[0]); for (int i = 1; i < t.length; i++) s.words.put(t[i], b); }
                    case "var" -> s.variable = t[1];
                    case "preproc" -> s.preproc = t[1];
                    case "wordchars" -> s.wordChars += t[1];
                    case "option" -> { for (String o : t) switch (o) { case "ignorecase" -> s.ignoreCase = true; case "headings" -> s.headings = true; case "keys" -> s.keys = true; default -> { } } }
                    default -> { }
                }
            } catch (RuntimeException ignored) { }
        }
        for (Syntax x : all) if (x.ignoreCase) { Map<String, Byte> m = new HashMap<>(x.words); m.forEach((k, v) -> x.words.put(k.toLowerCase(), v)); }
        return all;
    }

    private static byte style(String s) {
        return switch (s) { case "keyword" -> KEYWORD; case "type" -> TYPE; case "string" -> STRING; case "comment" -> COMMENT; case "number" -> NUMBER; case "symbol" -> SYMBOL; case "preproc", "preprocword" -> PREPROC; case "tag" -> TAG; case "variable" -> VARIABLE; default -> PLAIN; };
    }

    public static Syntax detect(String file, String firstLine) {
        for (Syntax s : languages()) if (s.files != null && s.files.matcher(file).matches()) return s;
        for (Syntax s : languages()) if (s.first != null && s.first.matcher(firstLine).find()) return s;
        return null;
    }

    public String lineComment() { return lineComments.isEmpty() ? null : lineComments.get(0); }
    public Collection<String> vocabulary() { return words.keySet(); }

    private boolean word(char c) { return Character.isLetterOrDigit(c) || wordChars.indexOf(c) >= 0; }

    /** Colors one line into {@code out} (may be null) and returns the state for the next line. */
    public int line(String l, int state, byte[] out) {
        int i = 0, n = l.length();
        if (state > 0) {
            Span s = spans.get(state - 1);
            int e = l.indexOf(s.close);
            if (e < 0) { fill(out, 0, n, s.style); return state; }
            i = e + s.close.length();
            fill(out, 0, i, s.style);
        }
        int nb = 0;
        while (nb < n && l.charAt(nb) <= ' ') nb++;
        if (i == 0 && nb < n) {
            if (!preproc.isEmpty() && l.startsWith(preproc, nb)) {
                int e = nb + preproc.length();
                while (e < n && l.charAt(e) == ' ') e++;
                while (e < n && word(l.charAt(e))) e++;
                fill(out, nb, e, PREPROC);
                i = e;
            }
            if (headings && l.charAt(0) == '#') { fill(out, 0, n, KEYWORD); return 0; }
            if (keys) {
                int e = nb;
                while (e < n && (word(l.charAt(e)) || "-. /\"'$".indexOf(l.charAt(e)) >= 0)) e++;
                if (e < n && e > nb && (l.charAt(e) == ':' || l.charAt(e) == '=') && !startsComment(l, nb)) { int st = l.startsWith("- ", nb) ? nb + 2 : nb; fill(out, st, e, TAG); i = e; }
            }
        }
        next:
        while (i < n) {
            char c = l.charAt(i);
            if (c <= ' ') { i++; continue; }
            for (int k = 0; k < spans.size(); k++) {
                Span s = spans.get(k);
                if (!l.startsWith(s.open, i)) continue;
                int p = i + s.open.length(), e = -1;
                while (p <= n - s.close.length()) {
                    if (s.escape && l.charAt(p) == '\\') { p += 2; continue; }
                    if (l.startsWith(s.close, p)) { e = p + s.close.length(); break; }
                    p++;
                }
                if (e < 0) { fill(out, i, n, s.style); return s.multi ? k + 1 : 0; }
                fill(out, i, e, s.style);
                i = e;
                continue next;
            }
            for (String s : lineComments) if (l.startsWith(s, i) && (!s.equals("#") || i == 0 || !word(l.charAt(i - 1)) && l.charAt(i - 1) != '$')) { fill(out, i, n, COMMENT); return 0; }
            if (!variable.isEmpty() && variable.indexOf(c) >= 0 && i + 1 < n && (word(l.charAt(i + 1)) || l.charAt(i + 1) == '{')) {
                int e = i + 1;
                if (l.charAt(e) == '{') { while (e < n && l.charAt(e) != '}') e++; if (e < n) e++; } else while (e < n && word(l.charAt(e))) e++;
                fill(out, i, e, VARIABLE);
                i = e;
                continue;
            }
            if (Character.isDigit(c)) {
                int e = i;
                while (e < n && (Character.isLetterOrDigit(l.charAt(e)) || l.charAt(e) == '_' || l.charAt(e) == '.' && e + 1 < n && Character.isDigit(l.charAt(e + 1)))) e++;
                fill(out, i, e, NUMBER);
                i = e;
                continue;
            }
            if (word(c)) {
                int e = i;
                while (e < n && word(l.charAt(e))) e++;
                String w = l.substring(i, e);
                Byte b = words.get(ignoreCase ? w.toLowerCase() : w);
                fill(out, i, e, b == null ? PLAIN : b);
                i = e;
                continue;
            }
            fill(out, i, i + 1, "{}()[]<>=+-*/%&|^!~?:;,".indexOf(c) >= 0 ? SYMBOL : PLAIN);
            i++;
        }
        return 0;
    }

    private boolean startsComment(String l, int at) { for (String s : lineComments) if (l.startsWith(s, at)) return true; return false; }
    private static void fill(byte[] out, int a, int b, byte v) { if (out != null) Arrays.fill(out, a, Math.min(b, out.length), v); }
}
