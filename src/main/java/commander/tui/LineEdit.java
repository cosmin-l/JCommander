package commander.tui;

/** Editing logic of a single text line with Emacs style bindings and a shared kill buffer. */
public class LineEdit {
    public final StringBuilder text = new StringBuilder();
    public int pos, mark = -1;
    /** The next typed character replaces the whole text. */
    public boolean fresh;
    public static String kill = "";

    public void set(String s) { text.setLength(0); text.append(s); pos = s.length(); mark = -1; }
    public String get() { return text.toString(); }

    public void insert(String s) {
        if (fresh) { text.setLength(0); pos = 0; fresh = false; }
        deleteMarked();
        text.insert(pos, s);
        pos += s.length();
    }

    private boolean deleteMarked() {
        if (mark < 0 || mark == pos) { mark = -1; return false; }
        int a = Math.min(mark, pos), b = Math.max(mark, pos);
        text.delete(a, b); pos = a; mark = -1;
        return true;
    }

    private void cut(int a, int b, boolean del) {
        if (a >= b) return;
        kill = text.substring(a, b);
        if (del) { text.delete(a, b); pos = a; }
    }

    private int prev() { return pos == 0 ? 0 : text.offsetByCodePoints(pos, -1); }
    private int next() { return pos >= text.length() ? pos : text.offsetByCodePoints(pos, 1); }
    private static boolean wc(char c) { return Character.isLetterOrDigit(c) || c == '_'; }

    public int wordLeft() {
        int p = pos;
        while (p > 0 && !wc(text.charAt(p - 1))) p--;
        while (p > 0 && wc(text.charAt(p - 1))) p--;
        return p;
    }

    public int wordRight() {
        int p = pos;
        while (p < text.length() && !wc(text.charAt(p))) p++;
        while (p < text.length() && wc(text.charAt(p))) p++;
        return p;
    }

    public boolean key(Key k) {
        if (k.is("paste")) { insert(k.text().replace('\n', ' ')); return true; }
        if (k.printable()) { insert(Character.toString(k.ch())); return true; }
        boolean wasFresh = fresh;
        String n = k.name();
        if (n.startsWith("shift-") || n.startsWith("ctrl-shift-")) {
            String b = n.replace("shift-", "");
            int m = switch (b) {
                case "left" -> prev(); case "right" -> next(); case "home" -> 0; case "end" -> text.length();
                case "ctrl-left" -> wordLeft(); case "ctrl-right" -> wordRight(); default -> -1;
            };
            if (m >= 0) { if (mark < 0) mark = pos; pos = m; fresh = false; return true; }
            if (n.equals("shift-insert")) { insert(Clipboard.get().replace('\n', ' ')); return true; }
            return false;
        }
        fresh = false;
        int keep = mark;
        mark = -1;
        switch (n) {
            case "left", "ctrl-b" -> pos = prev();
            case "right", "ctrl-f" -> pos = next();
            case "home", "ctrl-a" -> pos = 0;
            case "end", "ctrl-e" -> pos = text.length();
            case "ctrl-left", "alt-b" -> pos = wordLeft();
            case "ctrl-right", "alt-f" -> pos = wordRight();
            case "backspace", "ctrl-h" -> { mark = keep; if (!deleteMarked() && pos > 0) { int p = prev(); text.delete(p, pos); pos = p; } }
            case "delete", "ctrl-d" -> { mark = keep; if (!deleteMarked() && pos < text.length()) text.delete(pos, next()); }
            case "ctrl-w" -> { if (keep >= 0) cut(Math.min(keep, pos), Math.max(keep, pos), true); else cut(wordLeft(), pos, true); }
            case "alt-w", "ctrl-insert" -> { if (keep >= 0) { cut(Math.min(keep, pos), Math.max(keep, pos), false); Clipboard.set(kill); } mark = keep; }
            case "alt-backspace", "ctrl-alt-h" -> cut(wordLeft(), pos, true);
            case "alt-d" -> { int p = pos; int e = wordRight(); kill = text.substring(p, e); text.delete(p, e); }
            case "ctrl-k" -> { int p = pos; cut(p, text.length(), true); pos = p; }
            case "ctrl-u" -> { kill = text.toString(); text.setLength(0); pos = 0; }
            case "ctrl-y" -> insert(kill);
            case "ctrl-space" -> mark = pos;
            default -> { fresh = wasFresh; mark = keep; return false; }
        }
        return true;
    }
}
