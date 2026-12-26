package commander.app;

import commander.*;
import commander.edit.Editor;
import commander.tui.*;
import commander.vfs.*;
import commander.view.*;
import java.io.*;
import java.nio.file.*;
import java.util.*;
import java.util.function.Consumer;

/** The two-panel main window. */
public final class FileManager extends View {
    public static FileManager fm;
    final Panel[] panels = new Panel[2];
    int cur;
    final LineEdit cmd = new LineEdit();
    private boolean prefix;
    private int lastMenu;
    private List<String> hist;
    private int hpos = -1;
    private String hint = "";
    private long hintAt;
    private VPath previous;

    public FileManager(VPath left, VPath right) {
        fm = this;
        panels[0] = new Panel(0, left);
        panels[1] = new Panel(1, right);
        for (Panel p : panels) { p.load(Config.ini); if (!p.cd(p.dir, null, true)) p.cd(VPath.local(System.getProperty("user.home")), null, true); }
        if (panels[cur].kind != Panel.Kind.LISTING) panels[cur].kind = Panel.Kind.LISTING;
    }

    public Panel active() { return panels[cur]; }
    public Panel other() { return panels[1 - cur]; }
    public static VPath cwd() { return fm != null ? fm.active().dir : VPath.local(System.getProperty("user.dir")); }
    /** Directory for running programs; archives and remote directories have none, so the home directory is used. */
    File workDir() { VPath d = active().dir; return d.isLocal() ? d.file() : new File(System.getProperty("user.home")); }

    @Override public String title() { return "Panels: " + panels[0].dir + " | " + panels[1].dir; }
    @Override public String context() { return "panel"; }

    // ---- drawing ----

    @Override public void draw(Screen s) {
        int y = 0, bottom = s.h;
        if (Config.flag("menubar", true)) { Menu.bar(s, menus(), -1); y = 1; }
        boolean keys = Config.flag("keybar", true), prompt = Config.flag("command_prompt", true), hints = Config.flag("hintbar", true);
        if (keys) bottom--;
        int cmdY = prompt ? --bottom : -1;
        if (hints) { bottom--; s.cell(0, bottom, s.w, prefix ? "C-x -" : hintText(), Skin.get("core.commandline")); }
        int h = bottom - y, pc = Math.max(10, Math.min(90, Config.num("split", 50)));
        boolean l = cur == 0;
        if (Config.flag("horizontal_split", false)) {
            int a = Math.max(4, Math.min(h - 4, h * pc / 100));
            panels[0].draw(s, 0, y, s.w, a, l, panels[1]);
            panels[1].draw(s, 0, y + a, s.w, h - a, !l, panels[0]);
        } else if (panels[cur].wantsFullWidth()) panels[cur].draw(s, 0, y, s.w, h, true, other());
        else {
            int a = Math.max(8, Math.min(s.w - 8, s.w * pc / 100));
            panels[0].draw(s, 0, y, a, h, l, panels[1]);
            panels[1].draw(s, a, y, s.w - a, h, !l, panels[0]);
        }
        if (prompt) {
            String p = Screen.fit(active().dir.toString(), Math.max(10, s.w / 2)) + (Config.WINDOWS ? ">" : "root".equals(System.getProperty("user.name")) ? "# " : "$ ");
            int px = Screen.width(p), room = s.w - px - 1;
            int off = 0;
            while (Screen.width(cmd.get().substring(off, cmd.pos)) >= room) off++;
            s.cell(0, cmdY, s.w, p + cmd.get().substring(off), Skin.get("core.commandline"));
            if (cmd.mark >= 0) { int a = Math.max(off, Math.min(cmd.mark, cmd.pos)), b = Math.max(cmd.mark, cmd.pos); s.text(px + Screen.width(cmd.get().substring(off, a)), cmdY, cmd.get().substring(a, b), Skin.get("core.commandlinemark")); }
            s.cursor(px + Screen.width(cmd.get().substring(off, cmd.pos)), cmdY);
        }
        if (keys) keyBar(s, "Help", "Menu", "View", "Edit", "Copy", "RenMov", "Mkdir", "Delete", "PullDn", "Quit");
    }

    private static final String[] HINTS = {
        "Press C-x ? for the list of C-x commands, F1 for help.", "Alt-Enter puts the current file name on the command line.",
        "Press Ctrl-O to see what your commands printed.", "Tab changes the panel, Ctrl-U swaps both panels.",
        "Archives open like directories: press Enter on a zip or tar file.", "Use cd sftp://user@host/ to browse another machine.",
        "Ctrl-S starts a quick search in the panel.", "Alt-? finds files by name and content.",
        "Type + to select a group of files, \\ to unselect and * to invert.", "Ctrl-Space shows the size of a directory.",
        "Ctrl-\\ opens the directory hotlist.", "Alt-, switches between vertical and horizontal split.",
        "Alt-` lists all open viewers and editors.", "Alt-Y and Alt-U walk through the directory history."};

    private String hintText() {
        int bg = 0;
        for (FileJob j : new ArrayList<>(FileJob.jobs)) if (j.background) bg++;
        if (bg > 0) return bg + " background job(s) running. Press C-x j to manage them.";
        if (System.currentTimeMillis() - hintAt > 60000) { hintAt = System.currentTimeMillis(); hint = "Hint: " + HINTS[(int) (hintAt / 60000 % HINTS.length)]; }
        return hint;
    }

