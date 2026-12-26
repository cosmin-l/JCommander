package commander.app;

import commander.*;
import commander.tui.*;
import commander.vfs.*;
import java.io.*;
import java.util.*;
import java.util.regex.Pattern;

/** One file panel: directory listing, tree, information or quick view. */
public final class Panel {
    public enum Kind { LISTING, TREE, INFO, QUICK }
    public static final String[] SORTS = {"name", "version", "extension", "size", "mtime", "atime", "ctime", "inode", "unsorted"};
    public static final String FULL = "half type name | size | mtime", BRIEF = "half 2 type name",
        LONG = "full perm space nlink space owner space group space size space mtime space name";

    public final int index;
    public VPath dir;
    public List<Entry> files = new ArrayList<>();
    public int sel, top;
    public Kind kind = Kind.LISTING;
    /** full, brief, long or user. */
    public String mode = "full";
    public int briefColumns = 2;
    public String userFormat = "half type name | size:7 | perm";
    /** Fields of the mini status line, or empty for the standard one. */
    public String miniFormat = "";
    /** Screen columns of the header fields after drawing: start, end. */
    private final List<int[]> headAt = new ArrayList<>();
    private final List<String> headField = new ArrayList<>();
    public String sort = "name";
    public boolean reverse, caseSens = !Config.WINDOWS, execFirst, panelized;
    public String filter = "";
    public boolean filterShell = true, filterCase, filterFilesOnly = true;
    public String charset = "";
    /** Active quick search text or null. */
    public String search;
    public TreePane tree;
    public final List<VPath> history = new ArrayList<>();
    public int hpos = -1;
    private int visRows = 10, visCols = 1;
    int x, y, w, h;
    private long[] space;
    private long loadedStamp;
    private Object quickView;
    private String quickPath = "";

    public Panel(int index, VPath dir) { this.index = index; this.dir = dir; }

    public Entry cur() { return kind != Kind.LISTING || files.isEmpty() ? null : files.get(Math.min(sel, files.size() - 1)); }
    public VPath curPath() { Entry e = cur(); return e == null ? null : path(e); }
    public VPath path(Entry e) {
        if (e.isUp()) { VPath p = dir.parent(); return p == null ? dir : p; }
        return panelized && e.name.startsWith("/") || panelized && e.name.matches("[A-Za-z]:.*") ? VPath.local(e.name) : dir.child(e.name.startsWith("./") ? e.name.substring(2) : e.name);
    }

    /** Marked files, or the current one. The ".." entry is never included. */
    public List<Entry> selection(boolean onlyCurrent) {
        List<Entry> r = new ArrayList<>();
        if (!onlyCurrent) for (Entry e : files) if (e.marked) r.add(e);
        if (r.isEmpty() && cur() != null && !cur().isUp()) r.add(cur());
        return r;
    }

    public boolean anyMarked() { for (Entry e : files) if (e.marked) return true; return false; }

    // ---- loading ----

    /** Changes the directory; the panel stays unchanged if the new one cannot be read. */
    public boolean cd(VPath d, String focus, boolean record) {
        try {
            List<Entry> l = d.list();
            dir = d; panelized = false; search = null;
            if (kind == Kind.TREE && tree != null) tree.reveal(d);
            sel = top = 0;
            install(l);
            sel = 0;
            if (focus != null) focus(focus);
            if (record && (hpos < 0 || !history.get(hpos).equals(d))) {
                while (history.size() > hpos + 1) history.remove(history.size() - 1);
                history.add(d);
                if (history.size() > 100) history.remove(0);
                hpos = history.size() - 1;
            }
            return true;
        } catch (IOException | RuntimeException e) {
            Msg.error("Cannot open directory\n" + d + "\n" + (e instanceof Exception x ? FileJob.reason(x) : ""));
            return false;
        }
    }

