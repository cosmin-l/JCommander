package commander.app;

import java.util.regex.*;

/** Shell style or regular expression file masks with renaming support. */
public final class Mask {
    private Mask() {}

    /** Converts a shell pattern to a regular expression; every wildcard becomes a group. Supports * ? [..] and {a,b}. */
    public static String toRegex(String glob, boolean groups) {
        StringBuilder sb = new StringBuilder();
        int brace = 0;
        for (int i = 0; i < glob.length(); i++) {
            char c = glob.charAt(i);
            switch (c) {
                case '*' -> sb.append(groups ? "(.*)" : ".*");
                case '?' -> sb.append(groups ? "(.)" : ".");
                case '[' -> {
                    int e = glob.indexOf(']', i + 2);
                    if (e < 0) { sb.append("\\["); break; }
                    String s = glob.substring(i + 1, e).replace("\\", "\\\\").replace("[", "\\[").replace("&&", "&\\&");
                    if (s.startsWith("!")) s = "^" + s.substring(1);
                    sb.append(groups ? "([" : "[").append(s).append(groups ? "])" : "]");
                    i = e;
                }
                case '{' -> { if (glob.indexOf('}', i) < 0) sb.append("\\{"); else { brace++; sb.append(groups ? "(" : "(?:"); } }
                case '}' -> { if (brace > 0) { brace--; sb.append(')'); } else sb.append("\\}"); }
                case ',' -> sb.append(brace > 0 ? "|" : ",");
                case '\\' -> { if (i + 1 < glob.length()) sb.append(Pattern.quote(String.valueOf(glob.charAt(++i)))); else sb.append("\\\\"); }
                default -> { if (Character.isLetterOrDigit(c) || c == '_' || c == ' ') sb.append(c); else sb.append(c > 127 ? "" + c : "\\" + c); }
            }
        }
        return sb.toString();
    }

    public static Pattern compile(String mask, boolean shell, boolean caseSens) {
        int f = caseSens ? 0 : Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE;
        if (!shell) return Pattern.compile(mask, f);
        // several patterns may be separated by ';'
        String[] p = mask.split(";");
        StringBuilder sb = new StringBuilder();
        for (String s : p) { if (s.isBlank()) continue; if (sb.length() > 0) sb.append('|'); sb.append("(?:").append(toRegex(s.strip(), false)).append(')'); }
        return Pattern.compile("^(?:" + sb + ")$", f);
    }

    /** Computes the target name for a source name or returns null if the source mask does not match. */
    public static String rename(String name, String srcMask, boolean shell, String dst) {
        Pattern p = Pattern.compile(shell ? "^" + toRegex(srcMask, true) + "$" : srcMask, Pattern.DOTALL);
        Matcher m = p.matcher(name);
        if (!m.find()) return null;
        StringBuilder out = new StringBuilder();
        int next = 1;
        char mode = 0, once = 0;
        for (int i = 0; i < dst.length(); i++) {
            char c = dst.charAt(i);
            String add;
            if (shell && (c == '*' || c == '?')) { add = next <= m.groupCount() && m.group(next) != null ? m.group(next) : ""; next++; }
            else if (c == '\\' && i + 1 < dst.length()) {
                char d = dst.charAt(++i);
                if (d >= '0' && d <= '9') { int g = d - '0'; add = g <= m.groupCount() && m.group(g) != null ? m.group(g) : ""; }
                else if (d == '*') add = m.group();
                else if (d == 'u' || d == 'l') { once = d; continue; }
                else if (d == 'U' || d == 'L') { mode = d; continue; }
                else if (d == 'E') { mode = 0; continue; }
                else add = String.valueOf(d);
            } else add = String.valueOf(c);
            if (add.isEmpty()) continue;
            if (mode == 'U') add = add.toUpperCase(); else if (mode == 'L') add = add.toLowerCase();
            if (once != 0) { String h = add.substring(0, 1); add = (once == 'u' ? h.toUpperCase() : h.toLowerCase()) + add.substring(1); once = 0; }
            out.append(add);
        }
        return out.toString();
    }
}
