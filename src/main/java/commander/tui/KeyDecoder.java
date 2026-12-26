package commander.tui;

import java.io.IOException;

/** Turns the raw character stream of a terminal into {@link Key} events. */
public final class KeyDecoder {
    /** Source of code points; returns -2 on timeout and -1 when the terminal is gone. */
    public interface Source { int read(int timeoutMs) throws IOException; }

    private final Source in;
    public int escTimeout = 300;
    private long lastClick;
    private int lastX = -1, lastY = -1;
    private int pushed = -2;

    public KeyDecoder(Source in) { this.in = in; }

    private int rd(int timeout) throws IOException {
        if (pushed != -2) { int c = pushed; pushed = -2; return c; }
        return in.read(timeout);
    }

    /** Returns the next event or null if nothing arrived within the timeout. */
    public Key read(int timeoutMs) throws IOException {
        int c = rd(timeoutMs);
        if (c == -2) return null;
        if (c == -1) return Key.of("eof");
        if (c != 27) return plain(c, "");
        int n = rd(escTimeout);
        if (n < 0) return Key.of("esc");
        if (n == 27) {
            int m = rd(30);
            if (m == '[' || m == 'O') { Key k = sequence(m); return k == null ? null : alt(k); }
            if (m != -2) pushed = m;
            return Key.of("esc");
        }
        if (n == '[' || n == 'O') return sequence(n);
        if (n >= '0' && n <= '9') return Key.of("f" + (n == '0' ? 10 : n - '0'));
        return plain(n, "alt-");
    }

    private static Key alt(Key k) {
        String n = k.name();
        if (n.startsWith("alt-") || n.startsWith("ctrl-alt-") || k.isMouse()) return k;
        return Key.of(n.startsWith("ctrl-") ? "ctrl-alt-" + n.substring(5) : "alt-" + n);
    }

    private static Key plain(int c, String prefix) {
        String n = switch (c) {
            case 13, 10 -> c == 10 && prefix.isEmpty() ? "ctrl-j" : "enter";
            case 9 -> "tab";
            case 127, 8 -> "backspace";
            case 0 -> "ctrl-space";
            case 28 -> "ctrl-\\";
            case 29 -> "ctrl-]";
            case 30 -> "ctrl-^";
            case 31 -> "ctrl-_";
            default -> c < 27 ? "ctrl-" + (char) ('a' + c - 1) : null;
        };
        if (n != null) {
            if (prefix.isEmpty()) return Key.of(n);
            return Key.of(n.startsWith("ctrl-") ? "ctrl-alt-" + n.substring(5) : prefix + n);
        }
        if (prefix.isEmpty()) return Key.chr(c);
        return Key.of(prefix + (c == ' ' ? "space" : Character.toString(c)));
    }

    private static String mods(int m) {
        m = Math.max(0, m - 1);
        return ((m & 4) != 0 ? "ctrl-" : "") + ((m & 10) != 0 ? "alt-" : "") + ((m & 1) != 0 ? "shift-" : "");
    }