    @Override public boolean tick() {
        boolean r = false;
        long now = System.currentTimeMillis();
        if (now - lastPoll > 2000 && Ui.views.contains(this)) { lastPoll = now; for (Panel p : panels) r |= p.poll(); expire(); }
        return r;
    }
    private long lastPoll;

    private void expire() {
        if (!FileJob.jobs.isEmpty()) return;
        List<Vfs> use = new ArrayList<>();
        for (Panel p : panels) use.add(p.dir.fs());
        for (View v : Ui.views) if (v.vfs() != null) use.add(v.vfs());
        VfsManager.expire(use, Config.num("vfs_timeout", 600));
    }

    public void refresh() { for (Panel p : panels) p.reload(); Ui.invalidate(); }

    private void xtermTitle() {
        if (Ui.term != null && Config.flag("xterm_title", true)) Ui.term.write("\033]0;" + Main.NAME + " [" + active().dir.toString().replaceAll("\\p{Cntrl}", "?") + "]\007");
    }

    // ---- input ----

    @Override public void handle(Key k) {
        Key b = keyBarHit(k);
        if (b != null && Config.flag("keybar", true)) k = b;
        if (k.isMouse()) { mouse(k); return; }
        if (prefix) {
            prefix = false;
            String a = Keymap.action("panel:x", k);
            if (a != null) action(a);
            return;
        }
        if (k.is("ctrl-x")) { prefix = true; return; }
        Panel p = active();
        if (p.search != null && (k.printable() || k.is("backspace") || k.is("ctrl-s") || k.is("alt-s") || k.is("esc")) && p.handle(k)) return;
        p.search = null;
        boolean empty = cmd.text.length() == 0;
        if (p.kind == Panel.Kind.TREE && empty && (k.is("enter") || k.is("f2") || k.is("f3"))) {
            if (k.is("enter")) other().cd(p.tree.current()); else p.tree.key(k);
            return;
        }
        if (empty && p.kind == Panel.Kind.LISTING) switch (k.name()) {
            case "+", "kp+" -> { action("Select"); return; }
            case "\\", "kp-" -> { if (!Config.WINDOWS || k.is("kp-") || !Config.flag("backslash_types", false)) { action("Unselect"); return; } }
            case "*", "kp*" -> { action("SelectInvert"); return; }
            default -> { }
        }
        String a = Keymap.action("panel", k);
        if (a != null && !(empty && false) && action(a)) return;
        if (k.is("enter")) { if (empty) enter(p.cur()); else runCommand(); return; }
        if (Config.flag("lynx_motion", false) && empty && p.kind == Panel.Kind.LISTING && (k.is("left") || k.is("right"))) {
            if (k.is("left")) action("CdParent"); else if (p.cur() != null && p.cur().isDir()) enter(p.cur());
            return;
        }
        boolean lineKey = !empty && (k.is("left") || k.is("right") || k.is("home") || k.is("end")) && false;
        if (!lineKey && !k.printable() && p.handle(k)) { follow(p); return; }
        if (cmd.key(k)) hpos = -1;
    }

    /** Keeps the other panel on the directory selected in a dynamic tree. */
    private void follow(Panel p) {
        if (p.kind != Panel.Kind.TREE || !p.tree.dynamic || other().dir.same(p.tree.current())) return;
        other().kind = Panel.Kind.LISTING;
        other().cd(p.tree.current());
    }

    private void mouse(Key k) {
        if (k.y() == 0 && Config.flag("menubar", true)) { if (k.is("mouse-down")) menu(Menu.hit(menus(), k.x()), true); return; }
        for (int i = 0; i < 2; i++) {
            Panel p = panels[i];
            if (k.x() < p.x || k.x() >= p.x + p.w || k.y() < p.y || k.y() >= p.y + p.h) continue;
            if (panels[cur].wantsFullWidth() && i != cur) continue;
            if (k.name().startsWith("wheel")) { for (int n = 0; n < 3; n++) p.handle(p.kind == Panel.Kind.LISTING ? Key.of(k.is("wheel-up") ? "up" : "down") : k); return; }
            if (k.is("mouse-up")) return;
            if (p.kind == Panel.Kind.QUICK || p.kind == Panel.Kind.INFO) return;
            if (!k.is("mouse-drag")) cur = i;
            if (p.kind == Panel.Kind.TREE) { if (p.tree.click(k.y() - p.y - 1) && k.is("mouse-double")) other().cd(p.tree.current()); return; }
            if (k.y() == p.y && k.is("mouse-down")) {
                if (k.x() <= p.x + 2) action("HistoryPrev"); else if (k.x() >= p.x + p.w - 2) action("HistoryNext"); else if (k.x() >= p.x + p.w - 5) action("History");
                return;
            }
            if (k.y() == p.y + 1 && k.is("mouse-down")) { if (!p.clickHeader(k.x())) action("SortDialog"); return; }
            int n = p.hit(k.x(), k.y());
            if (n < 0) return;
            if (k.is("mouse-right")) { p.move(n); p.mark(0); }
            else { p.move(n); if (k.is("mouse-double")) enter(p.cur()); }
            return;
        }
    }

