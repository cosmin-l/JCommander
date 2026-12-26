package commander.app;

import commander.Config;
import commander.tui.*;
import commander.vfs.*;
import commander.view.DiffView;
import java.io.*;
import java.nio.file.*;
import java.nio.file.attribute.DosFileAttributes;
import java.util.*;
import java.util.regex.*;

/** Dialogs and logic of the file commands. */
final class Ops {
    private Ops() {}

    private static List<VPath> paths(Panel p, List<Entry> l) { List<VPath> r = new ArrayList<>(); for (Entry e : l) r.add(p.path(e)); return r; }
    private static String describe(List<Entry> l) { return l.size() == 1 ? (l.get(0).isDir() ? "directory" : "file") + " \"" + l.get(0).name + "\"" : l.size() + " files/directories"; }

    // ---- copy, move, delete ----

    static void copyMove(FileManager fm, boolean move, boolean single) {
        Panel p = fm.active();
        List<Entry> sel = p.selection(single);
        if (sel.isEmpty()) return;
        String verb = move ? "Move" : "Copy", sep = p.dir.isLocal() ? File.separator : "/";
        String def;
        if (single) def = sel.get(0).name;
        else { def = fm.other().dir.toString(); String s = fm.other().dir.isLocal() ? File.separator : "/"; if (!def.endsWith(s)) def += s; }
        Form f = new Form(verb, 68);
        Widgets.Input mask = f.input(verb + " " + describe(sel) + " with source mask:", "copymask", "*");
        Widgets.Check shell = f.check("&Using shell patterns", Config.flag("shell_patterns", true));
        if (!shell.on) mask.ed.set("^(.*)$");
        Widgets.Input to = f.input("to:", "copyto", def);
        f.line().columns();
        Widgets.Check follow = f.check("Follow &links", false), attrs = f.check("Preserve &attributes", Config.flag("preserve", true));
        f.nextColumn();
        Widgets.Check dive = f.check("Di&ve into subdir if exists", false), stable = f.check("&Stable symlinks", false);
        f.endColumns().buttons("&OK", "&Background", "&Cancel");
        f.d.focus = to;
        int r = f.run();
        if (r != 0 && r != 1 || to.get().isBlank()) return;
        try {
            String t = to.get();
            VPath dir; String dm = "*";
            boolean bs = Config.WINDOWS && shell.on;
            boolean slash = t.endsWith("/") || bs && t.endsWith("\\");
            VPath whole = null;
            if (!t.matches(".*[*?].*") || slash) try { whole = VfsManager.resolve(p.dir, t); } catch (IOException | InvalidPathException e) { if (slash) throw new IOException(e.getMessage(), e); }
            if (whole != null && whole.isDir() && !(single && move && whole.same(p.path(sel.get(0))))) {
                dir = whole;
                // without diving, a single directory copied onto an existing one with the same name is merged into it
                if (!slash && !dive.on && sel.size() == 1 && sel.get(0).isRealDir() && whole.name().equals(sel.get(0).name) && whole.parent() != null) dir = whole.parent();
            } else if (slash) {
                if (!Msg.confirm(verb, "The directory " + whole + "\ndoes not exist. Create it?")) return;
                mkdirs(whole);
                dir = whole;
            } else {
                int cut = Math.max(t.lastIndexOf('/'), bs ? t.lastIndexOf('\\') : -1) + 1;
                dm = t.substring(cut);
                dir = cut == 0 ? p.dir : VfsManager.resolve(p.dir, t.substring(0, cut));
                if (!dir.isDir()) throw new IOException("The target directory does not exist: " + dir);
                if (sel.size() > 1 && shell.on && !dm.matches(".*[*?].*")) throw new IOException("The target must be a directory or contain wildcards when several files are selected");
            }
            FileJob j = new FileJob(move ? FileJob.Kind.MOVE : FileJob.Kind.COPY, paths(p, sel));
            j.target(dir, mask.get().isEmpty() ? "*" : mask.get(), shell.on, dm);
            j.follow = follow.on; j.preserve = attrs.on; j.dive = dive.on; j.stable = stable.on;
            String focus = single && move ? Mask.rename(sel.get(0).name, mask.get().isEmpty() ? "*" : mask.get(), shell.on, dm) : null;
            finish(fm, j, r == 1, focus, sel);
        } catch (IOException | PatternSyntaxException | InvalidPathException e) { Msg.error(verb + ": " + FileJob.reason(e)); }
    }

