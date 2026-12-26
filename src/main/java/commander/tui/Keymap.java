package commander.tui;

import commander.*;
import java.util.*;

/** Key bindings: context, key name, action name. User bindings in keymap.ini override the defaults. */
public final class Keymap {
    private Keymap() {}
    private static final Map<String, Map<String, String>> byKey = new HashMap<>();
    private static final Map<String, Map<String, String>> byAction = new HashMap<>();

    /** Key map given on the command line, or null for the one in the configuration directory. */
    public static java.nio.file.Path file;

    public static void load() {
        byKey.clear(); byAction.clear();
        Ini ini = Ini.parse(Objects.requireNonNullElse(Ini.resource("keymap.ini"), ""));
        Ini user = Ini.load(file != null ? file : Config.file("keymap.ini"));
        user.sections.forEach((ctx, m) -> m.keySet().forEach(a -> ini.section(ctx).remove(a)));
        add(ini);
        add(user);                                          // last, so that user keys win
    }

    private static void add(Ini ini) {
        ini.sections.forEach((ctx, m) -> m.forEach((action, keys) -> {
            for (String k : keys.split("\\s*,\\s+|\\s+")) if (!k.isBlank()) {
                byKey.computeIfAbsent(ctx, c -> new HashMap<>()).put(k, action);
                byAction.computeIfAbsent(ctx, c -> new HashMap<>()).putIfAbsent(action, k);
            }
        }));
    }

    public static String action(String ctx, Key k) { return byKey.getOrDefault(ctx, Map.of()).get(k.name()); }

    public static String keysOf(String ctx, String action) {
        StringBuilder sb = new StringBuilder();
        byKey.getOrDefault(ctx, Map.of()).forEach((k, a) -> { if (a.equals(action)) sb.append(sb.length() > 0 ? " " : "").append(k); });
        return sb.toString();
    }

    public static String label(String ctx, String action) {
        String k = byAction.getOrDefault(ctx, Map.of()).get(action);
        if (k != null) return Key.label(k);
        k = byAction.getOrDefault(ctx + ":x", Map.of()).get(action);
        return k == null ? "" : "C-x " + Key.label(k);
    }
}