    public boolean cd(VPath d) {
        String focus = null;
        VPath p = dir;
        if (d != null && (p.startsWith(d) && !p.same(d) || p.parent() != null && p.parent().same(d))) {
            VPath c = p;
            while (c.parent() != null && !c.parent().same(d)) c = c.parent();
            focus = c.parent() != null && c.fs() == c.parent().fs() ? c.name() : c.fs().origin() != null ? c.fs().origin().name() : null;
        }
        return d != null && cd(d, focus, true);
    }

    public void goHistory(int d) {
        int n = hpos + d;
        if (n < 0 || n >= history.size()) return;
        if (cd(history.get(n), null, false)) hpos = n;
    }

    /** Reads the directory again and keeps marks and the cursor. */
    public void reload() {
        if (dir == null) return;
        Entry c = cur();
        int old = sel;
        Map<String, Entry> before = new HashMap<>();
        for (Entry e : files) before.put(e.name, e);
        List<Entry> l;
        if (panelized) {
            l = new ArrayList<>();
            for (Entry e : files) if (!e.isUp()) try { Entry n = path(e).stat(false); n.name = e.name; l.add(n); } catch (IOException ignored) { }
        } else while (true) {
            try { l = dir.list(); break; }
            catch (IOException | RuntimeException e) {
                VPath p = dir.parent();
                if (p == null) { l = new ArrayList<>(); break; }
                dir = p;
            }
        }
        install(l);
        for (Entry e : files) { Entry b = before.get(e.name); if (b != null) { e.marked = b.marked; if (b.mtime == e.mtime) e.dirSize = b.dirSize; } }
        sel = Math.max(0, Math.min(old, files.size() - 1));
        if (c != null) focus(c.name);
        quickPath = "";
    }

    private void install(List<Entry> l) {
        boolean hidden = Config.flag("show_hidden", true), backup = Config.flag("show_backup", true);
        Pattern p = null;
        if (!filter.isEmpty()) try { p = Mask.compile(filter, filterShell, filterCase); } catch (RuntimeException ignored) { }
        files = new ArrayList<>();
        for (Entry e : l) {
            if (!panelized) {
                if (!hidden && e.isHidden()) continue;
                if (!backup && e.name.endsWith("~")) continue;
                if (p != null && !(filterFilesOnly && e.isDir()) && !p.matcher(e.name).find()) continue;
            }
            files.add(e);
        }
        if (panelized || dir.parent() != null) { Entry up = Entry.dir(".."); try { up.mtime = dir.stat(true).mtime; } catch (IOException | RuntimeException ignored) { } files.add(up); }
        sort();
        space = Config.flag("free_space", true) ? dir.fs().space(dir.path()) : null;
        loadedStamp = stamp();
    }

    private long stamp() { try { return dir.isLocal() ? dir.file().lastModified() : 0; } catch (RuntimeException e) { return 0; } }

    /** Notices changes made by other programs when auto refresh is on. */
    public boolean poll() {
        if (kind != Kind.LISTING || panelized || !dir.isLocal() || !Config.flag("auto_refresh", true)) return false;
        long s = stamp();
        if (s == loadedStamp || s == 0) return false;
        reload();
        return true;
    }

    public void panelize(List<Entry> l) { panelized = true; kind = Kind.LISTING; sel = top = 0; install(l); sel = 0; }

    public void sort() {
        Entry c = files.isEmpty() ? null : files.get(Math.max(0, Math.min(sel, files.size() - 1)));
        Comparator<Entry> byName = comparator("name");
        Comparator<Entry> k = comparator(sort);
        if (!sort.equals("name") && !sort.equals("unsorted")) k = k.thenComparing(byName);
        if (reverse) k = k.reversed();
        boolean mix = Config.flag("mix_files", false);
        Comparator<Entry> f = Comparator.comparing((Entry e) -> !e.isUp());
        if (!mix) f = f.thenComparing(e -> !e.isDir());
        if (execFirst) f = f.thenComparing(e -> !e.isExec());
        files.sort(f.thenComparing(k));
        if (c != null) { int i = files.indexOf(c); if (i >= 0) sel = i; }
    }

