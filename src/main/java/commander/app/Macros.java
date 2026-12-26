package commander.app;

import commander.Config;
import commander.tui.*;
import commander.vfs.*;
import java.io.*;
import java.nio.file.*;
import java.util.*;
import java.util.regex.*;

/** Percent macros, the user menu and file associations. */
public final class Macros {
    private Macros() {}

    /** Values of %b (block file), %c, %l, %i and %y while a menu of the editor runs, otherwise null. */
    private static Map<Character, String> editor;

    /** Shows the menu of the editor. It also works without file panels. */
    public static void editorMenu(FileManager fm, VPath file, Map<Character, String> values) {
        editor = values;
        try { menu(Config.text("menu.editor"), fm, file); } finally { editor = null; }
    }

    /** Expands macros. Returns null if the user cancelled a %{prompt}. */
    public static String expand(String cmd, FileManager fm, VPath file, boolean quote) {
        StringBuilder o = new StringBuilder();
        Panel a = fm == null ? null : fm.active(), p = fm == null ? null : fm.other();
        for (int i = 0; i < cmd.length(); i++) {
            char c = cmd.charAt(i);
            if (c != '%' || i + 1 >= cmd.length()) { o.append(c); continue; }
            char m = cmd.charAt(++i);
            boolean q = quote;
            if (m == '0' || m == '1') { if (i + 1 >= cmd.length()) break; q = m == '1'; m = cmd.charAt(++i); }
            if (m == '%') { o.append('%'); continue; }
            if (m == '{') {
                int e = cmd.indexOf('}', i);
                if (e < 0) { o.append("%{"); continue; }
                String v = Msg.input("Parameter", cmd.substring(i + 1, e), "param", "");
                if (v == null) return null;
                o.append(v);
                i = e;
                continue;
            }
            Panel t = Character.isUpperCase(m) ? p : a;
            if (editor != null && editor.containsKey(m)) { o.append(q(editor.get(m), q && m != 'i')); continue; }
            if (t == null) {
                if (file == null) continue;
                switch (m) { case 'f' -> o.append(q(file.isLocal() ? file.nio().toString() : "", q)); case 'p' -> o.append(q(file.name(), q)); case 'd' -> { if (file.parent() != null) o.append(q(file.parent().toString(), q)); } default -> { } }
                continue;
            }
            switch (Character.toLowerCase(m)) {
                case 'f', 'p' -> { VPath f = Character.isLowerCase(m) && file != null ? file : t.curPath(); if (f != null) try { o.append(q(m == 'p' || m == 'P' ? f.name() : VfsManager.localCopy(f).toString(), q)); } catch (IOException e) { Msg.error(e.getMessage()); return null; } }
                case 'x' -> { VPath f = file != null ? file : t.curPath(); if (f != null) { int d = f.name().lastIndexOf('.'); if (d > 0) o.append(q(f.name().substring(d + 1), q)); } }
                case 'b' -> { VPath f = file != null ? file : t.curPath(); if (f != null) { int d = f.name().lastIndexOf('.'); o.append(q(d > 0 ? f.name().substring(0, d) : f.name(), q)); } }
                case 'd' -> o.append(q(t.dir.toString(), q));
                case 't', 'u', 's' -> {
                    boolean only = Character.toLowerCase(m) != 's' || t.anyMarked();
                    StringJoiner j = new StringJoiner(" ");
                    if (only) { for (Entry e : t.files) if (e.marked) { j.add(q(e.name, q)); if (Character.toLowerCase(m) == 'u') e.marked = false; } }
                    else if (t.cur() != null) j.add(q(file != null && t == a ? file.name() : t.cur().name, q));
                    o.append(j);
                }
                case 'c', 'i', 'y', 'n', 'k', 'e' -> { }
                default -> o.append('%').append(m);
            }
        }
        return o.toString();
    }

    private static String q(String s, boolean q) { return q ? Shell.quote(s) : s; }

    // ---- user menu ----

    private record Item(char key, String title, List<String> cmd) {}

    /** Text of the menu that applies to a directory: a local one wins over the user's own file. */
    private static String menuText(FileManager fm) throws IOException {
        if (fm.active().dir.isLocal()) for (String n : new String[]{".commander.menu", ".mc.menu"}) { Path p = fm.active().dir.nio().resolve(n); if (Files.isRegularFile(p)) return Files.readString(p); }
        return Config.text(Config.WINDOWS ? "menu.windows" : "menu.unix");
    }

    public static void userMenu(FileManager fm) {
        String text;
        try { text = menuText(fm); } catch (IOException e) { Msg.error(e.getMessage()); return; }
        menu(text, fm, null);
    }