    private static void finish(FileManager fm, FileJob j, boolean bg, String focus, List<Entry> sel) {
        Panel p = fm.active();
        j.onDone = () -> {
            if (!j.aborted) for (Entry e : sel) e.marked = false;
            fm.refresh();
            if (focus != null) p.focus(focus);
        };
        j.start(bg);
    }

    private static void mkdirs(VPath d) throws IOException {
        if (d.isDir()) return;
        if (d.parent() != null && d.parent().fs() == d.fs()) mkdirs(d.parent());
        d.fs().mkdir(d.path());
    }

    static void delete(FileManager fm, boolean single) {
        Panel p = fm.active();
        List<Entry> sel = p.selection(single);
        if (sel.isEmpty()) return;
        if (Config.flag("confirm_delete", true)) {
            String[] b = Config.flag("safe_delete", false) ? new String[]{"&No", "&Yes"} : new String[]{"&Yes", "&No"};
            int r = Msg.query("Delete", "Delete " + describe(sel) + "?", true, b);
            if (r < 0 || !b[r].equals("&Yes")) return;
        }
        FileJob j = new FileJob(FileJob.Kind.DELETE, paths(p, sel));
        finish(fm, j, false, null, sel);
    }

    static void mkdir(FileManager fm) {
        Panel p = fm.active();
        String s = Msg.input("Create a new directory", "Directory name:", "mkdir", Config.flag("auto_fill_mkdir", false) && p.cur() != null && !p.cur().isUp() ? p.cur().name : "");
        if (s == null || s.isBlank()) return;
        try {
            VPath d = VfsManager.resolve(p.dir, s);
            if (d.exists()) throw new IOException("Already exists: " + d);
            mkdirs(d);
            VfsManager.flush(d.fs());
            fm.refresh();
            VPath c = d;
            while (c.parent() != null && !c.parent().same(p.dir)) c = c.parent();
            p.focus(c.name());
        } catch (IOException | InvalidPathException e) { Msg.error("Cannot create the directory\n" + FileJob.reason(e)); }
    }

    /** File commands on the directory under the cursor of a tree panel. */
    static void tree(FileManager fm, Panel p, String action) {
        VPath d = p.tree.current();
        Runnable done = () -> {
            VPath at = d;
            while (!at.isDir() && at.parent() != null) at = at.parent();
            if (!p.dir.isDir()) p.dir = at;
            boolean dyn = p.tree.dynamic;
            p.tree = new TreePane(p);
            p.tree.reveal(at);
            p.tree.dynamic = dyn;
            fm.refresh();
        };
        if (action.equals("MakeDir")) {
            String s = Msg.input("Create a new directory", "Directory name:", "mkdir", "");
            if (s == null || s.isBlank()) return;
            try { VPath n = VfsManager.resolve(d, s); mkdirs(n); VfsManager.flush(n.fs()); } catch (IOException | InvalidPathException e) { Msg.error("Cannot create the directory\n" + FileJob.reason(e)); }
            done.run();
            return;
        }
        if (d.parent() == null) return;
        FileJob j;
        if (action.equals("Delete")) {
            if (Config.flag("confirm_delete", true) && Msg.query("Delete", "Delete directory \"" + d.name() + "\"?", true, "&Yes", "&No") != 0) return;
            j = new FileJob(FileJob.Kind.DELETE, List.of(d));
        } else {
            boolean mv = action.equals("Move");
            String s = Msg.input(action, action + " directory \"" + d.name() + "\" to:", "copyto", fm.other().dir.toString());
            if (s == null || s.isBlank()) return;
            j = new FileJob(mv ? FileJob.Kind.MOVE : FileJob.Kind.COPY, List.of(d));
            try {
                VPath t = VfsManager.resolve(p.dir, s);
                if (t.isDir()) j.target(t, "*", true, "*");
                else if (t.parent() == null || !t.parent().isDir()) throw new IOException("The target directory does not exist");
                else j.target(t.parent(), "^.*$", false, t.name().replace("\\", "\\\\"));
            } catch (IOException | InvalidPathException e) { Msg.error(action + ": " + FileJob.reason(e)); return; }
        }
        j.onDone = done;
        j.start(false);
    }