    private void menu(int i) { menu(i, Config.flag("drop_menus", false)); }

    private void menu(int i, boolean dropped) {
        if (i < 0) return;
        lastMenu = i;
        String a = Menu.run(menus(), i, dropped);
        if (a != null) action(a);
    }

    // ---- commands on the command line ----

    private void runCommand() {
        String c = cmd.get().strip();
        cmd.set("");
        hpos = -1;
        if (c.isEmpty()) return;
        Config.addHistory("cmdline", c);
        if (c.equals("exit") && !Shell.usePty) { action("Quit"); return; }
        String d = Shell.cdTarget(c);
        if (d != null) { if (d.equals("-")) { if (previous != null) cdTo(previous); } else cdTo(d.isEmpty() ? "~" : searchPath(d.replace("$HOME", System.getProperty("user.home")))); return; }
        if (!active().dir.isLocal()) { Msg.error("Commands can only be run in directories of the local file system"); return; }
        execute(c);
    }

    /** Finds a relative directory in the list of the CDPATH variable, like the shells do. */
    private String searchPath(String d) {
        String cp = System.getenv("CDPATH");
        if (cp == null || !active().dir.isLocal() || d.startsWith(".") || d.contains("://") || new File(d).isAbsolute() || new File(workDir(), d).exists()) return d;
        for (String s : cp.split(File.pathSeparator)) if (!s.isEmpty() && new File(s, d).isDirectory()) return new File(s, d).getPath();
        return d;
    }

    void execute(String c) {
        String d = Shell.run(c, workDir());
        after(d);
    }

    private void after(String d) {
        if (d != null && active().dir.isLocal() && new File(d).isDirectory()) active().cd(VPath.local(d));
        refresh();
        xtermTitle();
    }

    public void cdTo(String s) { try { cdTo(VfsManager.resolve(active().dir, s)); } catch (IOException | RuntimeException e) { Msg.error("Cannot change directory\n" + (e.getMessage() == null ? e.toString() : e.getMessage())); } }

    public void cdTo(VPath p) {
        Panel a = active();
        if (a.kind != Panel.Kind.LISTING && a.kind != Panel.Kind.TREE) a.kind = Panel.Kind.LISTING;
        VPath old = a.dir;
        try { if (p.isLocal() && !p.isDir() && p.exists()) { if (VfsManager.isArchive(p.name())) p = VfsManager.enter(p); else { a.cd(p.parent(), p.name(), true); return; } } } catch (IOException e) { Msg.error(e.getMessage()); return; }
        if (a.cd(p) && !old.same(p)) { previous = old; xtermTitle(); }
    }

    private void enter(Entry e) {
        if (e == null) return;
        Panel p = active();
        VPath f = p.path(e);
        if (e.isDir()) {
            if (e.isUp() && p.panelized) { p.cd(p.dir, null, true); return; }
            if (e.isLink() && f.isLocal() && !Config.flag("cd_follows_links", true)) try { f = VPath.local(f.nio().toRealPath()); } catch (IOException ignored) { }
            cdTo(f);
            return;
        }
        String o = Macros.association(f, e, "Open");
        if (o != null) { runAssociation(o, f); return; }
        if (VfsManager.isArchive(e.name)) { try { cdTo(VfsManager.enter(f)); } catch (IOException | RuntimeException x) { Msg.error("Cannot open archive\n" + x.getMessage()); } return; }
        if (e.isExec() && f.isLocal()) {
            if (Config.flag("confirm_execute", false) && !Msg.confirm("Execute", "Run " + e.name + "?")) return;
            execute(Shell.invoke(p.panelized ? f.nio().toString() : "." + File.separator + e.name));
            return;
        }
        openExternally(f);
    }

    private void openExternally(VPath f) {
        try {
            String s = VfsManager.localCopy(f).toString();
            List<String> c = Config.WINDOWS ? List.of("rundll32", "url.dll,FileProtocolHandler", s) : Config.MAC ? List.of("open", s) : List.of("xdg-open", s);
            if (!Config.WINDOWS && !Config.MAC && (ExternalFs.which("xdg-open") == null || System.getenv("DISPLAY") == null && System.getenv("WAYLAND_DISPLAY") == null)) { viewFile(f, false, 0); return; }
            new ProcessBuilder(c).redirectErrorStream(true).redirectOutput(ProcessBuilder.Redirect.DISCARD).start();
        } catch (IOException e) { Msg.error("Cannot open the file\n" + e.getMessage()); }
    }

    /** Commands starting with %cd or %view are handled internally. */
    private void runAssociation(String c, VPath f) {
        if (c.startsWith("%cd ")) { String d = Macros.expand(c.substring(4), this, f, false); if (d != null) cdTo(d); return; }
        if (c.startsWith("%view")) { Source s = output(c, f); if (s != null) Ui.open(new Viewer(null, f.toString(), s, false).mode(viewMode(c))); return; }
        String x = Macros.expand(c, this, f, true);
        if (x == null) return;
        execute(x);
    }

    private static String viewMode(String c) { return c.startsWith("%view{") && c.indexOf('}') > 0 ? c.substring(6, c.indexOf('}')) : ""; }

