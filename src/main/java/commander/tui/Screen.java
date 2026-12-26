package commander.tui;

import java.text.Normalizer;
import java.util.Arrays;
import org.jline.utils.WCWidth;

/** Off-screen character grid. {@link #flush} emits only the cells that changed. */
public final class Screen {
    public int w, h;
    private int[] ch, oldCh;
    private long[] at, oldAt;
    public int curX = -1, curY = -1;
    /** Replace line drawing characters with plain ASCII. */
    public boolean ascii;

    public Screen(int w, int h) { resize(w, h); }

    public void resize(int w, int h) {
        this.w = w; this.h = h;
        ch = new int[w * h]; at = new long[w * h];
        oldCh = new int[w * h]; oldAt = new long[w * h];
        Arrays.fill(ch, ' ');
        invalidate();
    }

    public void invalidate() { Arrays.fill(oldCh, -1); }

    public void put(int x, int y, int cp, long attr) {
        if (x < 0 || y < 0 || x >= w || y >= h) return;
        int i = y * w + x;
        if (ch[i] == 0 && x > 0) ch[i - 1] = ' ';                 // overwriting right half of a wide char
        if (x + 1 < w && ch[i + 1] == 0) ch[i + 1] = ' ';
        ch[i] = ascii ? toAscii(cp) : cp;
        at[i] = attr;
    }

    private static int toAscii(int c) {
        if (c < 128) return c;
        return switch (c) {
            case '─', '═' -> '-'; case '│', '║' -> '|'; case '█' -> '#'; case '░', '▒' -> '.';
            case '┌', '┐', '└', '┘', '├', '┤', '┬', '┴', '┼', '╔', '╗', '╚', '╝', '╟', '╢', '╤', '╧' -> '+';
            case '·' -> '.'; case '▲' -> '^'; case '▼' -> 'v'; case '►' -> '>'; case '◄' -> '<'; case '√', '✓' -> 'x'; case '•' -> '*';
            default -> c;
        };
    }

    public static int width(int cp) {
        if (cp < 0x300) return 1;
        int k = WCWidth.wcwidth(cp);
        return Math.max(k, 0);
    }

    public static int width(String s) {
        int n = 0;
        for (int i = 0; i < s.length(); ) { int cp = s.codePointAt(i); i += Character.charCount(cp); n += width(cp); }
        return n;
    }

    /** Draws a string limited to {@code max} columns and returns the next free column. */
    public int text(int x, int y, String s, long attr, int max) {
        if (!isAscii(s) && !Normalizer.isNormalized(s, Normalizer.Form.NFC)) s = Normalizer.normalize(s, Normalizer.Form.NFC);
        int end = x + max;
        for (int i = 0; i < s.length(); ) {
            int cp = s.codePointAt(i);
            i += Character.charCount(cp);
            if (cp < 32 || cp >= 127 && cp < 160) cp = '.';
            if (cp >= 0xD800 && cp < 0xE000) cp = '?';
            int cw = width(cp);
            if (cw == 0) continue;
            if (x + cw > end) break;
            put(x, y, cp, attr);
            if (cw == 2 && x + 1 < w && x >= 0 && y >= 0 && y < h) { put(x + 1, y, ' ', attr); ch[y * w + x + 1] = 0; }
            x += cw;
        }
        return x;
    }

    private static boolean isAscii(String s) {
        for (int i = 0; i < s.length(); i++) if (s.charAt(i) > 0x2ff) return false;
        return true;
    }

    public int text(int x, int y, String s, long attr) { return text(x, y, s, attr, Math.max(0, w - x)); }

    /** Draws a string padded with blanks to exactly {@code width} columns. */
    public void cell(int x, int y, int width, String s, long attr) {
        int e = text(x, y, s, attr, width);
        while (e < x + width) put(e++, y, ' ', attr);
    }