    private Comparator<Entry> comparator(String s) {
        Comparator<String> str = caseSens ? Comparator.naturalOrder() : String.CASE_INSENSITIVE_ORDER.thenComparing(Comparator.naturalOrder());
        return switch (s) {
            case "version" -> (a, b) -> versionCompare(a.name, b.name);
            case "extension" -> Comparator.comparing(Entry::ext, str);
            case "size" -> Comparator.comparingLong((Entry e) -> e.isDir() ? Math.max(0, e.dirSize) : e.size).reversed();
            case "mtime" -> Comparator.comparingLong((Entry e) -> e.mtime).reversed();
            case "atime" -> Comparator.comparingLong((Entry e) -> e.atime).reversed();
            case "ctime" -> Comparator.comparingLong((Entry e) -> e.ctime).reversed();
            case "inode" -> Comparator.comparingLong(e -> e.ino);
            case "unsorted" -> (a, b) -> 0;
            default -> Comparator.comparing(e -> e.name, str);
        };
    }

    /** Orders embedded numbers by value: a9 before a10. */
    static int versionCompare(String a, String b) {
        int i = 0, j = 0;
        while (i < a.length() && j < b.length()) {
            char c = a.charAt(i), d = b.charAt(j);
            if (Character.isDigit(c) && Character.isDigit(d)) {
                int s = i, t = j;
                while (i < a.length() && Character.isDigit(a.charAt(i))) i++;
                while (j < b.length() && Character.isDigit(b.charAt(j))) j++;
                String m = a.substring(s, i).replaceFirst("^0+(?=.)", ""), n = b.substring(t, j).replaceFirst("^0+(?=.)", "");
                int r = m.length() != n.length() ? m.length() - n.length() : m.compareTo(n);
                if (r != 0) return r;
            } else { if (c != d) return c - d; i++; j++; }
        }
        return (a.length() - i) - (b.length() - j);
    }

    public boolean focus(String name) {
        for (int i = 0; i < files.size(); i++) if (files.get(i).name.equals(name)) { sel = i; return true; }
        return false;
    }

    // ---- keys ----

    public void move(int to) { sel = Math.max(0, Math.min(files.size() - 1, to)); }
    public int pageSize() { return Math.max(1, visRows * visCols); }
    public int topIndex() { return top; }

    public void mark(int dir) {
        Entry e = cur();
        if (e == null) return;
        if (!e.isUp()) e.marked = !e.marked;
        if (dir != 0 && Config.flag("mark_moves_down", true) || dir < 0) move(sel + dir);
    }

    public boolean handle(Key k) {
        if (kind == Kind.TREE) return tree.key(k);
        if (kind == Kind.QUICK && quickView instanceof commander.view.Viewer v) { v.handleEmbedded(k); return true; }
        if (kind != Kind.LISTING) return false;
        if (search != null && searchKey(k)) return true;
        int page = pageSize();
        switch (k.name()) {
            case "up", "ctrl-p" -> move(sel - 1);
            case "down", "ctrl-n" -> move(sel + 1);
            case "pgup", "alt-v" -> { move(sel - page + 1); top = Math.max(0, top - page + 1); }
            case "pgdn", "ctrl-v" -> { move(sel + page - 1); top += page - 1; }
            case "home", "alt-<", "ctrl-home" -> move(0);
            case "end", "alt->", "ctrl-end" -> move(files.size() - 1);
            case "left", "right" -> {
                boolean l = k.is("left");
                if (visCols > 1) { move(sel + (l ? -visRows : visRows)); return true; }
                return false;
            }
            case "alt-g" -> move(top);
            case "alt-r" -> move(top + Math.min(files.size() - top, page) / 2);
            case "alt-j" -> move(top + page - 1);
            case "insert", "ctrl-t" -> mark(1);
            case "shift-up" -> mark(-1);
            case "shift-down" -> mark(1);
            default -> { return false; }
        }
        return true;
    }