    // ---- attributes ----

    interface Change { void apply(VPath f, Entry e) throws IOException; }

    private static void apply(FileManager fm, List<Entry> l, Change c) {
        Panel p = fm.active();
        for (Entry e : l) {
            try { c.apply(p.path(e), e); e.marked = false; }
            catch (IOException | RuntimeException x) { if (Msg.query("Error", e.name + "\n" + (x instanceof Exception y ? FileJob.reason(y) : ""), true, "&Continue", "&Abort") != 0) break; }
        }
        try { VfsManager.flush(p.dir.fs()); } catch (IOException e) { Msg.error(e.getMessage()); }
        fm.refresh();
    }

    private static final String[] BITS = {"Set &user ID on execution", "Set &group ID on execution", "Sticky &bit", "&Read by owner", "&Write by owner", "E&xecute/search by owner",
        "Rea&d by group", "Write by grou&p", "Execut&e/search by group", "Read by &others", "Wr&ite by others", "Execute/searc&h by others"};
    private static final int[] BIT = {04000, 02000, 01000, 0400, 0200, 0100, 040, 020, 010, 4, 2, 1};

    static void chmod(FileManager fm) {
        Panel p = fm.active();
        List<Entry> l = p.selection(false);
        if (l.isEmpty()) return;
        if (Config.WINDOWS && p.dir.isLocal()) { dosAttributes(fm, l); return; }
        Entry e = l.get(0);
        Form f = new Form("Chmod", 58);
        f.text((l.size() == 1 ? "File: " + e.name : "Files: " + l.size()) + "   Owner: " + e.owner + "/" + e.group);
        Widgets.Input oct = f.field("Octal mode:", String.format("%04o", e.mode & 07777), 13);
        f.line();
        Widgets.Check[] c = new Widgets.Check[12];
        boolean[] touched = new boolean[12];
        for (int i = 0; i < 12; i++) {
            int n = i;
            c[i] = f.check(BITS[i], (e.mode & BIT[i]) != 0);
            c[i].changed = v -> { touched[n] = true; int m = 0; for (int j = 0; j < 12; j++) if (c[j].on) m |= BIT[j]; oct.ed.set(String.format("%04o", m)); };
        }
        oct.changed = () -> { try { int m = Integer.parseInt(oct.get(), 8); for (int j = 0; j < 12; j++) c[j].on = (m & BIT[j]) != 0; } catch (NumberFormatException ignored) { } };
        if (l.size() == 1) f.buttons("&Set", "&Cancel"); else f.buttons("Set &all", "Se&t changed bits", "C&lear changed bits", "&Cancel");
        f.d.focus = c[3];
        int r = f.run();
        if (r < 0 || r == (l.size() == 1 ? 1 : 3)) return;
        int m;
        try { m = Integer.parseInt(oct.get().trim(), 8) & 07777; } catch (NumberFormatException x) { Msg.error("Invalid octal number"); return; }
        int t = 0;
        for (int i = 0; i < 12; i++) if (touched[i]) t |= BIT[i];
        int bits = t;
        apply(fm, l, (v, x) -> v.fs().chmod(v.path(), r == 0 ? m : r == 1 ? x.mode | bits : x.mode & ~bits));
    }

    private static void dosAttributes(FileManager fm, List<Entry> l) {
        Panel p = fm.active();
        DosFileAttributes a;
        try { a = Files.readAttributes(p.path(l.get(0)).nio(), DosFileAttributes.class, LinkOption.NOFOLLOW_LINKS); } catch (IOException e) { Msg.error(FileJob.reason(e)); return; }
        Form f = new Form("File attributes", 50);
        f.text(l.size() == 1 ? l.get(0).name : l.size() + " files");
        Widgets.Check r = f.check("&Read-only", a.isReadOnly()), h = f.check("&Hidden", a.isHidden()), s = f.check("&System", a.isSystem()), ar = f.check("&Archive", a.isArchive());
        f.buttons("&Set", "&Cancel");
        if (!f.ok()) return;
        apply(fm, l, (v, x) -> {
            Path n = v.nio();
            Files.setAttribute(n, "dos:readonly", r.on); Files.setAttribute(n, "dos:hidden", h.on); Files.setAttribute(n, "dos:system", s.on); Files.setAttribute(n, "dos:archive", ar.on);
        });
    }