    private Source output(String c, VPath f) {
        String x = Macros.expand(c.replaceFirst("^%view(\\{[^}]*})?\\s*", ""), this, f, true);
        if (x == null) return null;
        try { return Source.of(Shell.capture(x, workDir()).redirectErrorStream(true).start().getInputStream().readAllBytes()); }
        catch (IOException e) { Msg.error("Cannot run the command\n" + e.getMessage()); return null; }
    }

    // ---- viewing and editing ----

    public void viewFile(VPath f, boolean raw, int line) {
        try {
            Entry e = f.stat(true);
            if (e.isDir()) { cdTo(f); return; }
            if (!raw && !Config.flag("internal_view", true)) { external(System.getenv("PAGER"), "more", f); return; }
            Viewer v = new Viewer(f, Source.open(f), false);
            e.name = f.name();
            String c = Macros.association(f, e, "View");
            if (c != null) v.useParsed(() -> output(c, f), !raw);
            else if (ArchiveFs.detect(f.name()) == ArchiveFs.Type.SINGLE) v.useParsed(() -> {
                try { VPath d = VfsManager.enter(f); return Source.open(d.child(d.list().get(0).name)); } catch (IOException x) { Msg.error(x.getMessage()); return null; }
            }, !raw);
            if (line > 0) v.gotoLine(line);
            if (c != null && !raw) v.mode(viewMode(c));
            Config.addHistory("files", "V " + f);
            v.neighbor = d -> {
                Panel p = active();
                int i = -1;
                for (int n = 0; n < p.files.size(); n++) if (!p.files.get(n).isDir() && p.path(p.files.get(n)).same(f)) i = n;
                if (i < 0) return null;
                for (i += d; i >= 0 && i < p.files.size(); i += d) if (!p.files.get(i).isDir()) { p.move(i); return p.path(p.files.get(i)); }
                return null;
            };
            v.openOther = n -> viewFile(n, raw, 0);
            Ui.open(v);
        } catch (IOException | RuntimeException e) { Msg.error("Cannot view the file\n" + (e instanceof Exception x ? FileJob.reason(x) : "")); }
    }

    private void external(String prog, String def, VPath f) {
        try {
            if (prog == null || prog.isBlank()) prog = def;
            Path t = VfsManager.localCopy(f);
            long before = Files.getLastModifiedTime(t).toMillis();
            execute(prog + " " + Shell.quote(t.toString()));
            if (!f.isLocal() && Files.getLastModifiedTime(t).toMillis() != before && Msg.confirm("Edit", "Write the changed file back to\n" + f + "?")) {
                try (OutputStream o = f.write()) { Files.copy(t, o); }
                VfsManager.flush(f.fs());
                refresh();
            }
        } catch (IOException e) { Msg.error(FileJob.reason(e)); }
    }

    public void editFile(VPath f) {
        if (f != null && f.exists()) try {
            Entry e = f.stat(true);
            e.name = f.name();
            String c = Macros.association(f, e, "Edit");
            if (c != null) { runAssociation(c, f); return; }
        } catch (IOException ignored) { }
        if (f != null && !Config.flag("internal_edit", true)) { external(System.getenv("EDITOR"), Config.WINDOWS ? "notepad" : "vi", f); return; }
        Editor e = Editor.open(f, 0);
        if (e != null) e.onClose = this::refresh;
    }

    /** Recently viewed and edited files; the first letter tells how they were opened. */
    public static void fileHistory() {
        List<String> l = Config.history("files");
        if (l.isEmpty()) { Msg.info("Files", "No files were viewed or edited yet"); return; }
        List<String> show = new ArrayList<>();
        for (String s : l) show.add((s.startsWith("E ") ? "edit  " : "view  ") + s.substring(2));
        int i = Msg.pick("Viewed and edited files", show, l.size() - 1);
        if (i < 0) return;
        try {
            VPath p = VfsManager.resolve(cwd(), l.get(i).substring(2));
            if (l.get(i).startsWith("E ")) { Editor e = Editor.open(p, 0); if (e != null && fm != null) e.onClose = fm::refresh; }
            else if (fm != null) fm.viewFile(p, false, 0); else Ui.open(new Viewer(p, Source.open(p), false));
        } catch (IOException | RuntimeException e) { Msg.error("Cannot open the file\n" + e.getMessage()); }
    }

    private void nameEncoding(Panel p) {
        java.nio.charset.Charset c = p.dir.fs().names();
        if (c == null) { Msg.info("Encoding", p.dir.isLocal() ? "Names of local files use the encoding of the system.\nZip, tar, cpio and FTP directories can be switched here." : "The encoding of the names is fixed here"); return; }
        if ((c = Charsets.choose(c)) == null) return;
        try { p.dir.fs().names(c); p.cd(new VPath(p.dir.fs(), p.dir.isDir() ? p.dir.path() : "/"), null, false); } catch (IOException e) { Msg.error(e.getMessage()); }
    }

    private void editConfig(String name) {
        try { Editor e = Editor.open(VPath.local(Config.editable(name)), 0); if (e != null) e.onClose = () -> { Keymap.load(); Highlight.reload(); refresh(); }; }
        catch (IOException e) { Msg.error(e.getMessage()); }
    }