    private static void menu(String text, FileManager fm, VPath file) {
        List<Item> items = new ArrayList<>();
        int def = 0;
        boolean show = true, preselect = false, shellPat = true;
        Item cur = null;
        for (String l : text.split("\r?\n")) {
            if (l.startsWith("#") || l.isBlank()) { if (l.isBlank() && cur != null && !l.isEmpty()) cur.cmd.add(l); continue; }
            if (l.startsWith("shell_patterns=")) { shellPat = !l.endsWith("0"); continue; }
            char c = l.charAt(0);
            if (c == ' ' || c == '\t') { if (cur != null) cur.cmd.add(l.strip()); continue; }
            if (c == '+' || c == '=') {
                boolean r = condition(l.substring(1).replaceFirst("^[=+]", ""), fm, file, shellPat);
                boolean both = l.length() > 1 && (l.charAt(1) == '=' || l.charAt(1) == '+');
                if (c == '+' || both) show = r;
                if (c == '=' || both) preselect = r;
                cur = null;
                continue;
            }
            if (show) { if (preselect) def = items.size(); items.add(cur = new Item(c, l.substring(1).strip(), new ArrayList<>())); } else cur = null;
            show = true; preselect = false;
        }
        if (items.isEmpty()) { Msg.info("User menu", "No entry of the menu fits the current file"); return; }
        List<String> titles = new ArrayList<>();
        for (Item it : items) titles.add(it.key + "  " + it.title);
        Form f = new Form("User menu", Math.min(Ui.scr.w - 4, 10 + titles.stream().mapToInt(Screen::width).max().orElse(20)));
        Widgets.ListBox lb = f.list(titles, def, Math.min(titles.size(), Ui.scr.h - 6));
        lb.enter = () -> f.d.close(0);
        lb.search = false;
        f.d.keys = k -> { if (k.printable()) for (int i = 0; i < items.size(); i++) if (items.get(i).key == k.ch()) { lb.sel = i; f.d.close(0); return true; } return false; };
        if (f.done().run() != 0) return;
        runScript(items.get(lb.sel).cmd, fm, file);
    }

    /** Runs menu commands; "cd" as the only command changes the panel directory. */
    static void runScript(List<String> cmd, FileManager fm, VPath file) {
        if (cmd.isEmpty()) return;
        if (fm != null && cmd.size() == 1 && cmd.get(0).startsWith("cd ")) { String d = expand(cmd.get(0).substring(3), fm, file, false); if (d != null) fm.cdTo(d); return; }
        String x = expand(String.join("\n", cmd), fm, file, true);
        if (x == null) return;
        try {
            boolean win = Config.WINDOWS;
            Path t = Files.createTempFile("cmdr", win ? ".cmd" : ".sh");
            Files.writeString(t, win ? "@echo off\r\n" + x.replace("\n", "\r\n") + "\r\n" : x + "\n");
            t.toFile().deleteOnExit();
            if (editor != null) { captured(t, file); return; }
            fm.execute(win ? Shell.invoke(t.toString()) : "/bin/sh " + Shell.quote(t.toString()));
        } catch (IOException e) { Msg.error(e.getMessage()); }
    }

    /** Scripts of the editor work on files; whatever they print is shown afterwards. */
    private static void captured(Path script, VPath file) throws IOException {
        File dir = file != null && file.isLocal() && file.parent() != null ? file.parent().file() : new File(System.getProperty("user.dir"));
        ProcessBuilder pb = Config.WINDOWS ? new ProcessBuilder("cmd.exe", "/d", "/c", script.toString()) : new ProcessBuilder("/bin/sh", script.toString());
        pb.environment().put("CMDR_BLOCK", editor.getOrDefault('b', ""));
        Process p = pb.directory(dir).redirectErrorStream(true).start();
        p.getOutputStream().close();
        String out = new String(p.getInputStream().readAllBytes(), Config.WINDOWS ? System.getProperty("native.encoding", "UTF-8") : "UTF-8").strip();
        int code;
        try { code = p.waitFor(); } catch (InterruptedException e) { throw new InterruptedIOException(); }
        if (!out.isEmpty() || code != 0) Msg.query("User menu", (code != 0 ? "Exit code " + code + "\n" : "") + (out.length() > 1500 ? out.substring(0, 1500) + "..." : out), code != 0, "&OK");
    }

    static boolean condition(String s, FileManager fm, boolean shellPat) { return condition(s, fm, null, shellPat); }