    /** Shortens a string in the middle so that both ends stay visible. */
    public static String fit(String s, int width) {
        if (width(s) <= width) return s;
        if (width < 4) return cut(s, width);
        int left = (width - 1) / 2, right = width - 1 - left;
        int i = s.length(), used = 0;
        while (i > 0) {
            int cp = s.codePointBefore(i);
            if (used + width(cp) > right) break;
            used += width(cp); i -= Character.charCount(cp);
        }
        return cut(s, left) + "~" + s.substring(i);
    }

    public static String cut(String s, int width) {
        int used = 0, i = 0;
        while (i < s.length()) {
            int cp = s.codePointAt(i);
            if (used + width(cp) > width) break;
            used += width(cp); i += Character.charCount(cp);
        }
        return s.substring(0, i);
    }

    public static String pad(String s, int width, boolean right) {
        int n = width - width(s);
        if (n <= 0) return cut(s, width);
        return right ? " ".repeat(n) + s : s + " ".repeat(n);
    }

    public void fill(int x, int y, int fw, int fh, int cp, long attr) {
        for (int j = y; j < y + fh; j++) for (int i = x; i < x + fw; i++) put(i, j, cp, attr);
    }

    public void hline(int x, int y, int n, long attr) { for (int i = 0; i < n; i++) put(x + i, y, '─', attr); }
    public void vline(int x, int y, int n, long attr) { for (int i = 0; i < n; i++) put(x, y + i, '│', attr); }

    public void box(int x, int y, int bw, int bh, long attr, boolean dbl) {
        String c = dbl ? "╔╗╚╝═║" : "┌┐└┘─│";
        for (int i = 1; i < bw - 1; i++) { put(x + i, y, c.charAt(4), attr); put(x + i, y + bh - 1, c.charAt(4), attr); }
        for (int i = 1; i < bh - 1; i++) { put(x, y + i, c.charAt(5), attr); put(x + bw - 1, y + i, c.charAt(5), attr); }
        put(x, y, c.charAt(0), attr); put(x + bw - 1, y, c.charAt(1), attr);
        put(x, y + bh - 1, c.charAt(2), attr); put(x + bw - 1, y + bh - 1, c.charAt(3), attr);
    }

    /** Re-colors existing cells, used for drop shadows. */
    public void shade(int x, int y, int sw, int sh, long attr) {
        if (!commander.Config.flag("shadows", true)) return;
        for (int j = Math.max(0, y); j < Math.min(h, y + sh); j++)
            for (int i = Math.max(0, x); i < Math.min(w, x + sw); i++) at[j * w + i] = attr;
    }

    public void cursor(int x, int y) { curX = x; curY = y; }

    /** Plain text of one row, used by tests. */
    public String row(int y) {
        StringBuilder sb = new StringBuilder();
        for (int x = 0; x < w; x++) if (ch[y * w + x] != 0) sb.appendCodePoint(ch[y * w + x]);
        return sb.toString();
    }

    /** Escape sequences that bring the terminal from the previous frame to this one. */
    public String flush() {
        StringBuilder sb = new StringBuilder(4096);
        sb.append("\033[?25l");
        long cur = -1;
        for (int y = 0; y < h; y++) {
            int pen = -1;
            for (int x = 0; x < w; x++) {
                int i = y * w + x;
                if (ch[i] == oldCh[i] && at[i] == oldAt[i]) continue;
                if (ch[i] == 0) { oldCh[i] = 0; oldAt[i] = at[i]; continue; }
                if (pen != x) sb.append("\033[").append(y + 1).append(';').append(x + 1).append('H');
                if (cur != at[i]) { Style.sgr(sb, at[i]); cur = at[i]; }
                sb.appendCodePoint(ch[i]);
                pen = x + (x + 1 < w && ch[i + 1] == 0 ? 2 : 1);
                if (width(ch[i]) != 1 || ch[i] > 0x2fff) pen = pen == x + 2 ? pen : -1;
                oldCh[i] = ch[i]; oldAt[i] = at[i];
            }
        }
        sb.append("\033[0m");
        if (curX >= 0 && curY >= 0 && curX < w && curY < h)
            sb.append("\033[").append(curY + 1).append(';').append(curX + 1).append("H\033[?25h");
        return sb.toString();
    }
}