    /** User menu for the editor: the block is stored in a file that menu commands can read. */
    public static void editorMenu(VPath file, String block, Map<Character, String> values, Consumer<String> replace) {
        try {
            Path b = Config.file("block");
            Files.createDirectories(Config.dir);
            Files.writeString(b, block);
            values.put('b', b.toString());
            Macros.editorMenu(fm, file, values);
            String n = Files.readString(b).replace("\r\n", "\n");
            if (!n.equals(block)) replace.accept(n);
        } catch (IOException e) { Msg.error(e.getMessage()); }
    }

    // ---- screens ----

    /** Actions available in every full-screen view. */
    public static void global(String a) {
        List<View> v = Ui.views;
        switch (a) {
            case "ScreenNext" -> { if (v.size() > 1) { View f = v.remove(0); Ui.open(f); } }
            case "ScreenPrev" -> { if (v.size() > 1) { View l = v.remove(v.size() - 1); v.add(0, l); Ui.invalidate(); } }
            case "ScreenList" -> {
                List<String> l = new ArrayList<>();
                for (View x : v) l.add(x.title());
                int i = Msg.pick("Screens", l, l.size() - 1);
                if (i >= 0) Ui.open(v.get(i));
            }
            case "Shell" -> { String d = Shell.toggle(fm != null ? fm.workDir() : new File(System.getProperty("user.dir"))); if (fm != null) fm.after(d); }
            case "Skin" -> Options.skin();
            default -> { }
        }
    }

    // ---- menus ----

    private static final String[] PANEL_MENU = {"File &listing", "ListingMode", "&Quick view", "QuickView", "&Info", "Info", "&Tree", "Tree", "&Panelize", "Panelize", "-", "",
        "Listing &format...", "FormatDialog", "&Sort order...", "SortDialog", "Filt&er...", "FilterDialog", "En&coding...", "PanelEncoding", "-", "", "&Drive / mount point...", "Drive",
        "FTP lin&k...", "FtpLink", "S&hell link...", "ShellLink", "SFTP li&nk...", "SftpLink", "-", "", "&Rescan", "Reread"};

    private static Menu side(String t, String pre) {
        String[] m = PANEL_MENU.clone();
        for (int i = 1; i < m.length; i += 2) if (!m[i].isEmpty()) m[i] = pre + m[i];
        return new Menu(t, m);
    }

    private List<Menu> menuCache;

    @Override public List<Menu> menus() {
        if (menuCache != null) return menuCache;
        return menuCache = List.of(side("&Left", "0:"),
            new Menu("&File", "&View", "View", "Vie&w file...", "ViewFile", "&Filtered view", "ViewFiltered", "&Edit", "Edit", "&Copy", "Copy", "C&hmod", "ChangeMode", "&Link", "Link", "&Symlink", "LinkSymbolic", "Relative symlin&k", "LinkSymbolicRelative", "Edit s&ymlink", "LinkSymbolicEdit",
                "Ch&own", "ChangeOwn", "&Advanced chown", "ChangeOwnAdvanced", "Cha&ttr", "ChangeAttributes", "&Rename/Move", "Move", "&Mkdir", "MakeDir", "&Delete", "Delete", "&Quick cd", "CdQuick", "-", "", "Select &group", "Select", "U&nselect group", "Unselect", "&Invert selection", "SelectInvert", "-", "", "E&xit", "Quit"),
            new Menu("&Command", "&User menu", "UserMenu", "&Directory tree", "TreeDialog", "&Find file", "Find", "S&wap panels", "Swap", "Switch &panels on/off", "Shell", "&Compare directories", "CompareDirs", "C&ompare files", "CompareFiles", "E&xternal panelize", "ExternalPanelize", "&Show directory sizes", "DirSize", "-", "",
                "Command &history", "CmdHistory", "&Viewed and edited files", "FileHistory", "Di&rectory hotlist", "HotList", "&Active VFS list", "VfsList", "&Background jobs", "Jobs", "Screen lis&t", "ScreenList", "-", "", "U&ndelete files (ext2)...", "Undelete", "Browse a git revision...", "GitRevision", "Installed packages", "Packages", "-", "", "&Edit extension file", "EditExtensionsFile", "Edit &menu file", "EditUserMenu", "Edit menu file of the editor", "EditEditorMenu",  "Edit hi&ghlighting file", "EditHighlight", "Edit &keymap file", "EditKeymap"),
            new Menu("&Options", "&Configuration...", "OptConfig", "&Layout...", "OptLayout", "&Panel options...", "OptPanels", "C&onfirmation...", "OptConfirm", "&Appearance...", "OptAppearance", "&Display encoding...", "OptEncoding", "Learn &keys...", "OptKeys", "&Virtual FS...", "OptVfs", "-", "", "&Save setup", "SaveSetup", "-", "", "A&bout...", "About"),
            side("&Right", "1:"));
    }

    // ---- actions ----