    private static List<String> names(String file) {
        List<String> r = new ArrayList<>(List.of("<Unchanged>"));
        try { for (String l : Files.readAllLines(Path.of(file))) if (l.indexOf(':') > 0 && !l.startsWith("#")) r.add(l.substring(0, l.indexOf(':'))); } catch (IOException | RuntimeException ignored) { }
        r.subList(1, r.size()).sort(null);
        return r;
    }

    static void chown(FileManager fm, boolean advanced) {
        Panel p = fm.active();
        List<Entry> l = p.selection(false);
        if (l.isEmpty()) return;
        Entry e = l.get(0);
        String own = e.owner;
        if (own.isEmpty() && p.dir.isLocal()) try { own = Files.getOwner(p.path(e).nio()).getName(); } catch (IOException | RuntimeException ignored) { }
        boolean lists = !Config.WINDOWS && p.dir.isLocal() && !advanced;
        Form f = new Form(advanced ? "Advanced chown" : "Chown", 62);
        f.text(l.size() == 1 ? "File: " + e.name : l.size() + " files").text("Owner: " + own + "   Group: " + e.group + "   " + Entry.permString(e.mode));
        Widgets.ListBox ul = null, gl = null;
        Widgets.Input ui = null, gi = null, mi = null;
        if (lists) {
            List<String> u = names("/etc/passwd"), g = names("/etc/group");
            int h = Math.max(4, Math.min(12, Ui.scr.h - 12));
            f.line().columns().text("User name");
            ul = f.list(u, Math.max(0, u.indexOf(e.owner)), h);
            f.nextColumn().text("Group name");
            gl = f.list(g, Math.max(0, g.indexOf(e.group)), h);
            f.endColumns();
        } else {
            ui = f.input("User name:", "chown", own);
            if (!Config.WINDOWS || !p.dir.isLocal()) gi = f.input("Group name:", "chgrp", e.group);
            if (advanced && !(Config.WINDOWS && p.dir.isLocal())) mi = f.input("Permissions (octal or like u+x,go-w):", "chmod", String.format("%04o", e.mode & 07777));
        }
        if (l.size() == 1) f.buttons("&Set", "&Cancel"); else f.buttons("Set &all", "&Cancel");
        if (!f.ok()) return;
        String u = ul != null ? ul.sel == 0 ? "" : ul.items.get(ul.sel) : ui.get(), g = gl != null ? gl.sel == 0 ? "" : gl.items.get(gl.sel) : gi == null ? "" : gi.get(), m = mi == null ? null : mi.get();
        apply(fm, l, (v, x) -> {
            String nu = u.equals(x.owner) ? "" : u, ng = g.equals(x.group) ? "" : g;
            if (!nu.isEmpty() || !ng.isEmpty()) v.fs().chown(v.path(), nu, ng);
            if (m != null && !m.isBlank()) { int n = symbolic(m, x.mode); if (n != (x.mode & 07777)) v.fs().chmod(v.path(), n); }
        });
    }

    /** Applies an octal or symbolic mode such as "u+rwx,go-w". */
    static int symbolic(String s, int mode) {
        mode &= 07777;
        if (s.trim().matches("[0-7]{1,4}")) return Integer.parseInt(s.trim(), 8);
        for (String part : s.trim().split(",")) {
            Matcher m = Pattern.compile("([ugoa]*)([-+=])([rwxst]*)").matcher(part);
            if (!m.matches()) throw new IllegalArgumentException("Invalid mode: " + s);
            String who = m.group(1).isEmpty() || m.group(1).contains("a") ? "ugo" : m.group(1);
            for (char w : who.toCharArray()) {
                int sh = w == 'u' ? 6 : w == 'g' ? 3 : 0, b = 0;
                for (char c : m.group(3).toCharArray()) b |= switch (c) { case 'r' -> 4 << sh; case 'w' -> 2 << sh; case 'x' -> 1 << sh; case 's' -> w == 'u' ? 04000 : w == 'g' ? 02000 : 0; default -> 01000; };
                mode = switch (m.group(2).charAt(0)) { case '+' -> mode | b; case '-' -> mode & ~b; default -> mode & ~(7 << sh) | b; };
            }
        }
        return mode;
    }

