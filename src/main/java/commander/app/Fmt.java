package commander.app;

import commander.Config;
import java.time.*;
import java.time.format.DateTimeFormatter;

/** Number and date formatting. */
public final class Fmt {
    private Fmt() {}
    private static final DateTimeFormatter RECENT = DateTimeFormatter.ofPattern("MMM dd HH:mm", java.util.Locale.ENGLISH),
        OLD = DateTimeFormatter.ofPattern("MMM dd  yyyy", java.util.Locale.ENGLISH), FULL = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");

    public static String size(long n) { return size(n, 7); }

    /** Shortest exact form that fits, otherwise scaled with a K/M/G/T suffix. */
    public static String size(long n, int width) {
        String s = Long.toString(n);
        if (s.length() <= width) return s;
        boolean si = Config.flag("si_units", false);
        int k = si ? 1000 : 1024;
        for (char c : (si ? "kMGTPE" : "KMGTPE").toCharArray()) { n = (n + k / 2) / k; s = n + "" + c; if (s.length() <= width) return s; }
        return s;
    }

    public static String commas(long n) { return String.format(java.util.Locale.ENGLISH, "%,d", n); }
    public static String pad(String s, int w) { return s.length() >= w ? s : " ".repeat(w - s.length()) + s; }
    private static LocalDateTime at(long ms) { return LocalDateTime.ofInstant(Instant.ofEpochMilli(ms), ZoneId.systemDefault()); }
    public static String date(long ms) { return FULL.format(at(ms)); }
    public static String shortDate(long ms) {
        if (ms == 0) return "";
        long age = System.currentTimeMillis() - ms;
        return (age > 182L * 86400000 || age < -3600000 ? OLD : RECENT).format(at(ms));
    }
}