    @Override public boolean action(String a) {
        if (a.startsWith("0:") || a.startsWith("1:")) { return panelAction(panels[a.charAt(0) - '0'], a.substring(2)); }
        Panel p = active();
        if (p.kind == Panel.Kind.TREE) switch (a) {
            case "Copy", "Move", "MakeDir", "Delete" -> { Ops.tree(this, p, a); return true; }
            case "Edit" -> { p.tree.dynamic = !p.tree.dynamic; follow(p); return true; }
            default -> { }
        }
        switch (a) {
            case "Help" -> Help.show("panel");
            case "FileHistory" -> fileHistory();
            case "Undelete" -> { String s = Msg.input("Undelete files", "Partition or image of an ext2 file system (root rights may be needed):", "undelete", Config.WINDOWS ? "" : "sda1"); if (s != null && !s.isBlank()) cdTo("undel://" + s.trim() + "!/"); }
            case "GitRevision" -> { String s = Msg.input("Git revision", "Branch, tag or commit:", "gitrev", "HEAD"); if (s != null && !s.isBlank()) cdTo("gitfs://" + s.trim()); }
            case "Packages" -> cdTo((ExternalFs.which("dpkg-query") != null ? "dpkg" : "rpms") + "://!/");
            case "ExtHelp" -> Help.show("ctrlx");
            case "UserMenu" -> { Macros.userMenu(this); refresh(); }
            case "View" -> { if (p.cur() != null) viewFile(p.curPath(), false, 0); }
            case "ViewRaw" -> { if (p.cur() != null) viewFile(p.curPath(), true, 0); }
            case "ViewFile" -> { String s = Msg.input("View file", "File name:", "viewfile", p.cur() == null ? "" : p.cur().name); if (s != null) try { viewFile(VfsManager.resolve(p.dir, s), true, 0); } catch (IOException e) { Msg.error(e.getMessage()); } }
            case "ViewFiltered" -> {
                String s = Msg.input("Filtered view", "Command and arguments:", "filterview", p.cur() == null ? "" : Shell.quote(p.cur().name));
                if (s != null && !s.isBlank()) { Source o = output("%view " + s, p.curPath()); if (o != null) Ui.open(new Viewer(null, s, o, false)); }
            }
            case "Edit" -> { if (p.cur() != null && !p.cur().isDir()) editFile(p.curPath()); }
            case "EditNew" -> {
                if (!Config.flag("ask_new_file", false)) { editFile(null); return true; }
                String s = Msg.input("Edit", "File name:", "editnew", "");
                if (s != null) try { editFile(s.isBlank() ? null : VfsManager.resolve(p.dir, s)); } catch (IOException e) { Msg.error(e.getMessage()); }
            }
            case "Copy" -> Ops.copyMove(this, false, false);
            case "CopySingle" -> Ops.copyMove(this, false, true);
            case "Move" -> Ops.copyMove(this, true, false);
            case "MoveSingle" -> Ops.copyMove(this, true, true);
            case "Delete" -> Ops.delete(this, false);
            case "DeleteSingle" -> Ops.delete(this, true);
            case "MakeDir" -> Ops.mkdir(this);
            case "ChangeMode" -> Ops.chmod(this);
            case "ChangeOwn" -> Ops.chown(this, false);
            case "ChangeOwnAdvanced" -> Ops.chown(this, true);
            case "ChangeAttributes" -> Ops.chattr(this);
            case "Link" -> Ops.link(this, 0);
            case "LinkSymbolic" -> Ops.link(this, 1);
            case "LinkSymbolicRelative" -> Ops.link(this, 2);
            case "LinkSymbolicEdit" -> Ops.editLink(this);
            case "Menu" -> menu(cur == 0 ? 0 : 4);
            case "MenuLast" -> menu(lastMenu, true);
            case "Quit" -> quit(Config.flag("confirm_exit", false) || Ui.views.size() > 1 || !FileJob.jobs.isEmpty());
            case "QuitQuiet" -> quit(Ui.views.size() > 1 || !FileJob.jobs.isEmpty());
            case "ChangePanel" -> { cur = 1 - cur; Panel n = active(); if (n.kind == Panel.Kind.INFO) cur = 1 - cur; if (Config.flag("chdir_panel", true)) xtermTitle(); }
            case "Select" -> Ops.select(p, true);
            case "Unselect" -> Ops.select(p, false);
            case "SelectInvert" -> { for (Entry e : p.files) if (!e.isUp() && (!e.isDir() || Config.flag("invert_dirs", false))) e.marked = !e.marked; }
            case "SelectExt" -> { String x = p.cur() == null ? "" : p.cur().ext(); boolean on = p.cur() != null && !p.cur().marked; for (Entry e : p.files) if (!e.isDir() && e.ext().equalsIgnoreCase(x)) e.marked = on; }
            case "CdParent" -> { if (p.panelized) p.cd(p.dir, null, true); else if (p.dir.parent() != null) cdTo(p.dir.parent()); }
            case "CdChild" -> { if (p.cur() != null && p.cur().isDir()) enter(p.cur()); }
            case "CdQuick" -> { Form f = new Form("Quick cd", 60); Widgets.Input i = f.input("cd", "quickcd", ""); f.buttons("&OK", "&Cancel"); if (f.ok()) cdTo(i.get().isEmpty() ? "~" : i.get()); }
            case "Reread" -> refresh();
            case "HotList" -> HotList.show(this);
            case "HotListAdd" -> HotList.add(p.dir);
            case "Swap" -> { Panel t = panels[0]; panels[0] = panels[1]; panels[1] = t; cur = 1 - cur; swapIndex(); }
            case "Search" -> { if (p.kind == Panel.Kind.LISTING) p.search = ""; }
            case "DirSize" -> Ops.dirSizes(this);
            case "PutCurrent" -> { if (p.cur() != null) put(Shell.quote(p.cur().name)); }
            case "PutTagged" -> { for (Entry e : p.selection(false)) put(Shell.quote(e.name)); }
            case "PutOtherTagged" -> { for (Entry e : other().selection(false)) put(Shell.quote(other().path(e).toString())); }
            case "PutPath" -> put(Shell.quote(p.dir.toString()));
            case "PutOtherPath" -> put(Shell.quote(other().dir.toString()));
            case "PutLink" -> { if (p.cur() != null && p.cur().link != null) put(Shell.quote(p.cur().link)); }
            case "PutOtherLink" -> { Entry e = other().cur(); if (e != null && e.link != null) put(Shell.quote(e.link)); }
            case "CycleListing" -> { String[] m = {"full", "brief", "long", "user"}; p.kind = Panel.Kind.LISTING; p.mode = m[(List.of(m).indexOf(p.mode) + 1) % 4]; }
            case "ShowHidden" -> { Config.set("show_hidden", !Config.flag("show_hidden", true)); refresh(); }
            case "HistoryPrev" -> p.goHistory(-1);
            case "HistoryNext" -> p.goHistory(1);
            case "History" -> { List<String> l = new ArrayList<>(); for (VPath v : p.history) l.add(v.toString()); int i = Msg.pick("Directory history", l, p.hpos); if (i >= 0) p.goHistory(i - p.hpos); }
            case "Sync" -> { if (other().kind != Panel.Kind.LISTING) other().kind = Panel.Kind.LISTING; other().cd(p.dir); }
            case "OpenOther" -> {
                Entry e = p.cur();
                if (e == null) return true;
                other().kind = Panel.Kind.LISTING;
                try { VPath f = p.path(e); other().cd(e.isDir() ? f : VfsManager.isArchive(e.name) ? VfsManager.enter(f) : p.dir); } catch (IOException x) { Msg.error(x.getMessage()); }
                p.move(p.sel + 1);
            }
            case "OpenOtherLink" -> { Entry e = p.cur(); if (e != null && e.isLink()) try { VPath t = VfsManager.within(p.dir, e.link); other().cd(t.isDir() ? t : t.parent(), t.name(), true); } catch (IOException x) { Msg.error(x.getMessage()); } }
            case "SplitToggle" -> Config.set("horizontal_split", !Config.flag("horizontal_split", false));
            case "SplitEqual" -> Config.set("split", 50);
            case "SplitMore" -> Config.set("split", Math.min(90, Config.num("split", 50) + 2));
            case "SplitLess" -> Config.set("split", Math.max(10, Config.num("split", 50) - 2));
            case "Complete" -> Widgets.Completion.apply(cmd, Completer::complete);
            case "CmdHistoryPrev", "CmdHistoryNext" -> {
                if (hpos < 0) { hist = Config.history("cmdline"); hpos = hist.size(); }
                hpos = Math.max(0, Math.min(hist.size(), hpos + (a.endsWith("Prev") ? -1 : 1)));
                cmd.set(hpos < hist.size() ? hist.get(hpos) : "");
            }
            case "CmdHistory" -> { List<String> l = Config.history("cmdline"); if (!l.isEmpty()) { int i = Msg.pick("Command history", l, l.size() - 1); if (i >= 0) cmd.set(l.get(i)); } }
            case "Literal" -> { Key k = Ui.nextKey(); if (k.printable()) cmd.insert(Character.toString(k.ch())); }
            case "Find" -> Find.run(this);
            case "TreeDialog" -> { VPath t = TreePane.choose("Directory tree", p); if (t != null) cdTo(t); }
            case "CompareDirs" -> Ops.compareDirs(this);
            case "CompareFiles" -> Ops.compareFiles(this);
            case "ExternalPanelize" -> Ops.externalPanelize(this);
            case "VfsList" -> Options.vfsList(this);
            case "Jobs" -> Options.jobs();
            case "QuickView", "Info", "Tree" -> panelAction(other(), a);
            case "EditEditorMenu" -> editConfig("menu.editor");
            case "EditExtensionsFile" -> editConfig("ext.ini");
            case "EditUserMenu" -> editConfig(Config.WINDOWS ? "menu.windows" : "menu.unix");
            case "EditHighlight" -> editConfig("filehighlight.ini");
            case "EditKeymap" -> editConfig("keymap.ini");
            case "OptConfig" -> { Options.configuration(); refresh(); }
            case "OptLayout" -> Options.layout();
            case "OptPanels" -> { Options.panels(); refresh(); }
            case "OptConfirm" -> Options.confirmation();
            case "OptAppearance" -> Options.skin();
            case "OptEncoding" -> { java.nio.charset.Charset c = Charsets.choose(Charsets.standard()); if (c != null) Config.set("charset", c.name()); }
            case "OptKeys" -> Options.learnKeys();
            case "OptVfs" -> Options.vfs();
            case "SaveSetup" -> { saveSetup(); Msg.info("Setup", "The setup was saved to\n" + Config.file("commander.ini")); }
            case "About" -> Msg.info("About", Main.NAME + " " + Main.VERSION + "\n\nA two-panel file manager for text terminals\nwritten in Java\n\nJava " + System.getProperty("java.version") + ", " + System.getProperty("os.name"));
            case "ScreenList", "ScreenNext", "ScreenPrev", "Shell" -> global(a);
            default -> { return panelAction(p, a); }
        }
        return true;
    }

