package commander.app;

import commander.Config;
import commander.tui.*;
import commander.vfs.*;
import java.io.*;
import java.util.*;

/** Expandable directory tree, used inside a panel and in the tree dialog. */
public final class TreePane {
    private static final class Node {
        final VPath path; final Node parent; final int depth;
        List<Node> kids; boolean open;
        Node(VPath p, Node parent) { path = p; this.parent = parent; depth = parent == null ? 0 : parent.depth + 1; }
    }

    private final Panel owner;
    private Node root;
    private final List<Node> vis = new ArrayList<>();
    private int sel, top, rows = 10;
    private String typed = "";
    /** The other panel follows the cursor. */
    public boolean dynamic;

    public TreePane(Panel owner) { this.owner = owner; reveal(owner.dir); }

    public VPath current() { return vis.isEmpty() ? owner.dir : vis.get(sel).path; }

    private void expand(Node n) {
        if (n.kids == null) {
            n.kids = new ArrayList<>();
            boolean hidden = Config.flag("show_hidden", true);
            try {
                List<Entry> l = n.path.list();
                l.sort(Comparator.comparing(e -> e.name, String.CASE_INSENSITIVE_ORDER));
                for (Entry e : l) if (e.isRealDir() && (hidden || !e.isHidden())) n.kids.add(new Node(n.path.child(e.name), n));
            } catch (IOException | RuntimeException ignored) { }
        }
        n.open = true;
    }

    public void reveal(VPath p) {
        Deque<VPath> chain = new ArrayDeque<>();
        for (VPath q = p; q != null && q.fs() == p.fs(); q = q.fs().parent(q.path()) == null ? null : new VPath(q.fs(), q.fs().parent(q.path()))) chain.push(q);
        if (root == null || !root.path.same(chain.peek())) root = new Node(chain.peek(), null);
        chain.pop();
        Node n = root;
        expand(n);
        while (!chain.isEmpty()) {
            VPath q = chain.pop();
            Node next = null;
            for (Node k : n.kids) if (k.path.same(q)) next = k;
            if (next == null) { next = new Node(q, n); n.kids.add(next); }
            n = next;
            if (!chain.isEmpty()) expand(n);
        }
        rebuild(n);
    }

    private void rebuild(Node focus) { vis.clear(); add(root); sel = Math.max(0, vis.indexOf(focus)); }
    private void add(Node n) { vis.add(n); if (n.open && n.kids != null) for (Node k : n.kids) add(k); }

    public void rescan() { Node n = vis.get(sel); n.kids = null; expand(n); rebuild(n); }

    public boolean key(Key k) {
        String was = typed;
        typed = "";
        Node n = vis.get(sel);
        switch (k.name()) {
            case "up", "ctrl-p", "wheel-up" -> sel = Math.max(0, sel - 1);
            case "down", "ctrl-n", "wheel-down" -> sel = Math.min(vis.size() - 1, sel + 1);
            case "pgup", "alt-v" -> sel = Math.max(0, sel - rows + 1);
            case "pgdn", "ctrl-v" -> sel = Math.min(vis.size() - 1, sel + rows - 1);
            case "home", "alt-<" -> sel = 0;
            case "end", "alt->" -> sel = vis.size() - 1;
            case "right" -> { if (!n.open) { expand(n); rebuild(n); } else if (!n.kids.isEmpty()) sel++; }
            case "left" -> { if (n.open && n.kids != null && !n.kids.isEmpty()) { n.open = false; rebuild(n); } else if (n.parent != null) sel = vis.indexOf(n.parent); }
            case "f3" -> { if (n.parent != null) { n.parent.kids.remove(n); rebuild(n.parent); } }
            case "ctrl-r", "f2" -> rescan();
            default -> {
                if (!k.printable()) return false;
                typed = was + Character.toString(k.ch()).toLowerCase();
                for (int i = 0; i < vis.size(); i++) { int j = (sel + i) % vis.size(); if (vis.get(j).path.name().toLowerCase().startsWith(typed)) { sel = j; return true; } }
                typed = "";
                return false;
            }
        }
        return true;
    }

    public boolean click(int row) { if (top + row < vis.size() && row >= 0) { sel = top + row; return true; } return false; }

    public void draw(Screen s, int x, int y, int w, int h, boolean active) {
        rows = Math.max(1, h - 2);
        sel = Math.min(sel, vis.size() - 1);
        if (sel < top) top = sel;
        if (sel >= top + rows) top = sel - rows + 1;
        top = Math.max(0, Math.min(top, Math.max(0, vis.size() - rows)));
        long def = Skin.get("core._default_");
        for (int r = 0; r < rows; r++) {
            s.cell(x, y + r, w, "", def);
            int i = top + r;
            if (i >= vis.size()) continue;
            Node n = vis.get(i);
            StringBuilder p = new StringBuilder();
            for (Node q = n; q.parent != null; q = q.parent) {
                boolean last = q.parent.kids.indexOf(q) == q.parent.kids.size() - 1;
                p.insert(0, q == n ? last ? "└──" : "├──" : last ? "   " : "│  ");
            }
            int e = s.text(x + 1, y + r, p.toString(), def, w - 2);
            s.text(e, y + r, " " + (n.parent == null ? n.path.toString() : n.path.name()) + " ", Skin.get(i == sel ? active ? "core.selected" : "core.reverse" : "core._default_"), Math.max(0, x + w - e));
        }
        s.hline(x, y + h - 2, w, def);
        s.cell(x, y + h - 1, w, (dynamic ? "*" : " ") + Screen.fit(current().toString(), w - 2), def);
    }

    /** Modal tree; returns the chosen directory or null. */
    public static VPath choose(String title, Panel p) {
        TreePane t = new TreePane(p);
        int w = Math.min(70, Ui.scr.w - 6), h = Ui.scr.h - 6;
        Dialog d = new Dialog(title, w, h) {
            @Override public void draw(Screen s) { super.draw(s); t.draw(s, left() + 2, top() + 1, w - 4, h - 2, true); }
        };
        d.keys = k -> {
            if (k.is("enter")) { d.close(0); return true; }
            if (k.isMouse() && k.name().startsWith("mouse-d")) { t.click(k.y() - d.top() - 1); if (k.is("mouse-double")) d.close(0); return true; }
            return t.key(k);
        };
        return d.run() == 0 ? t.current() : null;
    }
}