    private boolean searchKey(Key k) {
        if (k.is("ctrl-s") || k.is("alt-s")) { find(search, sel + 1); return true; }
        if (k.is("backspace")) { if (!search.isEmpty()) search = search.substring(0, search.length() - 1); find(search, 0); return true; }
        if (k.printable()) {
            String s = search + Character.toString(k.ch());
            if (find(s, sel) || find(s, 0)) search = s;
            return true;
        }
        search = null;
        return k.is("esc");
    }

    private boolean find(String s, int from) {
        Pattern p;
        boolean cs = Config.flag("quick_search_case", false);
        try { p = Pattern.compile("^" + Mask.toRegex(s, false), cs ? 0 : Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE); } catch (RuntimeException e) { return false; }
        for (int n = 0; n < files.size(); n++) {
            int i = (from + n) % files.size();
            if (p.matcher(files.get(i).name).find()) { sel = i; return true; }
        }
        return false;
    }

    /** Index of the entry at a screen position or -1. */
    public int hit(int mx, int my) {
        int r = my - y - 2;
        if (kind != Kind.LISTING || r < 0 || r >= visRows || mx <= x || mx >= x + w - 1) return -1;
        int c = Math.min(visCols - 1, (mx - x - 1) * visCols / Math.max(1, w - 2));
        int i = top + c * visRows + r;
        return i < files.size() ? i : -1;
    }

    // ---- drawing ----

    record Col(String field, int width, boolean expand) {}

    String format() { return switch (mode) { case "brief" -> "half " + briefColumns + " type name"; case "long" -> LONG; case "user" -> userFormat; default -> FULL; }; }
    public boolean wantsFullWidth() { return kind == Kind.LISTING && format().startsWith("full"); }

    private static int defWidth(String f) {
        return switch (f) {
            case "type", "mark", "space", "|" -> 1; case "name" -> 12; case "size", "bsize" -> 7; case "mtime", "atime", "ctime" -> 12;
            case "perm" -> 10; case "mode" -> 6; case "nlink" -> 3; case "inode" -> 10; case "nuid", "ngid" -> 5; case "owner", "group" -> 8; default -> 0;
        };
    }

    private static List<Col> parse(String fmt, int[] columns) {
        List<Col> r = new ArrayList<>();
        String[] t = fmt.trim().split("[\\s,]+");
        columns[0] = 1;
        for (int i = 0; i < t.length; i++) {
            if (i == 0 && (t[0].equals("half") || t[0].equals("full"))) continue;
            if (t[i].matches("[1-9]") && i == 1) { columns[0] = Integer.parseInt(t[i]); continue; }
            String[] p = t[i].split(":");
            int dw = defWidth(p[0]);
            if (dw == 0) continue;
            boolean ex = p[0].equals("name");
            if (p.length > 1) { ex = p[1].endsWith("+"); try { dw = Integer.parseInt(p[1].replace("+", "")); } catch (NumberFormatException ignored) { } }
            r.add(new Col(p[0], dw, ex));
        }
        if (r.isEmpty()) r.add(new Col("name", 12, true));
        return r;
    }

    public static boolean validFormat(String f) {
        for (String t : f.trim().split("[\\s,]+")) if (!t.matches("half|full|[1-9]") && defWidth(t.split(":")[0]) == 0) return false;
        return true;
    }

    private String value(String f, Entry e) {
        return switch (f) {
            case "type" -> e.isUp() ? "/" : String.valueOf(e.typeChar());
            case "mark" -> e.marked ? "*" : " ";
            case "size" -> e.isUp() ? "UP--DIR" : e.isDir() && e.dirSize < 0 ? e.isLink() ? "~DIR" : "SUB-DIR" : Fmt.size(e.isDir() ? e.dirSize : e.size);
            case "bsize" -> e.isDir() ? "SUB-DIR" : Fmt.size(e.size);
            case "mtime" -> Fmt.shortDate(e.mtime); case "atime" -> Fmt.shortDate(e.atime); case "ctime" -> Fmt.shortDate(e.ctime);
            case "perm" -> Entry.permString(e.mode); case "mode" -> String.format("%06o", e.mode);
            case "nlink" -> "" + e.nlink; case "inode" -> "" + e.ino; case "nuid" -> "" + e.uid; case "ngid" -> "" + e.gid;
            case "owner" -> e.owner; case "group" -> e.group;
            default -> "";
        };
    }