    /** Evaluates "f *.c | t d & ! x ..." conditions from left to right. */
    static boolean condition(String s, FileManager fm, VPath file, boolean shellPat) {
        String[] t = s.strip().split("\\s+");
        boolean r = true;
        char op = '&';
        for (int i = 0; i < t.length; ) {
            if (t[i].equals("&") || t[i].equals("|") || t[i].equals("&&") || t[i].equals("||")) { op = t[i++].charAt(0); continue; }
            boolean neg = false;
            String c = t[i++];
            while (c.startsWith("!")) { neg = !neg; c = c.substring(1); if (c.isEmpty() && i < t.length) c = t[i++]; }
            String arg = i < t.length && !c.isEmpty() ? t[i++] : "";
            boolean v = false;
            if (!c.isEmpty()) {
                Panel p = fm == null ? null : Character.isUpperCase(c.charAt(0)) ? fm.other() : fm.active();
                Entry e = file != null ? new Entry(file.name()) : p == null ? null : p.cur();
                try {
                    v = switch (Character.toLowerCase(c.charAt(0))) {
                        case 'f' -> e != null && Mask.compile(arg, shellPat, true).matcher(e.name).find();
                        case 'y' -> editor != null && Mask.compile(arg, shellPat, false).matcher(editor.getOrDefault('y', "")).find();
                        case 'd' -> p != null && Mask.compile(arg, shellPat, true).matcher(p.dir.toString()).find();
                        case 't' -> e != null && p != null && type(arg, e, p);
                        case 'x' -> Files.isExecutable(Path.of(arg));
                        case 'u' -> arg.equals(System.getProperty("user.name"));
                        default -> false;
                    };
                } catch (RuntimeException x) { v = false; }
            }
            v ^= neg;
            r = op == '&' ? r && v : r || v;
        }
        return r;
    }

    private static boolean type(String t, Entry e, Panel p) {
        for (char c : t.toCharArray()) if (switch (c) {
            case 'n' -> !e.isDir(); case 'r' -> e.isRegular(); case 'd' -> e.isDir(); case 'l' -> e.isLink(); case 'x' -> e.isExec(); case 't' -> p.anyMarked();
            case 'c' -> (e.mode & Entry.S_IFMT) == Entry.S_IFCHR; case 'b' -> (e.mode & Entry.S_IFMT) == Entry.S_IFBLK; case 'f' -> (e.mode & Entry.S_IFMT) == Entry.S_IFIFO; case 's' -> (e.mode & Entry.S_IFMT) == Entry.S_IFSOCK;
            default -> false;
        }) return true;
        return false;
    }

    // ---- file associations ----

    /** Finds the command for Open, View or Edit in ext.ini, or null. */
    public static String association(VPath file, Entry e, String action) {
        commander.Ini ini = commander.Ini.parse(Config.text("ext.ini"));
        if (isUrlOnly(file)) return null;
        String type = null;
        for (Map.Entry<String, Map<String, String>> s : ini.sections.entrySet()) {
            Map<String, String> m = s.getValue();
            boolean hit = false, any = false;
            String n = e.name;
            for (String k : new String[]{"Shell", "Regex", "Directory", "Type"}) {
                String v = m.get(k);
                if (v == null) continue;
                boolean ic = Boolean.parseBoolean(m.getOrDefault(k + "IgnoreCase", Config.WINDOWS ? "true" : "false")), r;
                try {
                    r = switch (k) {
                        case "Shell" -> v.startsWith(".") ? (ic ? n.toLowerCase().endsWith(v.toLowerCase()) : n.endsWith(v)) : ic ? n.equalsIgnoreCase(v) : n.equals(v);
                        case "Regex" -> !e.isDir() && Pattern.compile(v, ic ? Pattern.CASE_INSENSITIVE : 0).matcher(n).find();
                        case "Directory" -> e.isDir() && Pattern.compile(v).matcher(file.toString()).find();
                        default -> { if (type == null) type = fileType(file); yield Pattern.compile(v, ic ? Pattern.CASE_INSENSITIVE : 0).matcher(type).find(); }
                    };
                } catch (PatternSyntaxException x) { r = false; }
                hit = any ? hit && r : r;
                any = true;
            }
            if (!hit) continue;
            String inc = m.get("Include");
            String c = m.get(action);
            if (c == null && inc != null) c = ini.get("Include/" + inc, action, null);
            if (c != null) return c.isBlank() ? null : c;
        }
        return null;
    }

    /** Programs cannot read names of the package lists, their entries are plain text. */
    private static boolean isUrlOnly(VPath f) { return f.fs() instanceof CommandFs c && c.origin() == null; }

    private static String fileType(VPath f) {
        if (!f.isLocal() || ExternalFs.which("file") == null) return "";
        try { Process p = new ProcessBuilder("file", "-bL", f.nio().toString()).redirectErrorStream(true).start(); return new String(p.getInputStream().readAllBytes()).trim(); } catch (IOException e) { return ""; }
    }
}
