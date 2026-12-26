package commander.app;

import commander.Config;
import commander.edit.Editor;
import commander.tui.*;
import commander.vfs.*;
import java.io.*;
import java.nio.charset.*;
import java.util.*;
import java.util.regex.*;

/** Recursive file search by name and content with live results. */
public final class Find {
    private record Hit(VPath path, int line) {}
    private static String pattern = "*", content = "";
    private static boolean recursive = true, follow, skipHidden, shell = true, caseName, regexContent, caseContent, whole, firstHit, allCharsets;

    private final FileManager fm;
    private final List<Hit> hits = Collections.synchronizedList(new ArrayList<>());
    private volatile boolean stop, paused, done;
    private volatile String now = "";

    private Find(FileManager fm) { this.fm = fm; }

    public static void run(FileManager fm) { while (new Find(fm).ask()) { } }

    /** Returns true if the user wants to search again. */
    private boolean ask() {
        Form f = new Form("Find file", 68);
        Widgets.Input start = f.input("Start at:", "findstart", ".");
        Widgets.Check ig = f.check("Skip these &directories:", Config.flag("find_ignore", false));
        Widgets.Input igd = f.input("", "findignore", Config.str("find_ignore_dirs", ".git;.svn;node_modules"));
        f.line().columns();
        Widgets.Input name = f.input("File name:", "findname", pattern);
        Widgets.Check rec = f.check("&Find recursively", recursive), fl = f.check("Follow s&ymlinks", follow), sh = f.check("&Shell patterns", shell), cn = f.check("C&ase sensitive", caseName), hid = f.check("S&kip hidden", skipHidden);
        f.nextColumn();
        Widgets.Input text = f.input("Content:", "findcontent", content);
        Widgets.Check re = f.check("Re&gular expression", regexContent), cc = f.check("Case sens&itive", caseContent), wh = f.check("&Whole words", whole), fh = f.check("Fi&rst hit only", firstHit), ac = f.check("All c&harsets", allCharsets);
        f.endColumns().buttons("&OK", "&Tree", "&Cancel");
        f.d.focus = name;
        int r = f.run();
        if (r == 1) { VPath p = TreePane.choose("Start at", fm.active()); if (p != null) { Config.addHistory("findstart", p.toString()); start.ed.set(p.toString()); r = f.run(); } }
        if (r != 0) return false;
        pattern = name.get(); content = text.get();
        recursive = rec.on; follow = fl.on; shell = sh.on; caseName = cn.on; skipHidden = hid.on; regexContent = re.on; caseContent = cc.on; whole = wh.on; firstHit = fh.on; allCharsets = ac.on;
        Config.set("find_ignore", ig.on); Config.set("find_ignore_dirs", igd.get());
        VPath root;
        Pattern np, cp = null;
        try {
            root = VfsManager.resolve(fm.active().dir, start.get());
            np = Mask.compile(pattern.isBlank() ? shell ? "*" : "" : pattern, shell, caseName);
            if (!content.isEmpty()) cp = Pattern.compile((whole ? "(?<!\\w)(?:" : "") + (regexContent ? content : Pattern.quote(content)) + (whole ? ")(?!\\w)" : ""), caseContent ? 0 : Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE);
        } catch (PatternSyntaxException e) { Msg.error("Invalid pattern: " + e.getDescription()); return true; }
        catch (IOException e) { Msg.error(e.getMessage()); return true; }
        Set<String> ignore = ig.on ? new HashSet<>(List.of(igd.get().split("[;:]"))) : Set.of();
        Pattern c = cp;
        Thread t = new Thread(() -> { try { walk(root, np, c, ignore, new HashSet<>(), 0); } catch (RuntimeException e) { Ui.post(() -> Msg.error("Find: " + e)); } done = true; now = "Finished"; }, "find");
        t.setDaemon(true);
        t.start();
        return results(root);
    }

    private void walk(VPath dir, Pattern name, Pattern text, Set<String> ignore, Set<String> seen, int depth) {
        if (stop || depth > 200) return;
        now = "Searching " + dir;
        List<Entry> l;
        try { l = dir.list(); } catch (IOException | RuntimeException e) { return; }
        l.sort(Comparator.comparing(e -> e.name));
        for (Entry e : l) {
            while (paused && !stop) try { Thread.sleep(50); } catch (InterruptedException x) { return; }
            if (stop) return;
            if (skipHidden && e.isHidden()) continue;
            VPath p = dir.child(e.name);
            if ((name.pattern().isEmpty() || name.matcher(e.name).find()) && (text == null || !e.isDir())) { if (text == null) hits.add(new Hit(p, 0)); else grep(p, e, text); }
            if (recursive && (e.isRealDir() || follow && e.linkToDir) && !ignore.contains(e.name)) {
                if (e.linkToDir) try { if (!seen.add(p.isLocal() ? p.nio().toRealPath().toString() : p + "" + e.link)) continue; } catch (IOException x) { continue; }
                walk(p, name, text, ignore, seen, depth + 1);
            }
        }
    }

