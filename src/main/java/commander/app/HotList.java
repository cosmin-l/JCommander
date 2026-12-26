package commander.app;

import commander.Config;
import commander.tui.*;
import commander.vfs.*;
import java.io.*;
import java.nio.file.*;
import java.util.*;

/** Named directories organized in groups. */
public final class HotList {
    private HotList() {}
    private static final class Node {
        String label, path; List<Node> kids; Node parent;
        Node(String l, String p, Node parent) { label = l; path = p; this.parent = parent; if (p == null) kids = new ArrayList<>(); }
    }
    private static Node root;

    /** File format: one item per line, tab indentation for groups, "label = path" for entries. */
    private static void load() {
        root = new Node("Hotlist", null, null);
        Path f = Config.file("hotlist");
        if (!Files.exists(f)) return;
        try {
            Node g = root;
            for (String l : Files.readAllLines(f)) {
                if (l.isBlank()) continue;
                int d = 0;
                while (d < l.length() && l.charAt(d) == '\t') d++;
                while (depth(g) > d) g = g.parent;
                String s = l.substring(d);
                int e = s.indexOf(" = ");
                Node n = e > 0 ? new Node(s.substring(0, e), s.substring(e + 3), g) : new Node(s, null, g);
                g.kids.add(n);
                if (n.kids != null) g = n;
            }
        } catch (IOException e) { Msg.error(e.getMessage()); }
    }

    private static int depth(Node n) { int d = 0; while (n.parent != null) { n = n.parent; d++; } return d; }

    private static void save() {
        StringBuilder sb = new StringBuilder();
        write(root, sb, 0);
        try { Files.createDirectories(Config.dir); Files.writeString(Config.file("hotlist"), sb); } catch (IOException e) { Msg.error(e.getMessage()); }
    }

    private static void write(Node g, StringBuilder sb, int d) {
        for (Node n : g.kids) { sb.append("\t".repeat(d)).append(n.label); if (n.path != null) sb.append(" = ").append(n.path); sb.append('\n'); if (n.kids != null) write(n, sb, d + 1); }
    }

    public static void add(VPath dir) {
        load();
        String l = Msg.input("Add to hotlist", "Label for " + Screen.fit(dir.toString(), 40) + ":", null, dir.toString());
        if (l == null || l.isBlank()) return;
        root.kids.add(new Node(l.replace(" = ", " - ").strip(), dir.toString(), root));
        save();
    }

    public static void show(FileManager fm) {
        load();
        Node g = root;
        int sel = 0;
        Node moving = null;
        while (true) {
            List<String> l = new ArrayList<>();
            if (g != root) l.add("/..");
            int off = l.size();
            for (Node n : g.kids) l.add(n.kids != null ? "/" + n.label : n.label);
            Node group = g;
            Form f = new Form(moving != null ? "Choose a place for: " + moving.label : "Directory hotlist", Math.min(76, Ui.scr.w - 2));
            Widgets.ListBox lb = f.list(l, sel, Math.max(4, Math.min(16, Ui.scr.h - 12)));
            f.live(() -> { int i = lb.sel - off; return i >= 0 && i < group.kids.size() && group.kids.get(i).path != null ? "Path: " + group.kids.get(i).path : ""; });
            if (moving != null) f.buttons("&Enter group", "&Insert here", "&Cancel");
            else f.buttons("Change &to", "&Add current", "&New entry", "New &group", "&Edit", "&Remove", "&Move", "&Up", "&Cancel");
            lb.enter = () -> f.d.close(0);
            f.d.keys = k -> { if (k.is("delete")) { f.d.close(5); return true; } if (k.is("left") && f.d.focus == lb) { f.d.close(7); return true; } if (k.is("right") && f.d.focus == lb) { f.d.close(0); return true; } return false; };
            int r = f.done().run();
            sel = lb.sel;
            int i = sel - off;
            Node n = i >= 0 && i < g.kids.size() ? g.kids.get(i) : null;
            if (r < 0) return;
            if (r == 0) {
                if (n == null) { if (g != root) { sel = 0; g = g.parent; } else if (g.kids.isEmpty()) return; continue; }
                if (n.kids != null) { g = n; sel = 0; continue; }
                if (moving != null) continue;
                fm.cdTo(n.path);
                return;
            }
            if (moving != null) {
                if (r != 1) return;
                for (Node x = g; x != null; x = x.parent) if (x == moving) { Msg.error("A group cannot be moved into itself"); return; }
                moving.parent.kids.remove(moving);
                moving.parent = g;
                g.kids.add(Math.max(0, Math.min(g.kids.size(), i)), moving);
                moving = null;
                save();
                continue;
            }
            switch (r) {
                case 1, 2 -> {
                    Form e = new Form("New hotlist entry", 60);
                    String d = r == 1 ? fm.active().dir.toString() : "";
                    Widgets.Input lab = e.input("Label:", null, d), p = e.input("Directory:", null, d);
                    e.buttons("&OK", "&Cancel");
                    if (e.ok() && !p.get().isBlank()) { g.kids.add(new Node(lab.get().isBlank() ? p.get() : lab.get().replace(" = ", " - "), p.get(), g)); save(); }
                }
                case 3 -> { String s = Msg.input("New hotlist group", "Name:", null, ""); if (s != null && !s.isBlank()) { g.kids.add(new Node(s.replace(" = ", " - "), null, g)); save(); } }
                case 4 -> {
                    if (n == null) continue;
                    Form e = new Form("Edit hotlist entry", 60);
                    Widgets.Input lab = e.input("Label:", null, n.label), p = n.path == null ? null : e.input("Directory:", null, n.path);
                    e.buttons("&OK", "&Cancel");
                    if (e.ok() && !lab.get().isBlank()) { n.label = lab.get().replace(" = ", " - "); if (p != null) n.path = p.get(); save(); }
                }
                case 5 -> { if (n != null && (!Config.flag("confirm_hotlist_delete", true) || Msg.confirm("Hotlist", "Remove \"" + n.label + "\"" + (n.kids != null && !n.kids.isEmpty() ? " with all its entries?" : "?")))) { g.kids.remove(n); save(); } }
                case 6 -> moving = n;
                case 7 -> { if (g != root) { g = g.parent; sel = 0; } }
                default -> { return; }
            }
        }
    }
}
