package commander.tui;

import java.util.Map;

/** Text attributes packed into a long: 25 bits foreground, 25 bits background, then flags. */
public final class Style {
    private Style() {}
    public static final long BOLD = 1L << 50, UNDERLINE = 1L << 51, REVERSE = 1L << 52, ITALIC = 1L << 53, BLINK = 1L << 54;
    private static final int RGB = 1 << 24;
    private static final Map<String, Integer> NAMES = Map.ofEntries(
        Map.entry("black", 0), Map.entry("red", 1), Map.entry("green", 2), Map.entry("brown", 3), Map.entry("blue", 4),
        Map.entry("magenta", 5), Map.entry("cyan", 6), Map.entry("lightgray", 7), Map.entry("gray", 8),
        Map.entry("brightred", 9), Map.entry("brightgreen", 10), Map.entry("yellow", 11), Map.entry("brightblue", 12),
        Map.entry("brightmagenta", 13), Map.entry("brightcyan", 14), Map.entry("white", 15));

    public static long of(int fg, int bg, long flags) { return fg | ((long) bg << 25) | flags; }
    public static int fg(long s) { return (int) (s & 0x1ffffff); }
    public static int bg(long s) { return (int) ((s >> 25) & 0x1ffffff); }
    public static long withFg(long s, long other) { return (s & ~0x1ffffffL) | fg(other) | (other & (BOLD | UNDERLINE | ITALIC)); }

    /** Parses a color name, "color0".."color255", "rgbNNN", "grayNN" or "#rrggbb". Returns 0 for the terminal default. */
    public static int color(String s) {
        s = s.trim().toLowerCase();
        if (s.isEmpty() || s.equals("default")) return 0;
        Integer n = NAMES.get(s);
        if (n != null) return n + 1;
        try {
            if (s.startsWith("#") && s.length() == 7) return RGB | Integer.parseInt(s.substring(1), 16);
            if (s.startsWith("#") && s.length() == 4) {
                int v = Integer.parseInt(s.substring(1), 16);
                return RGB | (v >> 8 & 15) * 17 << 16 | (v >> 4 & 15) * 17 << 8 | (v & 15) * 17;
            }
            if (s.startsWith("color")) return Integer.parseInt(s.substring(5)) + 1;
            if (s.startsWith("rgb")) {
                int v = Integer.parseInt(s.substring(3), 6);
                return 16 + v + 1;
            }
            if (s.startsWith("gray")) return 232 + Integer.parseInt(s.substring(4)) + 1;
        } catch (NumberFormatException ignored) { }
        return 0;
    }

    /** Parses "fg;bg;attr+attr"; missing parts are taken from the base style. */
    public static long parse(String spec, long base) {
        String[] p = spec.split(";", -1);
        int fg = p.length > 0 && !p[0].isBlank() ? color(p[0]) : fg(base);
        int bg = p.length > 1 && !p[1].isBlank() ? color(p[1]) : bg(base);
        long fl = p.length > 2 ? 0 : base & (BOLD | UNDERLINE | REVERSE | ITALIC | BLINK);
        if (p.length > 2) for (String a : p[2].split("\\+")) fl |= switch (a.trim()) {
            case "bold" -> BOLD; case "underline" -> UNDERLINE; case "reverse" -> REVERSE;
            case "italic" -> ITALIC; case "blink" -> BLINK; default -> 0L;
        };
        return of(fg, bg, fl);
    }

    static void sgr(StringBuilder sb, long s) {
        sb.append("\033[0");
        if ((s & BOLD) != 0) sb.append(";1");
        if ((s & ITALIC) != 0) sb.append(";3");
        if ((s & UNDERLINE) != 0) sb.append(";4");
        if ((s & BLINK) != 0) sb.append(";5");
        if ((s & REVERSE) != 0) sb.append(";7");
        col(sb, fg(s), 30);
        col(sb, bg(s), 40);
        sb.append('m');
    }

    private static void col(StringBuilder sb, int c, int base) {
        if (c == 0) return;
        if ((c & RGB) != 0) sb.append(';').append(base + 8).append(";2;").append(c >> 16 & 255).append(';').append(c >> 8 & 255).append(';').append(c & 255);
        else if (c <= 8) sb.append(';').append(base + c - 1);
        else if (c <= 16) sb.append(';').append(base + 60 + c - 9);
        else sb.append(';').append(base + 8).append(";5;").append(c - 1);
    }
}