    private Key sequence(int intro) throws IOException {
        int c = rd(50);
        if (c < 0) return Key.of("alt-" + (char) intro);
        if (intro == 'O') {
            StringBuilder num = new StringBuilder();
            while (Character.isDigit(c)) { num.append((char) c); c = rd(50); }
            String n = letter(c);
            return n == null ? null : Key.of(mods(num.isEmpty() ? 1 : num.charAt(num.length() - 1) - '0') + n);
        }
        if (c == '[') { // Linux console F1..F5
            c = rd(50);
            return c >= 'A' && c <= 'E' ? Key.of("f" + (c - 'A' + 1)) : null;
        }
        if (c == 'M') { // X10 mouse report
            int b = rd(50) - 32, x = rd(50) - 33, y = rd(50) - 33;
            return mouse(b, x, y, (b & 3) == 3 && (b & 64) == 0);
        }
        StringBuilder p = new StringBuilder();
        while (c >= 0 && (c < 0x40 || c > 0x7e)) { p.append((char) c); c = rd(50); }
        if (c < 0) return null;
        if (p.length() > 0 && p.charAt(0) == '<') {
            int[] a = ints(p.substring(1));
            return a.length < 3 ? null : mouse(a[0], a[1] - 1, a[2] - 1, c == 'm');
        }
        int[] a = ints(p.toString());
        int mod = a.length > 1 ? a[1] : 1;
        if (c == '~') {
            if (a.length == 0) return null;
            if (a[0] == 200) return paste();
            if (a[0] == 27 && a.length > 2) return coded(a[2], mod);
            int extra = 0;
            String n = switch (a[0]) {
                case 1, 7 -> "home";
                case 2 -> "insert";
                case 3 -> "delete";
                case 4, 8 -> "end";
                case 5 -> "pgup";
                case 6 -> "pgdn";
                case 11, 12, 13, 14, 15 -> "f" + (a[0] - 10);
                case 17, 18, 19, 20, 21 -> "f" + (a[0] - 11);
                case 23, 24 -> "f" + (a[0] - 12);
                case 25, 26 -> { extra = 1; yield "f" + (a[0] - 24); }
                case 28, 29 -> { extra = 1; yield "f" + (a[0] - 25); }
                case 31, 32, 33, 34 -> { extra = 1; yield "f" + (a[0] - 26); }
                default -> null;
            };
            return n == null ? null : Key.of(mods(Math.max(1, mod) + (mod <= 1 ? extra : 0)) + n);
        }
        if (c == '$' || c == '^') return null;
        if (c == 'Z') return Key.of("shift-tab");
        if (c == 'u') return a.length == 0 ? null : coded(a[0], mod);
        String n = letter(c);
        return n == null ? null : Key.of(mods(mod) + n);
    }

    private static Key coded(int code, int mod) {
        Key base = plain(code, "");
        String m = mods(mod);
        if (m.equals("shift-") && base.printable()) return Key.chr(Character.toUpperCase(code));
        return m.isEmpty() ? base : Key.of(m + base.name());
    }

    private static String letter(int c) {
        return switch (c) {
            case 'A' -> "up"; case 'B' -> "down"; case 'C' -> "right"; case 'D' -> "left";
            case 'H' -> "home"; case 'F' -> "end"; case 'E' -> "kp5"; case 'M' -> "enter";
            case 'P' -> "f1"; case 'Q' -> "f2"; case 'R' -> "f3"; case 'S' -> "f4";
            case 'j' -> "kp*"; case 'k' -> "kp+"; case 'm' -> "kp-"; case 'o' -> "/";
            default -> null;
        };
    }

    private static int[] ints(String s) {
        if (s.isEmpty()) return new int[0];
        String[] t = s.split("[;:]");
        int[] r = new int[t.length];
        for (int i = 0; i < t.length; i++) try { r[i] = Integer.parseInt(t[i]); } catch (NumberFormatException e) { r[i] = 0; }
        return r;
    }

    private Key paste() throws IOException {
        StringBuilder sb = new StringBuilder();
        String end = "\033[201~";
        while (true) {
            int c = rd(2000);
            if (c < 0) break;
            sb.appendCodePoint(c);
            if (c == '~' && sb.length() >= end.length() && sb.substring(sb.length() - end.length()).equals(end)) {
                sb.setLength(sb.length() - end.length());
                break;
            }
        }
        return Key.paste(sb.toString().replace("\r\n", "\n").replace('\r', '\n'));
    }

    private Key mouse(int b, int x, int y, boolean up) {
        x = Math.max(0, x); y = Math.max(0, y);
        if ((b & 64) != 0) return Key.mouse((b & 1) == 0 ? "wheel-up" : "wheel-down", x, y);
        if (up) return Key.mouse("mouse-up", x, y);
        if ((b & 32) != 0) return Key.mouse("mouse-drag", x, y);
        int button = b & 3;
        if (button == 2) return Key.mouse("mouse-right", x, y);
        if (button == 1) return Key.mouse("mouse-middle", x, y);
        long now = System.currentTimeMillis();
        boolean dbl = now - lastClick < 400 && x == lastX && y == lastY;
        lastClick = dbl ? 0 : now; lastX = x; lastY = y;
        return Key.mouse(dbl ? "mouse-double" : "mouse-down", x, y);
    }
}