    private static final Map<String, String> TITLES = Map.ofEntries(Map.entry("name", "Name"), Map.entry("size", "Size"), Map.entry("bsize", "Size"), Map.entry("mtime", "Modify time"),
        Map.entry("atime", "Access time"), Map.entry("ctime", "Change time"), Map.entry("perm", "Permission"), Map.entry("mode", "Mode"), Map.entry("nlink", "Nl"),
        Map.entry("inode", "Inode"), Map.entry("nuid", "UID"), Map.entry("ngid", "GID"), Map.entry("owner", "Owner"), Map.entry("group", "Group"));

    public void draw(Screen s, int x, int y, int w, int h, boolean active, Panel other) {
        this.x = x; this.y = y; this.w = w; this.h = h;
        long def = Skin.get("core._default_"), title = Skin.get(active ? "core.reverse" : "core._default_");
        s.fill(x, y, w, h, ' ', def);
        s.box(x, y, w, h, def, Skin.doubleLines);
        boolean mini = Config.flag("mini_status", true) && kind == Kind.LISTING;
        String t = switch (kind) { case TREE -> "Tree"; case INFO -> "Information"; case QUICK -> "Quick view"; default -> panelized ? "Search results" : shortPath(); };
        t = " " + Screen.fit(t, w - 12) + " ";
        s.text(x + 3, y, t, title);
        if (kind == Kind.LISTING) {
            s.text(x + 1, y, "<", def); s.text(x + w - 5, y, ".[" + "^" + "]", def); s.text(x + w - 2, y, ">", def);
            if (!filter.isEmpty()) { String f = " " + Screen.cut(filter, 10) + " "; s.text(x + w - 6 - f.length(), y, f, def); }
        }
        switch (kind) {
            case TREE -> { tree.draw(s, x + 1, y + 1, w - 2, h - 2, active); return; }
            case INFO -> { drawInfo(s, other); return; }
            case QUICK -> { drawQuick(s, other); return; }
            default -> { }
        }
        int[] cols = {1};
        List<Col> layout = parse(format(), cols);
        visCols = Math.min(cols[0], Math.max(1, (w - 2) / 6));
        visRows = Math.max(1, h - 3 - (mini ? 2 : 0));
        int page = visCols * visRows;
        sel = Math.max(0, Math.min(sel, files.size() - 1));
        if (visCols > 1 || files.size() <= page) top = Math.min(top, Math.max(0, files.size() - page));
        top = Math.max(0, Math.min(top, Math.max(0, files.size() - page)));
        if (sel < top) top = sel;
        if (sel >= top + page) top = sel - page + 1;
        if (Config.flag("center_scroll", false) && files.size() > page) top = Math.max(0, Math.min(files.size() - page, sel - page / 2));
        headAt.clear(); headField.clear();

        for (int c = 0; c < visCols; c++) {
            int cx = x + 1 + c * (w - 1) / visCols, ce = x + 1 + (c + 1) * (w - 1) / visCols - 1;
            if (c < visCols - 1) s.vline(ce, y + 1, visRows + 1, def);
            int width = ce - cx, fixed = 0, exp = 0;
            for (Col k : layout) { if (k.expand) exp++; else fixed += k.width; }
            // columns that do not fit are dropped from the right end
            List<Col> l = new ArrayList<>(layout);
            while (l.size() > 2 && fixed + exp * 8 > width) { Col d = l.remove(l.size() - 1); if (d.expand) { exp--; } else fixed -= d.width; if (exp == 0) { l.add(d); break; } }
            int left = Math.max(0, width - fixed), px = cx;
            int[] ws = new int[l.size()];
            for (int i = 0; i < ws.length; i++) ws[i] = l.get(i).width;
            for (int i = 0, rem = left, cnt = exp; i < ws.length; i++) if (l.get(i).expand) { ws[i] = rem / cnt; rem -= ws[i]; cnt--; }
            for (int i = 0; i < l.size(); i++) {
                String ft = TITLES.getOrDefault(l.get(i).field, "");
                if (l.get(i).field.equals("|")) s.vline(px, y + 1, visRows + 1, def);
                else {
                    boolean so = ft.toLowerCase().startsWith(sort.substring(0, 1)) && (l.get(i).field.equals(sort) || sort.equals("name") && l.get(i).field.equals("name"));
                    String hd = (so ? reverse ? "'" : "." : "") + (so ? sort.charAt(0) + " " : "") + ft;
                    if (Screen.width(hd) > ws[i]) hd = ft;
                    int pad = Math.max(0, (ws[i] - hd.length()) / 2);
                    s.text(px + pad, y + 1, hd, Skin.get("core.header"), ws[i] - pad);
                    headAt.add(new int[]{px, px + ws[i]}); headField.add(l.get(i).field);
                }
                px += ws[i];
            }
            for (int r = 0; r < visRows; r++) {
                int n = top + c * visRows + r;
                if (n >= files.size()) break;
                Entry e = files.get(n);
                boolean on = n == sel && active;
                long a = Skin.get(on ? e.marked ? "core.markselect" : "core.selected" : e.marked ? "core.marked" : "core._default_");
                if (!e.marked && Config.flag("highlight_files", true)) { long hl = Highlight.of(e); if (hl >= 0) a = on ? a : Style.withFg(a, hl); }
                px = cx;
                for (int i = 0; i < l.size(); i++) {
                    String f = l.get(i).field;
                    if (f.equals("|")) { s.put(px, y + 2 + r, '│', on ? a : def); px++; continue; }
                    if (f.equals("name")) {
                        String nm = e.name;
                        if (panelized || Screen.width(nm) > ws[i]) nm = Screen.fit(nm, ws[i]);
                        s.cell(px, y + 2 + r, ws[i], nm, a);
                    } else {
                        boolean right = f.contains("size") || f.equals("nlink") || f.equals("inode") || f.equals("nuid") || f.equals("ngid");
                        s.cell(px, y + 2 + r, ws[i], Screen.pad(value(f, e), ws[i], right), a);
                        if (f.equals("perm") && ws[i] >= 10 && !e.owner.isEmpty() && Config.flag("highlight_perms", false)) {
                            int k = 1 + 3 * myClass(e);                  // the part that applies to this user
                            s.text(px + k, y + 2 + r, value(f, e).substring(k, k + 3), Style.withFg(a, Skin.get("core.header")));
                        }
                    }
                    px += ws[i];
                }
            }
        }
        if (mini) {
            int my = y + h - 3;
            s.hline(x + 1, my, w - 2, def);
            s.put(x, my, '├', def); s.put(x + w - 1, my, '┤', def);
            long bytes = 0; int n = 0;
            for (Entry e : files) if (e.marked) { n++; bytes += e.isDir() ? Math.max(0, e.dirSize) : e.size; }
            if (n > 0) { String m = " " + Fmt.commas(bytes) + " bytes in " + n + (n == 1 ? " file " : " files "); s.text(x + Math.max(1, (w - m.length()) / 2), my, m, Skin.get("core.marked"), w - 2); }
            if (search != null) s.cell(x + 1, my + 1, w - 2, "/" + search, Skin.get("core.reverse"));
            else if (cur() != null) s.cell(x + 1, my + 1, w - 2, status(cur(), w - 2), def);
        } else if (search != null) s.cell(x + 1, y + h - 1, w - 2, "/" + search, Skin.get("core.reverse"));
        if (space != null && space[1] > 0) {
            String f = " " + Fmt.size(space[0], 6) + " / " + Fmt.size(space[1], 6) + " (" + space[0] * 100 / space[1] + "%) ";
            if (f.length() < w - 4) s.text(x + w - 2 - f.length(), y + h - 1, f, def);
        }
    }