    private static final String[] ATTRS = {"aAppend only", "ANo atime updates", "c&Compressed", "C&No copy on write", "d&No dump", "D&Synchronous directory updates", "i&Immutable", "j&Data journaling", "s&Secure deletion", "S&Synchronous updates", "u&Undeletable"};

    static void chattr(FileManager fm) {
        Panel p = fm.active();
        List<Entry> l = p.selection(false);
        if (l.isEmpty()) return;
        if (Config.WINDOWS && p.dir.isLocal()) { dosAttributes(fm, l); return; }
        if (!p.dir.isLocal() || ExternalFs.which("lsattr") == null) { Msg.error("File attributes need the lsattr and chattr programs of Linux"); return; }
        String flags;
        try {
            Process x = new ProcessBuilder("lsattr", "-d", "--", p.path(l.get(0)).nio().toString()).redirectErrorStream(true).start();
            flags = new String(x.getInputStream().readAllBytes()).split("\\s")[0];
            if (x.waitFor() != 0) throw new IOException("This file system does not support attributes");
        } catch (IOException e) { Msg.error(e.getMessage()); return; } catch (InterruptedException e) { return; }
        Form f = new Form("Chattr", 50);
        f.text(l.size() == 1 ? l.get(0).name : l.size() + " files");
        List<Widgets.Check> c = new ArrayList<>();
        for (String a : ATTRS) c.add(f.check(a.substring(1).replace("&", "") + " (" + a.charAt(0) + ")", flags.indexOf(a.charAt(0)) >= 0));
        f.buttons("&Set", "&Cancel");
        if (!f.ok()) return;
        StringBuilder on = new StringBuilder("+"), off = new StringBuilder("-");
        for (int i = 0; i < ATTRS.length; i++) if (c.get(i).on != flags.indexOf(ATTRS[i].charAt(0)) >= 0) (c.get(i).on ? on : off).append(ATTRS[i].charAt(0));
        List<String> args = new ArrayList<>(List.of("chattr"));
        if (on.length() > 1) args.add(on.toString());
        if (off.length() > 1) args.add(off.toString());
        if (args.size() == 1) return;
        apply(fm, l, (v, x) -> {
            List<String> a = new ArrayList<>(args); a.add("--"); a.add(v.nio().toString());
            Process q = new ProcessBuilder(a).redirectErrorStream(true).start();
            String o = new String(q.getInputStream().readAllBytes()).trim();
            try { if (q.waitFor() != 0) throw new IOException(o); } catch (InterruptedException y) { throw new InterruptedIOException(); }
        });
    }

    // ---- links ----

    static void link(FileManager fm, int type) {
        Panel p = fm.active();
        Entry e = p.cur();
        if (e == null || e.isUp()) return;
        VPath src = p.path(e), dst = fm.other().dir.child(e.name);
        try {
            if (type == 0) {
                String s = Msg.input("Link", "Link " + e.name + " to:", "link", fm.other().dir.same(p.dir) ? "" : dst.toString());
                if (s == null || s.isBlank()) return;
                VPath t = VfsManager.resolve(p.dir, s);
                if (t.fs() != src.fs()) throw new IOException("Hard links must stay on the same file system");
                t.fs().hardlink(t.path(), src.path());
            } else {
                String target = src.toString();
                if (type == 2 && src.isLocal() && fm.other().dir.isLocal()) try { target = fm.other().dir.nio().relativize(src.nio()).toString(); } catch (IllegalArgumentException ignored) { }
                Form f = new Form(type == 2 ? "Relative symlink" : "Symbolic link", 66);
                Widgets.Input a = f.input("Existing file name (the link will point to it):", "symlink", target), b = f.input("Symbolic link file name:", "symlinkname", dst.toString());
                f.buttons("&OK", "&Cancel");
                if (!f.ok() || a.get().isBlank() || b.get().isBlank()) return;
                VPath t = VfsManager.resolve(p.dir, b.get());
                t.fs().symlink(t.path(), a.get());
                VfsManager.flush(t.fs());
            }
        } catch (IOException | RuntimeException x) { Msg.error("Cannot create the link\n" + (x instanceof Exception y ? FileJob.reason(y) : "")); }
        fm.refresh();
    }