    private void grep(VPath p, Entry e, Pattern text) {
        if (!e.isRegular() && !e.isLink()) return;
        now = "Reading " + p;
        // Latin-1 keeps every byte; UTF-8 text is decoded per line when valid
        try (InputStream in = new BufferedInputStream(p.read(), 1 << 16)) {
            ByteArrayOutputStream b = new ByteArrayOutputStream();
            int line = 1;
            for (int c; ; ) {
                c = in.read();
                if (c >= 0 && c != '\n' && b.size() < 1 << 16) { b.write(c); continue; }
                String s;
                try { s = StandardCharsets.UTF_8.newDecoder().decode(java.nio.ByteBuffer.wrap(b.toByteArray())).toString(); } catch (CharacterCodingException x) { s = b.toString(StandardCharsets.ISO_8859_1); }
                boolean hit = text.matcher(s).find();
                if (!hit && allCharsets) { byte[] raw = b.toByteArray(); for (Charset x : commander.view.Charsets.singleByte()) if (text.matcher(new String(raw, x)).find()) { hit = true; break; } }
                if (hit) { hits.add(new Hit(p, line)); if (firstHit) return; }
                if (c < 0 || stop) return;
                b.reset();
                if (c == '\n') line++; else b.write(c);
            }
        } catch (IOException | RuntimeException ignored) { }
    }

    private boolean results(VPath root) {
        int w = Ui.scr.w - 4, h = Math.max(6, Ui.scr.h - 10);
        Form f = new Form("Find results", w);
        Widgets.ListBox l = f.list(new ArrayList<>(), 0, h);
        l.search = false;
        f.live(() -> now);
        f.live(() -> "Found: " + hits.size());
        f.buttons("&Chdir", "&Again", "S&top", "Pane&lize", "&View - F3", "&Edit - F4", "&Quit");
        List<Widgets.Button> b = new ArrayList<>();
        for (Widgets.Widget x : f.d.items) if (x instanceof Widgets.Button y) b.add(y);
        b.get(2).action = () -> { paused = !paused; b.get(2).label = paused ? "S&tart" : "S&top"; };
        int[] shown = {0};
        f.d.ticker = () -> {
            boolean ch = false;
            synchronized (hits) { while (shown[0] < hits.size()) { Hit x = hits.get(shown[0]++); l.items.add((x.line > 0 ? x.line + ":" : "") + x.path); ch = true; } }
            return ch || !done;
        };
        l.enter = () -> f.d.close(0);
        Runnable view = () -> { if (l.sel < hits.size()) f.d.close(4); }, edit = () -> { if (l.sel < hits.size()) f.d.close(5); };
        b.get(4).action = view; b.get(5).action = edit;
        f.d.keys = k -> { if (k.is("f3")) { view.run(); return true; } if (k.is("f4")) { edit.run(); return true; } return false; };
        int r = f.done().run();
        stop = true;
        Hit x = l.sel < hits.size() ? hits.get(l.sel) : null;
        switch (r) {
            case 0 -> { if (x != null) { fm.active().kind = Panel.Kind.LISTING; fm.active().cd(x.path.parent(), x.path.name(), true); } return false; }
            case 1 -> { return true; }
            case 3 -> { panelize(root); return false; }
            case 4 -> { panelize(root); if (x != null) fm.viewFile(x.path, false, x.line); return false; }
            case 5 -> { panelize(root); if (x != null) Editor.open(x.path, x.line); return false; }
            default -> { return false; }
        }
    }

    private void panelize(VPath root) {
        Panel p = fm.active();
        if (!p.dir.same(root) && !p.cd(root, null, true)) return;
        List<Entry> l = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        for (Hit h : new ArrayList<>(hits)) {
            String n = h.path.path().substring(Math.min(h.path.path().length(), root.path().endsWith("/") ? root.path().length() : root.path().length() + 1));
            if (!seen.add(n)) continue;
            try { Entry e = h.path.stat(false); e.name = n; l.add(e); } catch (IOException ignored) { }
        }
        p.panelize(l);
    }
}
