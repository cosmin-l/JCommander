package commander.app;

import commander.*;
import commander.tui.Skin;
import commander.vfs.Entry;
import java.util.*;

/** File name colors by type or extension, configured in filehighlight.ini. */
public final class Highlight {
    private Highlight() {}
    private static Map<String, String> byExt, byType;

    public static void reload() { byExt = null; }

    private static void load() {
        byExt = new HashMap<>(); byType = new HashMap<>();
        Ini.parse(Config.text("filehighlight.ini")).sections.forEach((s, m) -> {
            String t = m.get("type");
            if (t != null) byType.put(t, s);
            for (String e : m.getOrDefault("extensions", "").split(";")) if (!e.isBlank()) byExt.put(e.trim().toLowerCase(), s);
        });
    }

    /** Style for an entry or -1. */
    public static long of(Entry e) {
        if (byExt == null) load();
        String s = switch (e.mode & Entry.S_IFMT) {
            case Entry.S_IFDIR -> byType.get("dir");
            case Entry.S_IFLNK -> byType.get(e.broken ? "stalelink" : "symlink");
            case Entry.S_IFCHR, Entry.S_IFBLK, Entry.S_IFIFO, Entry.S_IFSOCK -> byType.get("special");
            default -> null;
        };
        if (s == null && e.isHidden()) s = byType.get("hidden");
        if (s == null && !e.isDir()) s = byExt.get(e.ext().toLowerCase());
        if (s == null && e.isExec()) s = byType.get("exec");
        return s == null ? -1 : Skin.get("filehighlight." + s);
    }
}