    private void swapIndex() {
        // the panels keep their contents, only the side changes
        Panel l = panels[0], r = panels[1];
        Ini t = new Ini();
        l.save(t); r.save(t);
        Panel nl = new Panel(0, l.dir), nr = new Panel(1, r.dir);
        for (Panel[] x : new Panel[][]{{l, nl}, {r, nr}}) {
            Panel o = x[0], n = x[1];
            n.kind = o.kind; n.mode = o.mode; n.briefColumns = o.briefColumns; n.userFormat = o.userFormat; n.miniFormat = o.miniFormat; n.sort = o.sort; n.reverse = o.reverse; n.caseSens = o.caseSens;
            n.execFirst = o.execFirst; n.filter = o.filter; n.filterShell = o.filterShell; n.filterCase = o.filterCase; n.filterFilesOnly = o.filterFilesOnly;
            n.panelized = o.panelized; n.files = o.files; n.sel = o.sel; n.top = o.top; n.history.addAll(o.history); n.hpos = o.hpos;
            if (o.tree != null) n.tree = new TreePane(n);
            o.closeQuick();
            if (!n.panelized) n.reload();
        }
        panels[0] = nl; panels[1] = nr;
    }

    private void put(String s) { cmd.fresh = false; cmd.insert((cmd.pos > 0 && cmd.text.charAt(cmd.pos - 1) != ' ' ? " " : "") + s + " "); }

