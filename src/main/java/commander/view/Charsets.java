package commander.view;

import commander.Config;
import commander.tui.Msg;
import java.nio.charset.*;
import java.util.*;

/** Character set selection for viewer and editor. */
public final class Charsets {
    private Charsets() {}
    private static final String[] COMMON = {"UTF-8", "US-ASCII", "ISO-8859-1", "ISO-8859-2", "ISO-8859-5", "ISO-8859-15", "windows-1250", "windows-1251", "windows-1252",
        "windows-1253", "windows-1254", "windows-1257", "KOI8-R", "KOI8-U", "IBM437", "IBM850", "IBM852", "IBM866", "UTF-16LE", "UTF-16BE", "GB18030", "Big5", "Shift_JIS", "EUC-JP", "EUC-KR"};

    public static Charset standard() {
        try { return Charset.forName(Config.str("charset", "UTF-8")); } catch (RuntimeException e) { return StandardCharsets.UTF_8; }
    }

    private static List<Charset> single;

    /** Every offered 8-bit encoding. */
    public static synchronized List<Charset> singleByte() {
        if (single == null) { single = new ArrayList<>(); for (String c : COMMON) if (!c.startsWith("UTF") && Charset.isSupported(c)) single.add(Charset.forName(c)); }
        return single;
    }

    public static Charset choose(Charset cur) {
        List<String> l = new ArrayList<>();
        for (String c : COMMON) if (Charset.isSupported(c)) l.add(c);
        int i = Msg.pick("Encoding", l, Math.max(0, l.indexOf(cur.name())));
        return i < 0 ? null : Charset.forName(l.get(i));
    }
}