    private static Set<String> myGroups;

    private static int myClass(Entry e) {
        if (e.owner.equals(System.getProperty("user.name"))) return 0;
        if (myGroups == null) {
            myGroups = new HashSet<>();
            if (!Config.WINDOWS) try { myGroups.addAll(List.of(new String(new ProcessBuilder("id", "-Gn").start().getInputStream().readAllBytes()).trim().split("\\s+"))); } catch (IOException ignored) { }
        }
        return myGroups.contains(e.group) ? 1 : 2;
    }

    /** Sorts by a clicked column title, a second click reverses the order. Returns false if there is none. */
    public boolean clickHeader(int mx) {
        for (int i = 0; i < headAt.size(); i++) if (mx >= headAt.get(i)[0] && mx < headAt.get(i)[1]) {
            String f = headField.get(i).equals("bsize") ? "size" : headField.get(i);
            if (!List.of(SORTS).contains(f)) return false;
            if (sort.equals(f)) reverse = !reverse; else { sort = f; reverse = false; }
            sort();
            return true;
        }
        return false;
    }

    private String fields(String format, Entry e, int width) {
        List<Col> l = parse(format, new int[1]);
        int fixed = 0, exp = 0;
        for (Col c : l) if (c.expand) exp++; else fixed += c.width;
        StringBuilder sb = new StringBuilder();
        for (Col c : l) {
            int n = c.expand ? Math.max(1, (width - fixed) / exp) : c.width;
            String v = c.field.equals("name") ? Screen.fit(e.name, n) : c.field.equals("|") ? "│" : value(c.field, e);
            sb.append(Screen.pad(v, n, c.field.contains("size")));
        }
        return Screen.cut(sb.toString(), width);
    }