    static void editLink(FileManager fm) {
        Panel p = fm.active();
        Entry e = p.cur();
        if (e == null || !e.isLink()) { Msg.error("The current file is not a symbolic link"); return; }
        String s = Msg.input("Edit symlink", "Symlink " + e.name + " points to:", null, e.link);
        if (s == null || s.isBlank() || s.equals(e.link)) return;
        VPath v = p.path(e);
        try {
            v.fs().delete(v.path(), false);
            try { v.fs().symlink(v.path(), s); } catch (IOException x) { v.fs().symlink(v.path(), e.link); throw x; }
            VfsManager.flush(v.fs());
        } catch (IOException x) { Msg.error("Cannot change the link\n" + FileJob.reason(x)); }
        fm.refresh();
    }

    // ---- selection and comparison ----

    static void select(Panel p, boolean on) {
        Form f = new Form(on ? "Select" : "Unselect", 50);
        Widgets.Input i = f.input("", "select", "*");
        f.columns();
        Widgets.Check fo = f.check("&Files only", Config.flag("select_files_only", true)), cs = f.check("&Case sensitive", p.caseSens);
        f.nextColumn();
        Widgets.Check sh = f.check("&Using shell patterns", Config.flag("shell_patterns", true));
        f.endColumns().buttons("&OK", "&Cancel");
        if (!f.ok()) return;
        try {
            Pattern x = Mask.compile(i.get(), sh.on, cs.on);
            for (Entry e : p.files) if (!e.isUp() && !(fo.on && e.isDir()) && x.matcher(e.name).find()) e.marked = on;
        } catch (PatternSyntaxException e) { Msg.error("Invalid pattern: " + e.getDescription()); }
    }

    static void compareDirs(FileManager fm) {
        Panel a = fm.panels[0], b = fm.panels[1];
        if (a.kind != Panel.Kind.LISTING || b.kind != Panel.Kind.LISTING) { Msg.error("Both panels must be in listing mode"); return; }
        int m = Msg.query("Compare directories", "Select compare method:", false, "&Quick", "&Size only", "&Thorough", "&Cancel");
        if (m < 0 || m == 3) return;
        for (Panel p : new Panel[]{a, b}) {
            Panel o = p == a ? b : a;
            Map<String, Entry> map = new HashMap<>();
            for (Entry e : o.files) map.put(Config.WINDOWS ? e.name.toLowerCase() : e.name, e);
            for (Entry e : p.files) {
                e.marked = false;
                if (e.isDir()) continue;
                Entry x = map.get(Config.WINDOWS ? e.name.toLowerCase() : e.name);
                if (x == null || x.isDir()) e.marked = true;
                else if (m == 1) e.marked = e.size != x.size;
                else if (m == 0) e.marked = e.size != x.size && e.mtime / 1000 >= x.mtime / 1000 || e.mtime / 1000 > x.mtime / 1000;
                else try { e.marked = e.size != x.size || !same(p.path(e), o.path(x)); } catch (IOException y) { e.marked = true; }
            }
        }
    }

    private static boolean same(VPath a, VPath b) throws IOException {
        try (InputStream x = a.read(); InputStream y = b.read()) {
            while (true) { byte[] p = x.readNBytes(1 << 16), q = y.readNBytes(1 << 16); if (!Arrays.equals(p, q)) return false; if (p.length == 0) return true; }
        }
    }

    static void compareFiles(FileManager fm) {
        Entry a = fm.panels[0].cur(), b = fm.panels[1].cur();
        List<VPath> l = new ArrayList<>();
        for (Entry e : fm.active().files) if (e.marked && !e.isDir()) l.add(fm.active().path(e));
        if (l.size() != 2) { if (a == null || b == null || a.isDir() || b.isDir()) { Msg.error("Put the cursor on a file in both panels,\nor mark two files in one panel"); return; } l = List.of(fm.panels[0].path(a), fm.panels[1].path(b)); }
        try { DiffView d = new DiffView(l.get(0), l.get(1)); d.onClose = fm::refresh; Ui.open(d); } catch (IOException e) { Msg.error(FileJob.reason(e)); }
    }

