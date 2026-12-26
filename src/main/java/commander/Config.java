package commander;

import java.io.IOException;
import java.nio.file.*;
import java.util.*;

/** User settings plus the locations of all configuration files. */
public final class Config {
    private Config() {}
    public static final boolean WINDOWS = System.getProperty("os.name").startsWith("Windows");
    public static final boolean MAC = System.getProperty("os.name").startsWith("Mac");
    public static Path dir = defaultDir();
    public static Ini ini = new Ini();

    private static Path defaultDir() {
        String o = System.getenv("COMMANDER_HOME");
        if (o != null && !o.isBlank()) return Path.of(o);
        String home = System.getProperty("user.home");
        if (WINDOWS && System.getenv("APPDATA") != null) return Path.of(System.getenv("APPDATA"), "commander");
        String x = System.getenv("XDG_CONFIG_HOME");
        return (x == null || x.isBlank() ? Path.of(home, ".config") : Path.of(x)).resolve("commander");
    }

    public static Path file(String name) { return dir.resolve(name); }
    public static void load() { ini = Ini.load(file("commander.ini")); }

    public static void save() throws IOException { ini.save(file("commander.ini")); }

    public static boolean flag(String key, boolean def) { return Boolean.parseBoolean(ini.get("options", key, String.valueOf(def))); }
    public static int num(String key, int def) {
        try { return Integer.parseInt(ini.get("options", key, String.valueOf(def)).trim()); } catch (NumberFormatException e) { return def; }
    }
    public static String str(String key, String def) { return ini.get("options", key, def); }
    public static void set(String key, Object v) { ini.put("options", key, v); }

    /** User version of a text file if present, otherwise the built-in one. */
    public static String text(String name) {
        try { if (Files.exists(file(name))) return Files.readString(file(name)); } catch (IOException ignored) { }
        return Objects.requireNonNullElse(Ini.resource(name), "");
    }

    /** Makes sure an editable copy of a built-in file exists and returns it. */
    public static Path editable(String name) throws IOException {
        Path p = file(name);
        if (!Files.exists(p)) {
            Files.createDirectories(dir);
            Files.writeString(p, Objects.requireNonNullElse(Ini.resource(name), ""));
        }
        return p;
    }

    // ---- input history ----
    private static Ini hist;
    private static final String SEP = "\u0001";

    private static Ini hist() { if (hist == null) hist = Ini.load(file("history")); return hist; }

    public static List<String> history(String name) {
        List<String> r = new ArrayList<>();
        Map<String, String> m = hist().sections.get(name);
        if (m != null) for (String s : m.getOrDefault("items", "").split(SEP)) if (!s.isEmpty()) r.add(s);
        return r;
    }

    public static void addHistory(String name, String v) {
        if (v == null || v.isBlank() || v.indexOf('\n') >= 0) return;
        List<String> l = history(name);
        l.remove(v);
        l.add(v);
        setHistory(name, l);
    }

    public static void setHistory(String name, List<String> l) {
        if (l.size() > 100) l = l.subList(l.size() - 100, l.size());
        hist().put(name, "items", String.join(SEP, l));
    }

    public static void saveHistory() {
        try { if (hist != null) hist.save(file("history")); } catch (IOException ignored) { }
    }
}