    private String status(Entry e, int width) {
        if (!miniFormat.isBlank()) return fields(miniFormat, e, width);
        if (e.isUp()) return "UP--DIR";
        if (e.isLink()) return (e.broken ? "!> " : "-> ") + e.link;
        String right = (e.isDir() ? e.dirSize >= 0 ? Fmt.commas(e.dirSize) : "" : Fmt.commas(e.size)) + " " + Entry.permString(e.mode);
        int room = width - right.length() - 1;
        return room < 8 ? Screen.fit(e.name, width) : Screen.pad(Screen.fit(e.name, room), room, false) + " " + right;
    }

    private String shortPath() {
        String p = dir.toString(), home = VPath.local(System.getProperty("user.home")).toString();
        return dir.isLocal() && !Config.WINDOWS && (p.equals(home) || p.startsWith(home + "/")) ? "~" + p.substring(home.length()) : p;
    }

    private void drawInfo(Screen s, Panel o) {
        long def = Skin.get("core._default_");
        List<String> l = new ArrayList<>();
        l.add(Main.NAME + " " + Main.VERSION);
        l.add("-");
        Entry e = o.cur();
        if (e != null) {
            VPath p = o.path(e);
            l.add("File:       " + e.name);
            l.add("Location:   " + o.dir);
            if (e.ino != 0) l.add("Inode:      " + e.ino);
            l.add("Mode:       " + Entry.permString(e.mode) + String.format(" (%04o)", e.mode & 07777));
            l.add("Links:      " + e.nlink);
            String own = e.owner;
            if (own.isEmpty() && p.isLocal()) try { own = java.nio.file.Files.getOwner(p.nio()).getName(); } catch (IOException | RuntimeException ignored) { }
            l.add("Owner:      " + own + (e.group.isEmpty() ? "" : "/" + e.group));
            l.add("Size:       " + Fmt.commas(e.isDir() ? Math.max(0, e.dirSize) : e.size));
            if (e.link != null) l.add("Link to:    " + e.link);
            l.add("Changed:    " + Fmt.date(e.ctime));
            l.add("Modified:   " + Fmt.date(e.mtime));
            l.add("Accessed:   " + Fmt.date(e.atime));
            if (Config.WINDOWS && p.isLocal()) l.add("Attributes: " + dos(p));
        }
        if (o.dir.isLocal()) try {
            java.nio.file.FileStore fs = java.nio.file.Files.getFileStore(o.dir.nio());
            l.add("-");
            l.add("File system: " + fs);
            l.add("Type:       " + fs.type());
        } catch (IOException | RuntimeException ignored) { }
        if (o.space != null && o.space[1] > 0) l.add("Free space: " + Fmt.size(o.space[0]) + " / " + Fmt.size(o.space[1]) + " (" + o.space[0] * 100 / o.space[1] + "%)");
        for (int i = 0; i < l.size() && i < h - 2; i++) {
            if (l.get(i).equals("-")) s.hline(x + 1, y + 1 + i, w - 2, def);
            else s.text(x + 2, y + 1 + i, l.get(i), def, w - 4);
        }
    }

