package commander;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;

/** Ordered INI document used for settings, skins, key maps and file associations. */
public final class Ini {
    public final Map<String, Map<String, String>> sections = new LinkedHashMap<>();

    public static Ini parse(String text) {
        Ini ini = new Ini();
        Map<String, String> cur = ini.section("");
        for (String raw : text.split("\r?\n")) {
            String l = raw.strip();
            if (l.isEmpty() || l.startsWith("#")) continue;
            if (l.startsWith("[") && l.endsWith("]")) { cur = ini.section(l.substring(1, l.length() - 1).trim()); continue; }
            int e = l.indexOf('=', 1);
            if (e > 0) cur.put(l.substring(0, e).trim(), l.substring(e + 1).trim());
        }
        return ini;
    }

    public static Ini load(Path p) {
        try { return parse(Files.readString(p)); } catch (IOException | RuntimeException e) { return new Ini(); }
    }

    public static String resource(String name) {
        try (InputStream in = Ini.class.getResourceAsStream("/commander/" + name)) {
            return in == null ? null : new String(in.readAllBytes(), StandardCharsets.UTF_8);
        } catch (IOException e) { throw new UncheckedIOException(e); }
    }

    public Map<String, String> section(String n) { return sections.computeIfAbsent(n, k -> new LinkedHashMap<>()); }
    public String get(String s, String k, String def) { return sections.getOrDefault(s, Map.of()).getOrDefault(k, def); }
    public void put(String s, String k, Object v) { section(s).put(k, String.valueOf(v)); }

    /** Entries of the other document win. */
    public void merge(Ini o) { o.sections.forEach((s, m) -> section(s).putAll(m)); }

    public void save(Path p) throws IOException {
        StringBuilder sb = new StringBuilder();
        sections.forEach((s, m) -> {
            if (m.isEmpty()) return;
            if (!s.isEmpty()) sb.append('[').append(s).append("]\n");
            m.forEach((k, v) -> sb.append(k).append('=').append(v).append('\n'));
            sb.append('\n');
        });
        Files.createDirectories(p.getParent());
        Path tmp = p.resolveSibling(p.getFileName() + ".tmp");
        Files.writeString(tmp, sb);
        Files.move(tmp, p, StandardCopyOption.REPLACE_EXISTING);
    }
}
