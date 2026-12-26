package commander.tui;

import commander.*;
import java.io.IOException;
import java.nio.file.*;
import java.util.*;

/** Named color scheme: section + key to {@link Style}. */
public final class Skin {
    private Skin() {}
    public static final List<String> BUILTIN = List.of("slate", "classic", "light", "mono", "forest", "highcontrast");
    public static String name = "slate";
    private static Ini ini = new Ini();
    private static final Map<String, Long> cache = new HashMap<>();
    public static boolean doubleLines;

    public static void load(String n) {
        String t = null;
        Path p = Config.file("skins").resolve(n + ".ini");
        try { if (Files.exists(p)) t = Files.readString(p); } catch (IOException ignored) { }
        if (t == null) t = Ini.resource("skins/" + n + ".ini");
        if (t == null) { n = "slate"; t = Ini.resource("skins/slate.ini"); }
        name = n;
        ini = Ini.parse(t);
        cache.clear();
        doubleLines = Boolean.parseBoolean(ini.get("skin", "double-lines", "false"));
    }

    public static List<String> available() {
        TreeSet<String> s = new TreeSet<>(BUILTIN);
        try (DirectoryStream<Path> d = Files.newDirectoryStream(Config.file("skins"), "*.ini")) {
            for (Path p : d) s.add(p.getFileName().toString().replaceFirst("\\.ini$", ""));
        } catch (IOException ignored) { }
        return new ArrayList<>(s);
    }

    /** Looks up "section.key"; falls back to the section default and then to core. */
    public static long get(String id) {
        Long c = cache.get(id);
        if (c != null) return c;
        int d = id.indexOf('.');
        String sec = id.substring(0, d), key = id.substring(d + 1);
        long core = Style.parse(alias(ini.get("core", "_default_", "lightgray;black")), 0);
        long base = Style.parse(alias(ini.get(sec, "_default_", ";")), core);
        String v = ini.get(sec, key, null);
        long r = v == null ? base : Style.parse(alias(v), base);
        cache.put(id, r);
        return r;
    }

    private static String alias(String v) {
        String[] p = v.split(";", -1);
        for (int i = 0; i < p.length; i++) p[i] = ini.get("aliases", p[i].trim(), p[i]);
        return String.join(";", p);
    }
}