    private static String dos(VPath p) {
        try {
            var a = java.nio.file.Files.readAttributes(p.nio(), java.nio.file.attribute.DosFileAttributes.class);
            return (a.isReadOnly() ? "R" : "-") + (a.isHidden() ? "H" : "-") + (a.isSystem() ? "S" : "-") + (a.isArchive() ? "A" : "-");
        } catch (IOException | RuntimeException e) { return "?"; }
    }

    private void drawQuick(Screen s, Panel o) {
        VPath p = o.curPath();
        Entry e = o.cur();
        String id = p == null ? "" : p + "|" + e.mtime + "|" + e.size;
        if (!id.equals(quickPath)) {
            quickPath = id;
            closeQuick();
            if (e != null && !e.isDir()) try { quickView = new commander.view.Viewer(p, commander.view.Source.open(p), true); }
            catch (IOException | RuntimeException x) { quickView = "Cannot read the file: " + x.getMessage(); }
            else quickView = e == null || e.isUp() ? "" : "Directory: " + e.name;
        }
        if (quickView instanceof commander.view.Viewer v) v.drawBody(s, x + 1, y + 1, w - 2, h - 2);
        else s.text(x + 2, y + 1, String.valueOf(quickView), Skin.get("core._default_"), w - 4);
    }

    public void closeQuick() { if (quickView instanceof commander.view.Viewer v) v.release(); quickView = null; }

    // ---- persistence ----

    public void save(Ini i) {
        String s = index == 0 ? "left" : "right";
        i.put(s, "mode", mode); i.put(s, "brief_columns", briefColumns); i.put(s, "user_format", userFormat); i.put(s, "mini_format", miniFormat);
        i.put(s, "sort", sort); i.put(s, "reverse", reverse); i.put(s, "case", caseSens); i.put(s, "exec_first", execFirst);
        i.put(s, "kind", kind); i.put(s, "filter", filter);
        if (dir.isLocal()) i.put(s, "dir", dir.nio());
    }

    public void load(Ini i) {
        String s = index == 0 ? "left" : "right";
        mode = i.get(s, "mode", mode); userFormat = i.get(s, "user_format", userFormat); sort = i.get(s, "sort", sort);
        if (!List.of(SORTS).contains(sort)) sort = "name";
        miniFormat = i.get(s, "mini_format", "");
        try { briefColumns = Math.max(1, Math.min(9, Integer.parseInt(i.get(s, "brief_columns", "2")))); } catch (NumberFormatException ignored) { }
        reverse = Boolean.parseBoolean(i.get(s, "reverse", "false")); execFirst = Boolean.parseBoolean(i.get(s, "exec_first", "false"));
        caseSens = Boolean.parseBoolean(i.get(s, "case", "" + caseSens)); filter = i.get(s, "filter", "");
        try { kind = Kind.valueOf(i.get(s, "kind", "LISTING")); } catch (IllegalArgumentException ignored) { }
        if (kind == Kind.TREE) tree = new TreePane(this);
    }
}