    static void dirSizes(FileManager fm) {
        Panel p = fm.active();
        List<Entry> l = p.selection(false);
        if (l.isEmpty()) for (Entry e : p.files) if (e.isRealDir() && !e.isUp()) l.add(e);
        boolean[] st = {false, false};
        String[] now = {""};
        long[] bytes = {0};
        Thread t = new Thread(() -> {
            for (Entry e : l) if (e.isRealDir() && !st[0]) { long[] n = {0}; size(p.path(e), n, st, now); if (!st[0]) { e.dirSize = n[0]; bytes[0] += n[0]; } }
            st[1] = true;
        });
        t.setDaemon(true);
        t.start();
        try { t.join(150); } catch (InterruptedException ignored) { }
        if (!st[1]) {
            Form f = new Form("Directory scanning", 64);
            f.live(() -> now[0]).center = true;
            f.buttons("&Abort");
            f.done().ticker = () -> { if (st[1]) f.d.close(1); return true; };
            if (f.d.run() != 1) st[0] = true;
        }
        if (p.sort.equals("size")) p.sort();
        if (l.size() == 1 && !p.anyMarked()) p.move(p.sel + 1);
    }

    private static void size(VPath d, long[] n, boolean[] stop, String[] now) {
        if (stop[0]) return;
        now[0] = d.toString();
        try { for (Entry e : d.list()) if (e.isRealDir()) size(d.child(e.name), n, stop, now); else if (e.isRegular()) n[0] += e.size; } catch (IOException | RuntimeException ignored) { }
    }

    static void externalPanelize(FileManager fm) {
        Panel p = fm.active();
        if (!p.dir.isLocal()) { Msg.error("External commands need a local directory"); return; }
        Map<String, String> saved = Config.ini.section("panelize");
        if (saved.isEmpty()) {
            if (Config.WINDOWS) { saved.put("Modified git files", "git ls-files --modified"); saved.put("All files below this directory", "dir /s /b /a-d"); }
            else {
                saved.put("Modified git files", "git ls-files --modified"); saved.put("Find rejects after patching", "find . -name \\*.rej -print");
                saved.put("Find backup files", "find . -name \\*~ -print"); saved.put("Find SUID and SGID programs", "find . \\( -perm -4000 -o -perm -2000 \\) -print");
            }
        }
        while (true) {
            List<String> names = new ArrayList<>(saved.keySet());
            Form f = new Form("External panelize", 66);
            Widgets.ListBox l = f.list(names, 0, 8);
            Widgets.Input c = f.input("Command:", "panelize", names.isEmpty() ? "" : saved.get(names.get(0)));
            l.moved = () -> { if (l.sel < names.size()) c.ed.set(saved.get(names.get(l.sel))); };
            l.enter = () -> f.d.close(0);
            f.buttons("Pane&lize", "&Remove", "&Add new", "&Cancel");
            int r = f.run();
            if (r == 1) { if (l.sel < names.size()) saved.remove(names.get(l.sel)); continue; }
            if (r == 2) { String n = Msg.input("Add new command", "Enter command label:", null, ""); if (n != null && !n.isBlank()) saved.put(n.replace("=", "-"), c.get()); continue; }
            if (r != 0 || c.get().isBlank()) return;
            try {
                Process x = Shell.capture(c.get(), p.dir.file()).redirectError(ProcessBuilder.Redirect.DISCARD).start();
                x.getOutputStream().close();
                List<Entry> out = new ArrayList<>();
                String cs = System.getProperty("native.encoding", "UTF-8");
                for (String n : new String(x.getInputStream().readAllBytes(), Config.WINDOWS ? cs : "UTF-8").split("\r?\n")) {
                    if (n.isBlank()) continue;
                    if (n.startsWith("./")) n = n.substring(2);
                    if (Config.WINDOWS) n = n.replace('\\', '/');
                    boolean abs = n.startsWith("/") || n.matches("[A-Za-z]:/.*");
                    try { Entry e = (abs ? VPath.local(n) : p.dir.child(n)).stat(false); e.name = n; out.add(e); } catch (IOException | RuntimeException ignored) { }
                }
                p.panelize(out);
            } catch (IOException e) { Msg.error("Cannot run the command\n" + e.getMessage()); }
            return;
        }
    }
}
