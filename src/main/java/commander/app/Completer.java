package commander.app;

import commander.Config;
import commander.tui.Widgets.Completion;
import commander.vfs.*;
import java.io.*;
import java.util.*;

/** File, command, variable and user name completion. */
public final class Completer {
    private Completer() {}

    public static Completion complete(String text, int pos) {
        int s = pos;
        while (s > 0 && (" \t|&;<>()'\"".indexOf(text.charAt(s - 1)) < 0 || !Config.WINDOWS && s > 1 && text.charAt(s - 2) == '\\')) s--;
        String w = text.substring(s, pos);
        String before = text.substring(0, s).strip();
        boolean command = before.isEmpty() || before.endsWith("|") || before.endsWith("&") || before.endsWith(";");
        TreeSet<String> r = new TreeSet<>();
        if (w.startsWith("$") || Config.WINDOWS && w.startsWith("%")) {
            String sig = w.substring(0, 1), end = sig.equals("%") ? "%" : "";
            for (String k : System.getenv().keySet()) if (k.toLowerCase().startsWith(w.substring(1).toLowerCase())) r.add(sig + k + end);
            return new Completion(s, new ArrayList<>(r));
        }
        Completion f = files(text, pos, s);
        if (!command || w.indexOf('/') >= 0 || w.indexOf('\\') >= 0 || w.isEmpty()) return f;
        String path = System.getenv("PATH");
        if (path != null) for (String d : path.split(File.pathSeparator)) {
            String[] l = new File(d).list();
            if (l != null) for (String n : l) {
                if (Config.WINDOWS) { if (!n.toLowerCase().startsWith(w.toLowerCase()) || !n.toLowerCase().matches(".*\\.(exe|bat|cmd|com)")) continue; n = n.replaceFirst("\\.[^.]*$", ""); }
                else if (!n.startsWith(w)) continue;
                r.add(n + " ");
            }
        }
        r.addAll(f.items());
        return new Completion(s, new ArrayList<>(r));
    }

    /** Completes the whole field as a path. */
    public static Completion path(String text, int pos) { return files(text, pos, 0); }

    private static Completion files(String text, int pos, int s) {
        String w = text.substring(s, pos);
        int cut = Math.max(w.lastIndexOf('/'), Config.WINDOWS ? w.lastIndexOf('\\') : -1) + 1;
        String dir = w.substring(0, cut), pre = w.substring(cut);
        String plain = Config.WINDOWS ? pre : pre.replaceAll("\\\\(.)", "$1");
        List<String> r = new ArrayList<>();
        try {
            VPath d = dir.isEmpty() ? FileManager.cwd() : VfsManager.resolve(FileManager.cwd(), Config.WINDOWS ? dir : dir.replaceAll("\\\\(.)", "$1"));
            for (Entry e : d.list()) {
                if (!(Config.WINDOWS ? e.name.toLowerCase().startsWith(plain.toLowerCase()) : e.name.startsWith(plain))) continue;
                if (plain.isEmpty() && e.name.startsWith(".")) continue;
                String n = Config.WINDOWS || s == 0 ? e.name : e.name.replaceAll("([\\s'\"$&|;<>()*?\\[\\]\\\\`!])", "\\\\$1");
                r.add(n + (e.isDir() ? File.separator : ""));
            }
        } catch (IOException | RuntimeException ignored) { }
        Collections.sort(r);
        return new Completion(s + cut, r);
    }
}