    private boolean panelAction(Panel p, String a) {
        switch (a) {
            case "ListingMode" -> p.kind = Panel.Kind.LISTING;
            case "QuickView", "Info", "Tree" -> {
                Panel.Kind k = a.equals("QuickView") ? Panel.Kind.QUICK : a.equals("Info") ? Panel.Kind.INFO : Panel.Kind.TREE;
                p.closeQuick();
                p.kind = p.kind == k ? Panel.Kind.LISTING : k;
                if (p.kind == Panel.Kind.TREE) p.tree = new TreePane(p);
                if (p == active() && (p.kind == Panel.Kind.QUICK || p.kind == Panel.Kind.INFO)) cur = 1 - cur;
                if (active().kind == Panel.Kind.QUICK || active().kind == Panel.Kind.INFO) active().kind = Panel.Kind.LISTING;
            }
            case "Panelize" -> { cur = p == panels[0] ? 0 : 1; Ops.externalPanelize(this); }
            case "FormatDialog" -> Options.format(p);
            case "SortDialog" -> Options.sort(p);
            case "FilterDialog" -> Options.filter(p);
            case "PanelEncoding" -> nameEncoding(p);
            case "Drive", "DriveLeft", "DriveRight" -> {
                Panel t = a.equals("DriveLeft") ? panels[0] : a.equals("DriveRight") ? panels[1] : p;
                VPath d = Options.drive(t.dir);
                if (d != null) { t.kind = Panel.Kind.LISTING; t.cd(d, null, true); }
            }
            case "FtpLink", "ShellLink", "SftpLink" -> {
                String sch = a.equals("FtpLink") ? "ftp://" : a.equals("ShellLink") ? "sh://" : "sftp://";
                String s = Msg.input(a.equals("FtpLink") ? "FTP to machine" : a.equals("ShellLink") ? "Shell link to machine" : "SFTP to machine", "Machine, as [user@]host[:port][/directory]:", "link" + sch.charAt(1), "");
                if (s == null || s.isBlank()) return true;
                cur = p == panels[0] ? 0 : 1;
                cdTo(s.contains("://") ? s : sch + s);
            }
            case "Reread" -> p.reload();
            default -> { return false; }
        }
        return true;
    }

    // ---- leaving ----

    public void saveSetup() {
        for (Panel p : panels) p.save(Config.ini);
        Config.set("active_panel", cur);
        try { Config.save(); Config.saveHistory(); } catch (IOException e) { Msg.error("Cannot save the setup: " + e.getMessage()); }
    }

    private void quit(boolean ask) {
        List<View> open = new ArrayList<>(Ui.views);
        for (View v : open) if (v != this && !v.canClose()) { Ui.open(v); return; }
        String m = !FileJob.jobs.isEmpty() ? "File operations are still running and will be aborted.\nQuit anyway?" : "Do you really want to quit?";
        if (ask && Msg.query(Main.NAME, m, false, "&Yes", "&No") != 0) return;
        for (FileJob j : new ArrayList<>(FileJob.jobs)) j.abort();
        Ui.views.clear();
    }

    /** Local directory of the active panel, reported to the calling shell. */
    public String lastDir() { return workDir().getPath(); }
}
