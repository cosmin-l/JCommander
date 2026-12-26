package commander.edit;

import commander.Config;
import commander.app.*;
import commander.edit.Buffer.Pos;
import commander.tui.*;
import commander.vfs.*;
import commander.view.*;
import java.io.*;
import java.nio.*;
import java.nio.charset.*;
import java.nio.file.*;
import java.util.*;
import java.util.regex.*;

/** Full-screen text editor. */
public final class Editor extends View {
    private VPath path;
    private final Buffer b = new Buffer();
    private Charset cs = Charsets.standard();
    private String eol = System.lineSeparator().equals("\r\n") ? "\r\n" : "\n";
    private boolean bom, overwrite, marking, columns, shiftMark;
    private int top, left, wantCol = -1, rows = 20;
    private long mtime = -1;
    private Syntax syntax;
    private boolean syntaxOn = Config.flag("edit_syntax", true);
    private final ArrayList<Integer> states = new ArrayList<>();
    private final SearchDialog search = new SearchDialog();
    private List<Key> recording;
    private static List<Key> macro = List.of();
    private Pos matchPos;
    private int matchLen;
    private int blockCol = -1;

    private static int tab() { return Math.max(1, Config.num("tab_width", 8)); }

    // ---- files ----

    /** Opens a file in a new editor, asking about locks, size and missing files as needed. */
    public static Editor open(VPath p, int line) {
        for (View v : Ui.views) if (v instanceof Editor e && p != null && p.same(e.path)) { Ui.open(e); return e; }
        Editor e = new Editor();
        try {
            if (p != null && p.exists()) {
                Entry st = p.stat(true);
                if (st.isDir()) { Msg.error("Cannot edit a directory: " + p); return null; }
                if (st.size > 64L << 20 && !Msg.confirm("Editor", "The file is large (" + Fmt.size(st.size) + "). Open it anyway?")) return null;
                e.path = p;
                if (!e.lock()) return null;
                try (InputStream in = p.read()) { e.decode(in.readAllBytes(), null); }
                e.mtime = st.mtime;
            } else { e.path = p; e.b.load(""); }
        } catch (IOException | RuntimeException x) { Msg.error("Cannot open " + p + "\n" + (x instanceof Exception y ? FileJob.reason(y) : x)); return null; }
        e.pickSyntax();
        String pos = p == null || !Config.flag("save_position", true) ? null : Config.ini.get("editpos", p.toString(), null);
        if (line > 0) e.gotoLine(line - 1);
        if (p != null) Config.addHistory("files", "E " + p);
        List<Editor> others = editors();
        if (!others.isEmpty() && !others.get(others.size() - 1).full && Ui.active() instanceof Editor) e.full = false;
        if (line <= 0 && pos != null) try { String[] t = pos.split(":"); e.b.cursor = e.b.clamp(new Pos(Integer.parseInt(t[0]), Integer.parseInt(t[1]))); e.top = Math.max(0, e.b.cursor.line() - 10); } catch (RuntimeException ignored) { }
        Ui.open(e);
        return e;
    }

    private static final String SUFFIX = ".commander-lock";
    private Path lockFile() { return path != null && path.isLocal() ? path.nio().resolveSibling("." + path.name() + SUFFIX) : null; }
    private boolean locked;

    private boolean lock() {
        Path l = lockFile();
        if (l == null || !Config.flag("edit_lock", true)) return true;
        try {
            if (Files.exists(l)) {
                String o = Files.readString(l).trim();
                boolean alive = o.matches("\\d+") && ProcessHandle.of(Long.parseLong(o)).isPresent();
                if (alive) { int r = Msg.query("File locked", path + "\nis being edited by process " + o, true, "&Ignore lock", "&Cancel"); if (r != 0) return false; }
            }
            Files.writeString(l, "" + ProcessHandle.current().pid());
            if (Config.WINDOWS) Files.setAttribute(l, "dos:hidden", true);
            l.toFile().deleteOnExit();
            locked = true;
        } catch (IOException | RuntimeException ignored) { }
        return true;
    }

    private void unlock() { if (locked) try { Files.deleteIfExists(lockFile()); } catch (IOException ignored) { } locked = false; }

    private void decode(byte[] d, Charset force) {
        bom = d.length > 2 && (d[0] & 255) == 0xEF && (d[1] & 255) == 0xBB && (d[2] & 255) == 0xBF;
        int off = bom ? 3 : 0;
        String t;
        if (force != null) cs = force;
        else if (d.length > 1 && (d[0] & 255) == 0xFF && (d[1] & 255) == 0xFE) cs = StandardCharsets.UTF_16LE;
        else if (d.length > 1 && (d[0] & 255) == 0xFE && (d[1] & 255) == 0xFF) cs = StandardCharsets.UTF_16BE;
        try { t = cs.newDecoder().onMalformedInput(CodingErrorAction.REPORT).onUnmappableCharacter(CodingErrorAction.REPORT).decode(ByteBuffer.wrap(d, off, d.length - off)).toString(); }
        catch (CharacterCodingException e) { cs = StandardCharsets.ISO_8859_1; bom = false; t = new String(d, cs); }   // lossless for any bytes
        int lf = 0, crlf = 0;
        for (int i = t.indexOf('\n'); i >= 0; i = t.indexOf('\n', i + 1)) { lf++; if (i > 0 && t.charAt(i - 1) == '\r') crlf++; }
        if (lf > 0) eol = crlf == lf ? "\r\n" : "\n";
        else if (t.indexOf('\r') >= 0) eol = "\r";
        if (eol.equals("\r\n")) t = t.replace("\r\n", "\n"); else if (eol.equals("\r")) t = t.replace('\r', '\n');
        b.load(t);
        states.clear();
    }

    private void pickSyntax() { syntax = Syntax.detect(path == null ? "" : path.name(), b.line(0)); states.clear(); b.dirtyFrom = 0; }

    private boolean save() {
        if (path == null) return saveAs();
        try {
            if (mtime >= 0 && path.exists() && path.stat(true).mtime != mtime
                && Msg.query("Warning", "The file was changed by another program since it was opened.", true, "&Overwrite", "&Cancel") != 0) return false;
            if (Config.flag("confirm_save", false) && Msg.query("Save", "Save " + path + "?", false, "&Save", "&Cancel") != 0) return false;
            if (Config.flag("check_newline", false) && !b.line(b.count() - 1).isEmpty())
                switch (Msg.query("Save", "The last line does not end with a line break. Add one?", false, "&Yes", "&No", "&Cancel")) {
                    case 0 -> { b.step(); Pos z = new Pos(b.count() - 1, b.line(b.count() - 1).length()); b.replace(z, z, "\n"); }
                    case 1 -> { }
                    default -> { return false; }
                }
            if (Config.flag("strip_trailing", false)) strip();
            String t = b.all();
            if (!eol.equals("\n")) t = t.replace("\n", eol);
            ByteBuffer bb;
            try { bb = cs.newEncoder().encode(CharBuffer.wrap(t)); }
            catch (CharacterCodingException e) {
                if (Msg.query("Encoding", "Some characters cannot be stored in " + cs + ".", true, "Save as &UTF-8", "&Cancel") != 0) return false;
                cs = StandardCharsets.UTF_8;
                bb = cs.encode(t);
            }
            byte[] d = new byte[bb.remaining()];
            bb.get(d);
            write(path, d);
            mtime = path.stat(true).mtime;
            b.saved();
            return true;
        } catch (IOException | RuntimeException e) { Msg.error("Cannot save " + path + "\n" + (e instanceof Exception x ? FileJob.reason(x) : e)); return false; }
    }

    private void write(VPath p, byte[] d) throws IOException {
        String mode = Config.str("save_mode", "safe");
        if (p.isLocal() && p.exists()) {
            Path f = p.nio().toRealPath();
            if (mode.equals("backup")) Files.copy(f, f.resolveSibling(f.getFileName() + Config.str("backup_ext", "~")), StandardCopyOption.REPLACE_EXISTING);
            if (mode.equals("safe")) {
                // keep the previous content until the new one is completely on disk
                Path t = Files.createTempFile("cmdr", null);
                Files.copy(f, t, StandardCopyOption.REPLACE_EXISTING);
                boolean ok = false;
                try { out(p, d); ok = true; } finally { if (ok) Files.delete(t); else Msg.error("The previous version was kept in\n" + t); }
                return;
            }
        }
        out(p, d);
        VfsManager.flush(p.fs());
    }

    private void out(VPath p, byte[] d) throws IOException {
        try (OutputStream o = p.write()) { if (bom) o.write(new byte[]{(byte) 0xEF, (byte) 0xBB, (byte) 0xBF}); o.write(d); }
    }

    private boolean saveAs() {
        Form f = new Form("Save as", 64);
        Widgets.Input n = f.input("Enter file name:", "saveas", path == null ? "" : path.toString());
        f.line("Line breaks");
        Widgets.Radio r = f.radio(0, "&Do not change", "&Unix format (LF)", "&Windows format (CR LF)", "&Macintosh format (CR)");
        f.buttons("&OK", "&Cancel");
        if (!f.ok() || n.get().isBlank()) return false;
        try {
            VPath p = VfsManager.resolve(FileManager.cwd(), n.get());
            if (!p.same(path) && p.exists() && !Msg.confirm("Save as", "A file already exists with this name. Overwrite it?")) return false;
            unlock();
            path = p; mtime = -1;
            if (r.sel > 0) eol = new String[]{"", "\n", "\r\n", "\r"}[r.sel];
            boolean ok = save();
            pickSyntax();
            return ok;
        } catch (IOException e) { Msg.error(e.getMessage()); return false; }
    }

    private void strip() {
        b.step();
        for (int i = 0; i < b.count(); i++) { String l = b.line(i), s = l.stripTrailing(); if (s.length() != l.length()) b.replace(new Pos(i, s.length()), new Pos(i, l.length()), ""); }
        b.cursor = b.clamp(b.cursor);
    }

    @Override public boolean canClose() {
        if (!b.modified()) return true;
        int r = Msg.query("Quit", (path == null ? "The new file" : path.toString()) + "\nwas modified. Save it before closing?", true, "&Yes", "&No", "&Cancel");
        return r == 0 ? save() : r == 1;
    }

    private void quit() {
        if (!canClose()) return;
        if (path != null && Config.flag("save_position", true)) {
            Map<String, String> m = Config.ini.section("editpos");
            m.remove(path.toString());
            m.put(path.toString(), b.cursor.line() + ":" + b.cursor.col());
            while (m.size() > 200) m.remove(m.keySet().iterator().next());
        }
        unlock();
        close();
    }

    // ---- geometry ----

    private static int visual(String l, int col) {
        int v = 0;
        for (int i = 0; i < col && i < l.length(); ) {
            int cp = l.codePointAt(i);
            v += cp == '\t' ? tab() - v % tab() : cp < 32 ? 1 : Screen.width(cp);
            i += Character.charCount(cp);
        }
        return v + Math.max(0, col - l.length());
    }

    private static int fromVisual(String l, int v) {
        int x = 0, i = 0;
        while (i < l.length()) {
            int cp = l.codePointAt(i), w = cp == '\t' ? tab() - x % tab() : cp < 32 ? 1 : Screen.width(cp);
            if (x + w > v) break;
            x += w; i += Character.charCount(cp);
        }
        return i;
    }

    /** Columns between the end of the line and a cursor that stands beyond it. */
    private int beyond;
    private int vcol() { return visual(b.line(b.cursor.line()), b.cursor.col()) + beyond; }
    private int gutter() { return Config.flag("line_numbers", false) ? Math.max(4, ("" + b.count()).length() + 1) : 0; }

    @Override public String title() { return "Edit: " + (path == null ? "[new file]" : path) + (b.modified() ? " *" : ""); }
    @Override public String context() { return "editor"; }

    private int state(int line) {
        if (b.dirtyFrom < states.size()) while (states.size() > b.dirtyFrom + 1) states.remove(states.size() - 1);
        b.dirtyFrom = Integer.MAX_VALUE;
        if (states.isEmpty()) states.add(0);
        while (states.size() <= line) states.add(syntax.line(b.line(states.size() - 1), states.get(states.size() - 1), null));
        return states.get(line);
    }

    // ---- windows ----

    /** Position of a window that does not fill the screen; all editors share one desktop between the top line and the key bar. */
    private boolean full = true;
    private int wx, wy, ww, wh;
    /** Text area after drawing. */
    private int ox, oy = 1, bw = 80;
    /** 1 while the window is moved with the arrow keys, 2 while it is resized. */
    private int winMode;
    private static Editor drag;
    private static int dragX, dragY;

    @Override public Vfs vfs() { return path == null ? null : path.fs(); }

    private static List<Editor> editors() { List<Editor> l = new ArrayList<>(); for (View v : Ui.views) if (v instanceof Editor e) l.add(e); return l; }

    private void place() {
        int sw = Ui.scr.w, sh = Ui.scr.h - 2;
        if (ww == 0) { int n = editors().indexOf(this) % 6; ww = sw * 3 / 4; wh = sh * 3 / 4; wx = 2 + n * 3; wy = 2 + n; }
        ww = Math.max(20, Math.min(ww, sw)); wh = Math.max(5, Math.min(wh, sh));
        wx = Math.max(0, Math.min(wx, sw - ww)); wy = Math.max(1, Math.min(wy, 1 + sh - wh));
    }

    private void fullscreen(boolean on) { full = on; if (!on) place(); winMode = 0; }

    private void windowKey(Key k) {
        int dx = k.is("left") ? -1 : k.is("right") ? 1 : k.is("ctrl-left") ? -8 : k.is("ctrl-right") ? 8 : 0, dy = k.is("up") ? -1 : k.is("down") ? 1 : 0;
        if (dx == 0 && dy == 0) { winMode = 0; return; }
        if (winMode == 1) { wx += dx; wy += dy; } else { ww += dx; wh += dy; }
        place();
    }

    /** Handles clicks on frames. Returns true if the event was used up. */
    private boolean windowMouse(Key k) {
        if (drag != null) {
            if (k.is("mouse-drag")) { if (drag.winMode == 3) { drag.wx = k.x() - dragX; drag.wy = k.y() - dragY; } else { drag.ww = k.x() - drag.wx + 1; drag.wh = k.y() - drag.wy + 1; } drag.place(); return true; }
            if (k.is("mouse-up")) { drag.winMode = 0; drag = null; return true; }
        }
        if (k.y() == 0 || full) return false;
        List<Editor> l = editors();
        for (int i = l.size() - 1; i >= 0; i--) {
            Editor e = l.get(i);
            boolean in = e.full || k.x() >= e.wx && k.x() < e.wx + e.ww && k.y() >= e.wy && k.y() < e.wy + e.wh;
            if (!in) continue;
            if (e != this) { if (k.is("mouse-down") || k.is("mouse-double")) { Ui.open(e); e.handle(k); } return true; }
            if (!k.is("mouse-down") && !k.is("mouse-double")) return false;
            if (k.y() == wy) {
                if (k.x() >= wx + ww - 4 && k.x() < wx + ww - 1) action("Quit");
                else if (k.x() >= wx + ww - 7 && k.x() < wx + ww - 4 || k.is("mouse-double")) fullscreen(true);
                else { drag = this; winMode = 3; dragX = k.x() - wx; dragY = k.y() - wy; }
                return true;
            }
            if (k.y() == wy + wh - 1) { if (k.x() >= wx + ww - 2) { drag = this; winMode = 4; } return true; }
            return k.x() == wx || k.x() == wx + ww - 1;
        }
        return true;
    }

    // ---- drawing ----

    @Override public void draw(Screen s) {
        long st = Skin.get("statusbar._default_");
        Pos c = b.cursor;
        String l0 = b.line(c.line());
        String ch = c.col() < l0.length() ? String.format("U+%04X", l0.codePointAt(c.col())) : c.line() < b.count() - 1 ? "<LF>" : "<EOF>";
        String r = String.format(" %s%s%s %d:%d/%d  %s  %s  %s ", overwrite ? "O" : "-", b.modified() ? "M" : "-", recording != null ? "R" : marking ? "B" : "-", c.line() + 1, vcol() + 1, b.count(), ch, cs.name(), eol.equals("\n") ? "LF" : eol.equals("\r") ? "CR" : "CRLF");
        String name = winMode == 1 ? "Arrows move the window, Enter ends" : winMode == 2 ? "Arrows resize the window, Enter ends" : path == null ? "[new file]" : path.toString();
        s.cell(0, 0, s.w, Screen.pad(" " + Screen.fit(name, Math.max(4, s.w - r.length() - 2)), Math.max(0, s.w - r.length()), false) + r, st);
        if (full) drawBody(s, 0, 1, s.w, s.h - 2, true);
        else {
            s.fill(0, 1, s.w, s.h - 2, ' ', Skin.get("editor._default_"));
            List<Editor> l = editors();
            l.remove(this);
            l.add(this);
            int from = 0;
            for (int i = 0; i < l.size(); i++) if (l.get(i).full) from = i;
            for (Editor e : l.subList(from, l.size())) e.frame(s, e == this);
        }
        s.cursor(ox + gutter() + vcol() - left, oy + c.line() - top);
        keyBar(s, "Help", "Save", "Mark", "Replac", "Copy", "Move", "Search", "Delete", "PullDn", "Quit");
    }

    private void frame(Screen s, boolean active) {
        if (full) { drawBody(s, 0, 1, s.w, s.h - 2, active); return; }
        place();
        long a = Skin.get(active ? "editor.editbold" : "editor.editlinestate");
        s.box(wx, wy, ww, wh, a, active);
        s.text(wx + 2, wy, " " + Screen.fit((path == null ? "[new file]" : path.toString()) + (b.modified() ? " *" : ""), Math.max(1, ww - 14)) + " ", a, ww - 9);
        s.text(wx + ww - 7, wy, "[^][X]", a, 6);
        s.text(wx + 2, wy + wh - 1, " " + (b.cursor.line() + 1) + ":" + (vcol() + 1) + " ", a, ww - 4);
        drawBody(s, wx + 1, wy + 1, ww - 2, wh - 2, active);
    }

    private void drawBody(Screen s, int ox, int oy, int bw, int bh, boolean active) {
        this.ox = ox; this.oy = oy; this.bw = bw;
        long def = Skin.get("editor._default_"), mk = Skin.get("editor.editmarked"), ws = Skin.get("editor.editwhitespace"), num = Skin.get("editor.editlinestate");
        Pos c = b.cursor;
        rows = Math.max(1, bh);
        int g = gutter(), w = bw - g, x0 = ox + g, end = ox + bw;
        if (c.line() < top) top = c.line();
        if (c.line() >= top + rows) top = c.line() - rows + 1;
        top = Math.max(0, Math.min(top, b.count() - 1));
        int v = vcol();
        if (v < left) left = Math.max(0, v - 8);
        if (v >= left + w) left = v - w + 8;
        boolean showTabs = Config.flag("visible_tabs", true), showTrail = Config.flag("visible_trailing", true);
        Pos ma = b.hasMark() ? b.start() : null, me = b.hasMark() ? b.end() : null;
        int va = 0, ve = 0;
        if (ma != null && columns) { int x = visual(b.line(b.markA.line()), b.markA.col()), y = marking && blockCol >= 0 ? blockCol : visual(b.line(b.markB.line()), b.markB.col()); va = Math.min(x, y); ve = Math.max(x, y); }
        int margin = Config.num("right_margin", 0);
        Pos pair = active && Config.flag("show_bracket", true) ? bracket(400) : null;
        for (int y = 0; y < rows; y++) {
            int ln = top + y, sy = oy + y;
            s.fill(ox, sy, bw, 1, ' ', def);
            if (g > 0) s.cell(ox, sy, g, ln < b.count() ? Fmt.pad("" + (ln + 1), g - 1) + (b.bookmarks.contains(ln) ? "*" : " ") : "", num);
            if (ln >= b.count()) continue;
            boolean book = g == 0 && b.bookmarks.contains(ln);
            if (book) s.fill(ox, sy, bw, 1, ' ', Skin.get("editor.bookmark"));
            String l = b.line(ln);
            byte[] colors = null;
            if (syntax != null && syntaxOn && l.length() < 20000) { colors = new byte[l.length()]; syntax.line(l, state(ln), colors); }
            int x = 0, trail = l.stripTrailing().length();
            for (int i = 0; i < l.length() && x < left + w; ) {
                int cp = l.codePointAt(i), n = Character.charCount(cp);
                int cw = cp == '\t' ? tab() - x % tab() : cp < 32 ? 1 : Screen.width(cp);
                long a = colors == null || colors[i] == 0 ? def : Style.withFg(def, Skin.get(Syntax.STYLES[colors[i]]));
                if (book) a = Skin.get("editor.bookmark");
                boolean in = ma != null && (columns ? ln >= ma.line() && ln <= me.line() && x >= va && x < ve
                    : (ln > ma.line() || ln == ma.line() && i >= ma.col()) && (ln < me.line() || ln == me.line() && i < me.col()));
                if (in) a = mk;
                if (matchPos != null && matchPos.line() == ln && i >= matchPos.col() && i < matchPos.col() + matchLen) a = Skin.get("editor.editbold");
                if (pair != null && (pair.line() == ln && pair.col() == i || c.line() == ln && c.col() == i)) a = Skin.get("editor.editbold");
                int px = x0 + x - left;
                if (cp == '\t') {
                    for (int k = 0; k < cw; k++) if (px + k >= x0 && px + k < end) s.put(px + k, sy, showTabs && k == 0 ? '►' : showTabs && k < cw - 1 && cw > 2 ? '─' : ' ', in ? a : showTabs ? ws : a);
                } else if (px >= x0 && px < end) {
                    if (cp == ' ' && showTrail && i >= trail) s.put(px, sy, '·', in ? a : ws);
                    else s.text(px, sy, cp < 32 ? "^" : Character.toString(cp), a, Math.min(2, end - px));
                }
                x += cw; i += n;
            }
            int eolX = x0 + x - left;
            if (ma != null && !columns && ln >= ma.line() && ln < me.line() && x >= left && eolX < end) s.put(eolX, sy, ' ', mk);
            if (margin > 0 && margin >= left && x <= margin && x0 + margin - left < end) s.put(x0 + margin - left, sy, '│', ws);
        }
    }

    // ---- movement ----

    private void go(Pos p) { b.cursor = b.clamp(p); wantCol = -1; blockCol = -1; beyond = 0; }

    private void vertical(int d) {
        int v = wantCol >= 0 ? wantCol : vcol(), l = Math.max(0, Math.min(b.count() - 1, b.cursor.line() + d));
        b.cursor = new Pos(l, fromVisual(b.line(l), v));
        beyond = 0;
        if (Config.flag("cursor_beyond", false) && b.cursor.col() == b.line(l).length()) beyond = Math.max(0, v - vcol());
        wantCol = v;
        blockCol = columns && marking ? v : -1;
    }

    private void gotoLine(int l) { go(new Pos(l, 0)); top = Math.max(0, b.cursor.line() - rows / 2); }

    private static boolean wc(char c) { return Character.isLetterOrDigit(c) || c == '_'; }

    private Pos wordLeft() {
        int l = b.cursor.line(), c = b.cursor.col();
        if (c == 0) return l == 0 ? b.cursor : new Pos(l - 1, b.line(l - 1).length());
        String s = b.line(l);
        while (c > 0 && !wc(s.charAt(c - 1))) c--;
        while (c > 0 && wc(s.charAt(c - 1))) c--;
        return new Pos(l, c);
    }

    private Pos wordRight() {
        int l = b.cursor.line(), c = b.cursor.col();
        String s = b.line(l);
        if (c >= s.length()) return l == b.count() - 1 ? b.cursor : new Pos(l + 1, 0);
        while (c < s.length() && wc(s.charAt(c))) c++;
        while (c < s.length() && !wc(s.charAt(c))) c++;
        return new Pos(l, c);
    }

    private boolean motion(String n) {
        Pos c = b.cursor;
        String l = b.line(c.line());
        switch (n) {
            case "left" -> { if (beyond > 0) { int n1 = beyond - 1; go(c); beyond = n1; } else go(c.col() > 0 ? new Pos(c.line(), l.offsetByCodePoints(c.col(), -1)) : c.line() > 0 ? new Pos(c.line() - 1, Integer.MAX_VALUE) : c); }
            case "right" -> { if (c.col() == l.length() && Config.flag("cursor_beyond", false)) { int n1 = beyond + 1; go(c); beyond = n1; } else go(c.col() < l.length() ? new Pos(c.line(), l.offsetByCodePoints(c.col(), 1)) : c.line() < b.count() - 1 ? new Pos(c.line() + 1, 0) : c); }
            case "up" -> vertical(-1);
            case "down" -> vertical(1);
            case "pgup" -> { top = Math.max(0, top - rows + 1); vertical(-rows + 1); }
            case "pgdn" -> { top = Math.min(Math.max(0, b.count() - 1), top + rows - 1); vertical(rows - 1); }
            case "home" -> {
                int f = 0;
                while (f < l.length() && l.charAt(f) <= ' ') f++;
                go(new Pos(c.line(), Config.flag("smart_home", true) && c.col() != f ? f : 0));
            }
            case "end" -> go(new Pos(c.line(), l.length()));
            case "ctrl-home", "ctrl-pgup", "alt-<" -> go(new Pos(0, 0));
            case "ctrl-end", "ctrl-pgdn", "alt->" -> go(new Pos(b.count() - 1, Integer.MAX_VALUE));
            case "ctrl-left" -> go(wordLeft());
            case "ctrl-right" -> go(wordRight());
            case "ctrl-up", "wheel-up" -> { int d = n.startsWith("w") ? 3 : 1; top = Math.max(0, top - d); if (c.line() >= top + rows) vertical(top + rows - 1 - c.line()); }
            case "ctrl-down", "wheel-down" -> { int d = n.startsWith("w") ? 3 : 1; top = Math.min(b.count() - 1, top + d); if (c.line() < top) vertical(top - c.line()); }
            default -> { return false; }
        }
        return true;
    }

    // ---- input ----

    @Override public void handle(Key k) {
        Key kb = keyBarHit(k);
        if (kb != null) k = kb;
        if ((winMode == 1 || winMode == 2) && !k.isMouse()) { windowKey(k); return; }
        if (k.isMouse() && windowMouse(k)) return;
        String a = Keymap.action("editor", k);
        if (replaying > 0) replaying--;
        else if (recording == null && Config.ini.sections.getOrDefault("editor_macros", Map.of()).containsKey(k.name())) { play(unpack(Config.ini.get("editor_macros", k.name(), ""))); return; }
        if (recording != null && !"MacroRecord".equals(a) && !k.isMouse()) recording.add(k);
        matchPos = null;
        if (a != null) { b.step(); if (action(a)) return; }
        String n = k.name();
        if (k.isMouse()) { if (!motion(n)) mouse(k); return; }
        if (n.startsWith("shift-") || n.startsWith("ctrl-shift-") || n.startsWith("alt-shift-")) {
            String m = n.replace("shift-", "").replace("alt-", "");
            Pos old = b.cursor;
            if (motion(m)) {
                if (!shiftMark && !marking) { b.markA = old; columns = n.startsWith("alt-"); }
                marking = false; shiftMark = true;
                b.markB = b.cursor;
                return;
            }
        }
        if (motion(n)) { if (marking) b.markB = b.cursor; else if (shiftMark && !Config.flag("persistent_blocks", true)) { shiftMark = false; b.markA = b.markB = null; } else shiftMark = false; return; }
        if (k.is("paste")) { b.step(); insert(k.text()); return; }
        switch (n) {
            case "enter" -> newline();
            case "backspace", "ctrl-h" -> backspace();
            case "delete", "ctrl-d" -> {
                b.step();
                if (shiftMark && b.hasMark()) { deleteBlock(); return; }
                Pos c = b.cursor, e = c.col() < b.line(c.line()).length() ? new Pos(c.line(), b.line(c.line()).offsetByCodePoints(c.col(), 1)) : c.line() < b.count() - 1 ? new Pos(c.line() + 1, 0) : c;
                b.replace(c, e, "");
            }
            case "tab" -> { if (b.hasMark() && b.start().line() != b.end().line()) indent(1); else { b.step(); insertTab(); } }
            case "shift-tab" -> indent(-1);
            case "insert" -> overwrite = !overwrite;
            case "esc" -> { b.markA = b.markB = null; marking = shiftMark = false; }
            default -> { if (k.printable()) type(Character.toString(k.ch())); }
        }
        if (marking) b.markB = b.cursor;
    }

    private void mouse(Key k) {
        if (k.is("mouse-up")) { return; }
        if (k.y() == 0) { if (k.is("mouse-down")) menu(0, true); return; }
        int l = Math.max(0, Math.min(b.count() - 1, top + k.y() - oy));
        Pos p = new Pos(l, fromVisual(b.line(l), Math.max(0, k.x() - ox - gutter() + left)));
        if (k.is("mouse-down")) { go(p); b.markA = p; b.markB = p; marking = false; shiftMark = true; columns = false; }
        else if (k.is("mouse-drag")) { go(p); b.markB = p; }
        else if (k.is("mouse-double")) {
            String s = b.line(l);
            int x = p.col(), y = x;
            while (x > 0 && wc(s.charAt(x - 1))) x--;
            while (y < s.length() && wc(s.charAt(y))) y++;
            b.markA = new Pos(l, x); b.markB = new Pos(l, y); shiftMark = true;
        }
    }

    private void insert(String s) {
        if (shiftMark && b.hasMark() && !Config.flag("persistent_blocks", true)) deleteBlock();
        if (beyond > 0) { int from = vcol() - beyond; String fill = spaces(from, from + beyond); go(b.replace(b.cursor, b.cursor, fill)); }
        go(b.replace(b.cursor, b.cursor, s));
    }

    private void type(String s) {
        if (Config.flag("group_undo", true)) b.typingStep(s); else b.step();
        Pos c = b.cursor;
        String l = b.line(c.line());
        if (overwrite && c.col() < l.length()) go(b.replace(c, new Pos(c.line(), l.offsetByCodePoints(c.col(), 1)), s));
        else insert(s);
        int margin = Config.num("word_wrap_col", 72);
        if (Config.str("wrap_mode", "none").equals("dynamic")) { if (!s.equals(" ")) reflow(margin); return; }
        if (Config.str("wrap_mode", "none").equals("typewriter") && vcol() > margin) {
            String t = b.line(b.cursor.line());
            int cut = t.lastIndexOf(' ', Math.min(fromVisual(t, margin), t.length()));
            if (cut > 0) {
                int rest = b.cursor.col() - cut - 1;
                Pos p = b.replace(new Pos(b.cursor.line(), cut), new Pos(b.cursor.line(), cut + 1), "\n");
                go(new Pos(p.line(), Math.max(0, rest)));
            }
        }
    }

    /** Moves words that do not fit to the next line of the paragraph while the user types. */
    private void reflow(int margin) {
        for (int i = b.cursor.line(); i < b.count(); i++) {
            String l = b.line(i);
            if (visual(l, l.stripTrailing().length()) <= margin) return;
            String ind = l.substring(0, l.length() - l.stripLeading().length());
            int cut = l.lastIndexOf(' ', Math.min(fromVisual(l, margin), l.length()));
            if (cut < ind.length()) cut = l.indexOf(' ', ind.length());          // one very long word
            if (cut < ind.length() || cut < 0 || l.substring(cut).isBlank()) return;
            Pos c = b.cursor;
            String rest = l.substring(cut + 1);
            boolean join = i + 1 < b.count() && !b.line(i + 1).isBlank();
            if (join) { String n = b.line(i + 1); b.replace(new Pos(i, cut), new Pos(i + 1, n.length() - n.stripLeading().length()), "\n" + ind + rest + " "); }
            else b.replace(new Pos(i, cut), new Pos(i, l.length()), "\n" + ind + rest);
            go(c.line() == i && c.col() > cut ? new Pos(i + 1, ind.length() + c.col() - cut - 1) : c);
        }
    }

    private static String spaces(int from, int to) {
        if (Config.flag("fill_tabs", false)) return " ".repeat(Math.max(0, to - from));
        StringBuilder sb = new StringBuilder();
        while (from < to) { int n = from + tab() - from % tab(); if (n <= to) { sb.append('\t'); from = n; } else { sb.append(' '); from++; } }
        return sb.toString();
    }

    private void insertTab() {
        int v = vcol(), step = Config.flag("half_tabs", false) ? Math.max(1, tab() / 2) : tab();
        insert(Config.flag("fill_tabs", false) || step != tab() ? spaces(v, v + step - v % step) : "\t");
    }

    private void newline() {
        b.step();
        Pos c = b.cursor;
        String l = b.line(c.line()), ind = "";
        if (Config.flag("autoindent", true)) { int i = 0; while (i < l.length() && i < c.col() && (l.charAt(i) == ' ' || l.charAt(i) == '\t')) i++; ind = l.substring(0, i); }
        insert("\n" + ind);
    }

    private void backspace() {
        b.step();
        if (shiftMark && b.hasMark()) { deleteBlock(); return; }
        Pos c = b.cursor;
        if (beyond > 0) { motion("left"); return; }
        if (c.col() == 0) { if (c.line() > 0) go(b.replace(new Pos(c.line() - 1, b.line(c.line() - 1).length()), c, "")); return; }
        String l = b.line(c.line());
        int from = l.offsetByCodePoints(c.col(), -1);
        if (Config.flag("backspace_tabs", true) && Config.flag("fill_tabs", false) && l.substring(0, c.col()).isBlank() && l.charAt(from) == ' ') {
            int v = vcol(), t = (v - 1) / tab() * tab();
            while (from > 0 && l.charAt(from - 1) == ' ' && visual(l, from) > t) from--;
        }
        go(b.replace(new Pos(c.line(), from), c, ""));
    }

    private void indent(int d) {
        b.step();
        int a = b.cursor.line(), e = a;
        if (b.hasMark()) { a = b.start().line(); e = b.end().col() == 0 && b.end().line() > a ? b.end().line() - 1 : b.end().line(); }
        String unit = Config.flag("fill_tabs", false) ? " ".repeat(tab()) : "\t";
        for (int i = a; i <= e; i++) {
            String l = b.line(i);
            if (d > 0) { if (!l.isEmpty()) b.replace(new Pos(i, 0), new Pos(i, 0), unit); }
            else { int n = 0; while (n < l.length() && n < tab() && l.charAt(n) == ' ') n++; if (n == 0 && l.startsWith("\t")) n = 1; b.replace(new Pos(i, 0), new Pos(i, n), ""); }
        }
        b.cursor = b.clamp(b.cursor);
    }

    // ---- blocks ----

    private int[] columnRange() { int x = visual(b.line(b.markA.line()), b.markA.col()), y = visual(b.line(b.markB.line()), b.markB.col()); return new int[]{Math.min(x, y), Math.max(x, y)}; }

    private String blockText() {
        if (!b.hasMark()) return "";
        if (!columns) return b.text(b.start(), b.end());
        int[] r = columnRange();
        List<String> l = new ArrayList<>();
        for (int i = b.start().line(); i <= b.end().line(); i++) { String s = b.line(i); l.add(s.substring(fromVisual(s, r[0]), fromVisual(s, r[1]))); }
        return String.join("\n", l);
    }

    private void deleteBlock() {
        if (!b.hasMark()) return;
        if (!columns) { Pos s = b.start(); b.replace(s, b.end(), ""); go(s); }
        else {
            int[] r = columnRange();
            int a = b.start().line(), e = b.end().line();
            for (int i = a; i <= e; i++) { String s = b.line(i); b.replace(new Pos(i, fromVisual(s, r[0])), new Pos(i, fromVisual(s, r[1])), ""); }
            go(new Pos(a, fromVisual(b.line(a), r[0])));
        }
        b.markA = b.markB = null; marking = shiftMark = false;
    }

    private void insertColumns(String t) {
        int v = vcol(), l = b.cursor.line();
        String[] p = t.split("\n", -1);
        int w = 0;
        for (String s : p) w = Math.max(w, Screen.width(s));
        for (String s : p) {
            if (l >= b.count()) { Pos e = new Pos(b.count() - 1, b.line(b.count() - 1).length()); b.replace(e, e, "\n"); }
            String c = b.line(l);
            int at = fromVisual(c, v);
            String padL = at == c.length() ? " ".repeat(Math.max(0, v - visual(c, at))) : "";
            Pos q = new Pos(l, at);
            b.replace(q, q, padL + (at < c.length() ? Screen.pad(s, w, false) : s));
            l++;
        }
    }

    private void copyBlock(boolean move) {
        if (!b.hasMark()) return;
        String t = blockText();
        Pos c = b.cursor;
        if (columns) {
            int v = vcol();
            if (move) { int[] r = columnRange(); boolean inside = c.line() >= b.start().line() && c.line() <= b.end().line(); deleteBlock(); if (inside && v >= r[1]) v -= r[1] - r[0]; go(new Pos(c.line(), fromVisual(b.line(c.line()), v))); }
            insertColumns(t);
            return;
        }
        if (!move) { Pos e = b.replace(c, c, t); b.markA = c; b.markB = e; go(Config.flag("cursor_after_block", true) ? e : c); shiftMark = marking = false; return; }
        Pos s = b.start(), e = b.end();
        if (c.compareTo(s) >= 0 && c.compareTo(e) <= 0) return;
        if (c.compareTo(e) > 0) {                           // insert first, then remove the earlier original
            Pos z = b.replace(c, c, t);
            b.markA = c; b.markB = z;
            b.replace(s, e, "");
        } else { b.replace(s, e, ""); b.markB = b.replace(c, c, t); b.markA = c; }
        go(b.markB);
        shiftMark = marking = false;
    }

    // ---- search ----

    private boolean find(Pos from, boolean back) {
        for (int n = 0, l = from.line(); l >= 0 && l < b.count(); l += back ? -1 : 1, n++) {
            Matcher m = search.pattern.matcher(b.line(l));
            int s = -1, e = -1;
            if (!back) { int at = n == 0 ? from.col() : 0; if (at <= b.line(l).length() && m.find(at)) { s = m.start(); e = m.end(); } }
            else { int at = 0; while (at <= b.line(l).length() && m.find(at) && (n > 0 || m.start() < from.col())) { s = m.start(); e = m.end(); at = Math.max(m.start() + 1, 1); } }
            if (s >= 0) { found = m; matchPos = new Pos(l, s); matchLen = e - s; if (back) { m.reset(); m.find(s); } return true; }
        }
        return false;
    }
    private Matcher found;

    private void doSearch(boolean again) {
        if (!again || search.pattern == null) {
            String w = b.hasMark() && b.start().line() == b.end().line() ? blockText() : null;
            if (w != null && !w.isEmpty()) search.text = w;
            int r = search.ask(false, false, true);
            if (r < 0) return;
            if (r == 1) {
                int n = 0;
                for (int i = 0; i < b.count(); i++) if (search.pattern.matcher(b.line(i)).find()) { b.bookmarks.add(i); n++; }
                Msg.info("Search", n + " lines were bookmarked");
                return;
            }
        }
        if (!find(b.cursor, search.backwards)) { Msg.info("Search", "Search string not found"); return; }
        showMatch();
    }

    private void showMatch() {
        Pos p = matchPos;
        go(search.backwards ? p : new Pos(p.line(), p.col() + matchLen));
        if (p.line() < top || p.line() >= top + rows) top = Math.max(0, p.line() - rows / 2);
    }

    private String replacement() {
        if (search.type == 0) return search.replace;
        String r = search.replace;
        StringBuilder sb = new StringBuilder();
        int g = 1;
        for (int i = 0; i < r.length(); i++) {
            char c = r.charAt(i);
            if (c == '\\' && i + 1 < r.length()) {
                char d = r.charAt(++i);
                if (Character.isDigit(d)) { int n = d - '0'; if (n <= found.groupCount() && found.group(n) != null) sb.append(found.group(n)); }
                else sb.append(d == 'n' ? '\n' : d == 't' ? '\t' : d);
            } else if (search.type == 1 && c == '&') sb.append(found.group());
            else if (search.type == 3 && c == '*') { if (g <= found.groupCount() && found.group(g) != null) sb.append(found.group(g)); g++; }
            else sb.append(c);
        }
        return sb.toString();
    }

    private void doReplace(boolean again) {
        if ((!again || search.pattern == null) && search.ask(true, false, false) != 0) return;
        boolean all = false, back = search.backwards;
        Pos lo = search.inSelection && b.hasMark() ? b.start() : null, hi = lo == null ? null : b.end();
        Pos at = lo == null ? b.cursor : back ? hi : lo;
        int n = 0;
        while (find(at, back)) {
            Pos p = matchPos, e = new Pos(p.line(), p.col() + matchLen);
            if (hi != null && (p.compareTo(lo) < 0 || e.compareTo(hi) > 0)) break;
            int r = 0;
            if (!all) {
                go(e);
                if (p.line() < top || p.line() >= top + rows) top = Math.max(0, p.line() - rows / 2);
                Form f = new Form("Confirm replace", 50);
                f.text(Screen.fit(found.group(), 40)).text("Replace with:").text(Screen.fit(replacement(), 40)).buttons("&Replace", "A&ll", "&Skip", "&Cancel");
                f.done().fy = p.line() - top < rows / 2 ? Math.max(0, Ui.scr.h - 9) : 2;
                r = f.d.run();
                if (r < 0 || r == 3) break;
                if (r == 1) all = true;
            }
            if (r == 2) at = back ? p : matchLen == 0 ? new Pos(p.line(), p.col() + 1) : e;
            else {
                int before = b.count(), len = b.line(e.line()).length();
                Pos z = b.replace(p, e, replacement());
                n++;
                if (hi != null && hi.line() >= e.line()) hi = hi.line() == e.line() ? new Pos(z.line(), z.col() + hi.col() - e.col()) : new Pos(hi.line() + b.count() - before, hi.col());
                go(z);
                at = back ? p : matchLen == 0 ? new Pos(z.line(), z.col() + 1) : z;
                if (len == 0 && matchLen == 0) at = new Pos(z.line() + 1, 0);
            }
            if (at.line() >= b.count()) break;
            if (!back && at.col() > b.line(at.line()).length()) at = new Pos(at.line() + 1, 0);
        }
        matchPos = null;
        Msg.info("Replace", n + (n == 1 ? " replacement made" : " replacements made"));
    }

    private void matchBracket() { Pos p = bracket(Integer.MAX_VALUE); if (p != null) go(p); }

    /** Position of the bracket that belongs to the one under the cursor, looking at a limited number of lines. */
    private Pos bracket(int limit) {
        String open = "({[<", close = ")}]>";
        Pos c = b.cursor;
        String l = b.line(c.line());
        if (c.col() >= l.length()) return null;
        char ch = l.charAt(c.col());
        int o = open.indexOf(ch), z = close.indexOf(ch);
        if (o < 0 && z < 0) return null;
        char other = o >= 0 ? close.charAt(o) : open.charAt(z);
        int d = o >= 0 ? 1 : -1, depth = 0, x = c.col();
        for (int i = c.line(); i >= 0 && i < b.count() && limit-- > 0; i += d) {
            String s = b.line(i);
            if (i != c.line()) x = d > 0 ? 0 : s.length() - 1;
            for (; x >= 0 && x < s.length(); x += d) {
                if (s.charAt(x) == ch) depth++;
                else if (s.charAt(x) == other && --depth == 0) return new Pos(i, x);
            }
        }
        return null;
    }

    // ---- text tools ----

    private void formatParagraph() {
        int l = b.cursor.line();
        if (b.line(l).isBlank()) return;
        int a = l, e = l, w = Config.num("word_wrap_col", 72);
        while (a > 0 && !b.line(a - 1).isBlank()) a--;
        while (e < b.count() - 1 && !b.line(e + 1).isBlank()) e++;
        String ind = b.line(a).substring(0, b.line(a).length() - b.line(a).stripLeading().length());
        StringBuilder out = new StringBuilder(), cur = new StringBuilder(ind);
        boolean firstWord = true;
        for (String word : b.text(new Pos(a, 0), new Pos(e, b.line(e).length())).strip().split("\\s+")) {
            if (!firstWord && visual(cur.toString(), cur.length()) + 1 + Screen.width(word) > w) { out.append(cur).append('\n'); cur = new StringBuilder(ind); firstWord = true; }
            if (!firstWord) cur.append(' ');
            cur.append(word);
            firstWord = false;
        }
        go(b.replace(new Pos(a, 0), new Pos(e, b.line(e).length()), out.append(cur).toString()));
    }

    private void sortBlock() {
        if (!b.hasMark()) { Msg.error("Mark a block first"); return; }
        Form f = new Form("Sort", 50);
        Widgets.Check r = f.check("&Reverse order", false), n = f.check("&Numeric", false), i = f.check("&Ignore case", false), u = f.check("Remove &duplicates", false);
        f.buttons("&OK", "&Cancel");
        if (!f.ok()) return;
        int a = b.start().line(), e = b.end().col() == 0 && b.end().line() > a ? b.end().line() - 1 : b.end().line();
        List<String> l = new ArrayList<>(b.lines.subList(a, e + 1));
        Comparator<String> c = n.on ? Comparator.comparingDouble(Editor::number) : i.on ? String.CASE_INSENSITIVE_ORDER : Comparator.naturalOrder();
        l.sort(r.on ? c.reversed() : c);
        if (u.on) l = new ArrayList<>(new LinkedHashSet<>(l));
        b.replace(new Pos(a, 0), new Pos(e, b.line(e).length()), String.join("\n", l));
    }

    private static double number(String s) { Matcher m = Pattern.compile("^\\s*[-+]?\\d+(\\.\\d+)?").matcher(s); return m.find() ? Double.parseDouble(m.group()) : 0; }

    /** Runs a command with the given input and returns its output, or null after reporting a failure. */
    private String pipe(String cmd, String input) {
        try {
            Process p = Shell.capture(cmd, FileManager.cwd().isLocal() ? FileManager.cwd().file() : null).redirectErrorStream(true).start();
            Thread t = new Thread(() -> { try (OutputStream o = p.getOutputStream()) { o.write(input.getBytes(cs)); } catch (IOException ignored) { } });
            t.setDaemon(true);
            t.start();
            return new String(p.getInputStream().readAllBytes(), cs).replace("\r\n", "\n");
        } catch (IOException e) { Msg.error("Cannot run the command: " + e.getMessage()); return null; }
    }

    private void complete() {
        Pos c = b.cursor;
        String l = b.line(c.line());
        int s = c.col();
        while (s > 0 && wc(l.charAt(s - 1))) s--;
        String pre = l.substring(s, c.col());
        if (pre.isEmpty()) return;
        LinkedHashSet<String> r = new LinkedHashSet<>();
        Pattern p = Pattern.compile("(?<!\\w)" + Pattern.quote(pre) + "\\w+", Pattern.UNICODE_CHARACTER_CLASS);
        for (int d = 0; d < b.count() && r.size() < 30; d++) for (int i : d == 0 ? new int[]{c.line()} : new int[]{c.line() - d, c.line() + d})
            if (i >= 0 && i < b.count()) { Matcher m = p.matcher(b.line(i)); while (m.find()) r.add(m.group()); }
        for (View v : Ui.views) if (v instanceof Editor e && e != this) for (String x : e.b.lines) { if (r.size() > 40) break; Matcher m = p.matcher(x); while (m.find()) r.add(m.group()); }
        if (syntax != null) for (String w : syntax.vocabulary()) if (w.startsWith(pre) && w.length() > pre.length()) r.add(w);
        if (r.isEmpty()) return;
        List<String> ls = new ArrayList<>(r);
        int i = ls.size() == 1 ? 0 : Msg.pick("Completion", ls, 0);
        if (i >= 0) go(b.replace(new Pos(c.line(), s), c, ls.get(i)));
    }

    private String wordAt() {
        String l = b.line(b.cursor.line());
        int s = b.cursor.col(), e = s;
        while (s > 0 && wc(l.charAt(s - 1))) s--;
        while (e < l.length() && wc(l.charAt(e))) e++;
        return l.substring(s, e);
    }

    private record Place(VPath file, int line) {}
    /** Places visited with "find definition", shared by all editors. */
    private static final Deque<Place> tagBack = new ArrayDeque<>(), tagForward = new ArrayDeque<>();

    private void tagMove(Deque<Place> from, Deque<Place> to) {
        Place p = from.pollLast();
        if (p == null) { Msg.info("Find definition", "There is no other place to go to"); return; }
        if (path != null) to.addLast(new Place(path, b.cursor.line()));
        open(p.file, p.line + 1);
        if (Ui.active() instanceof Editor e) e.gotoLine(p.line);
    }

    /** Emacs style: a form feed, "file,size", then lines "text DEL name SOH line,offset". */
    private boolean emacsTags(Path t, String w) throws IOException {
        List<String> show = new ArrayList<>();
        List<Place> hit = new ArrayList<>();
        String file = "";
        Pattern last = Pattern.compile("([\\w$~]+)[^\\w$~]*$");
        try (BufferedReader r = Files.newBufferedReader(t, StandardCharsets.ISO_8859_1)) {
            for (String l; (l = r.readLine()) != null; ) {
                if (l.equals("\f")) { l = r.readLine(); if (l == null) break; file = l.replaceFirst(",[^,]*$", ""); continue; }
                int d = l.indexOf(127);
                if (d < 0) continue;
                String text = l.substring(0, d), rest = l.substring(d + 1), name;
                int n = rest.indexOf(1);
                if (n >= 0) name = rest.substring(0, n); else { Matcher m = last.matcher(text); name = m.find() ? m.group(1) : ""; }
                if (!name.equals(w)) continue;
                String no = rest.substring(n + 1).split(",")[0];
                hit.add(new Place(VPath.local(t.resolveSibling(file)), no.matches("\\d+") ? Integer.parseInt(no) - 1 : 0));
                show.add(file + ":" + no + "  " + text.strip());
            }
        }
        if (hit.isEmpty()) return false;
        int i = hit.size() == 1 ? 0 : Msg.pick(w, show, 0);
        if (i >= 0) { Place from = new Place(path, b.cursor.line()); Editor e = open(hit.get(i).file, 0); if (e != null) { e.gotoLine(hit.get(i).line); tagBack.addLast(from); tagForward.clear(); } }
        return true;
    }

    /** Looks the word up in a tags (ctags) or TAGS (etags) file found in this directory or one above. */
    private void findDefinition() {
        String w = wordAt();
        if (w.isEmpty() || path == null || !path.isLocal()) return;
        Place from = new Place(path, b.cursor.line());
        for (Path d = path.nio().getParent(); d != null; d = d.getParent()) {
            Path t = d.resolve("tags"), em = d.resolve("TAGS");
            try {
                // on systems that ignore the case both names are the same file, the contents decide
                if (Files.isRegularFile(em)) { boolean emacs; try (InputStream in = Files.newInputStream(em)) { emacs = in.read() == 12; } if (emacs && emacsTags(em, w)) return; if (emacs) break; }
            } catch (IOException e) { Msg.error(e.getMessage()); return; }
            if (!Files.isRegularFile(t)) continue;
            List<String> show = new ArrayList<>();
            List<String[]> hit = new ArrayList<>();
            try (BufferedReader r = Files.newBufferedReader(t, StandardCharsets.ISO_8859_1)) {
                for (String l; (l = r.readLine()) != null; ) if (l.startsWith(w + "\t")) { String[] f = l.split("\t"); if (f.length > 2) { hit.add(f); show.add(f[1] + "  " + f[2]); } }
            } catch (IOException e) { Msg.error(e.getMessage()); return; }
            if (hit.isEmpty()) break;
            int i = hit.size() == 1 ? 0 : Msg.pick(w, show, 0);
            if (i < 0) return;
            String[] f = hit.get(i);
            Editor e = open(VPath.local(d.resolve(f[1])), 0);
            if (e == null) return;
            tagBack.addLast(from); tagForward.clear();
            String ex = f[2].replaceFirst(";\"$", "");
            if (ex.matches("\\d+")) e.gotoLine(Integer.parseInt(ex) - 1);
            else {
                String pat = ex.replaceAll("^[/?]\\^?|\\$?[/?]$", "").replace("\\/", "/");
                for (int n = 0; n < e.b.count(); n++) if (e.b.line(n).startsWith(pat)) { e.gotoLine(n); break; }
            }
            return;
        }
        Msg.info("Find definition", "No definition of '" + w + "' was found.\nCreate a \"tags\" file with ctags first.");
    }

    private void spell(boolean whole) {
        String prog = ExternalFs.which("aspell") != null ? "aspell -a" : ExternalFs.which("hunspell") != null ? "hunspell -a" : null, lang = Config.str("spell_language", "");
        if (prog != null && lang.matches("[\\w.-]+")) prog += prog.startsWith("aspell") ? " --lang=" + lang : " -d " + lang;
        if (prog == null) { Msg.error("Install aspell or hunspell to check spelling"); return; }
        int from = whole ? 0 : b.cursor.line(), to = whole ? b.count() - 1 : from;
        String only = whole ? null : wordAt();
        Pattern wp = Pattern.compile("[\\p{L}']+");
        for (int i = from; i <= to; i++) {
            String out = pipe(prog, "^" + b.line(i) + "\n");
            if (out == null) return;
            int shift = 0;
            for (String l : out.split("\n")) {
                if (!l.startsWith("& ") && !l.startsWith("# ")) continue;
                String[] h = l.split(":")[0].split(" ");
                String bad = h[1];
                if (only != null && !only.equals(bad)) continue;
                int at = Math.max(0, Integer.parseInt(h[h.length - 1].trim()) - 1 + shift);
                at = b.line(i).indexOf(bad, Math.max(0, Math.min(at, b.line(i).length()) - 2));
                if (at < 0 || !wp.matcher(bad).find()) continue;
                go(new Pos(i, at));
                matchPos = b.cursor; matchLen = bad.length();
                List<String> sug = new ArrayList<>(List.of("[Skip]"));
                if (l.startsWith("& ")) sug.addAll(List.of(l.substring(l.indexOf(':') + 2).split(", ")));
                int r = Msg.pick("Misspelled: " + bad, sug, 0);
                if (r < 0) return;
                if (r > 0) { b.replace(new Pos(i, at), new Pos(i, at + bad.length()), sug.get(r)); shift += sug.get(r).length() - bad.length(); }
                if (only != null) return;
            }
        }
        Msg.info("Spelling", "Check finished");
    }

    private void spellLanguage() {
        boolean asp = ExternalFs.which("aspell") != null;
        if (!asp && ExternalFs.which("hunspell") == null) { Msg.error("Install aspell or hunspell to check spelling"); return; }
        List<String> l = new ArrayList<>(List.of("(default)"));
        String out = pipe(asp ? "aspell dicts" : "hunspell -D", "");
        if (out == null) return;
        for (String s : out.split("\n")) { String n = s.strip().replaceFirst("^.*[/\\\\]", ""); if (n.matches("[a-z]{2,3}[\\w.-]*") && !l.contains(n)) l.add(n); }
        int i = Msg.pick("Spelling language", l, Math.max(0, l.indexOf(Config.str("spell_language", ""))));
        if (i >= 0) Config.set("spell_language", i == 0 ? "" : l.get(i));
    }

    /** Sends the text with the mail program, or hands a draft to the desktop mail client. */
    private void mail() {
        Form f = new Form("Mail", 64);
        Widgets.Input to = f.input("To:", "mailto", ""), sub = f.input("Subject:", "mailsubject", path == null ? "" : path.name()), cc = f.input("Copies to:", "mailcc", "");
        Widgets.Check only = b.hasMark() ? f.check("&Marked text only", true) : null;
        f.buttons("&OK", "&Cancel");
        if (!f.ok()) return;
        List<String> tos = addresses(to.get()), ccs = addresses(cc.get());
        if (tos == null || ccs == null || tos.isEmpty()) { Msg.error("Enter one or more addresses like name@example.org"); return; }
        String text = only != null && only.on ? blockText() : b.all(), subject = sub.get().replaceAll("\\p{Cntrl}", " ");
        try {
            String own = Config.str("mail_program", ""), prog = !own.isBlank() ? own : ExternalFs.which("mail") != null ? "mail" : ExternalFs.which("mailx") != null ? "mailx" : null;
            if (prog != null && (!own.isBlank() || !Config.WINDOWS)) {
                List<String> c = new ArrayList<>(List.of(prog, "-s", subject));
                if (!ccs.isEmpty()) { c.add("-c"); c.add(String.join(",", ccs)); }
                c.addAll(tos);
                Process p = new ProcessBuilder(c).redirectErrorStream(true).start();
                try (OutputStream o = p.getOutputStream()) { o.write((text.endsWith("\n") ? text : text + "\n").getBytes(StandardCharsets.UTF_8)); }
                String out = new String(p.getInputStream().readAllBytes(), StandardCharsets.UTF_8).strip();
                if (p.waitFor() != 0) Msg.error("The mail program failed\n" + out); else Msg.info("Mail", "The text was passed to " + prog);
                return;
            }
            Path draft = Files.createTempFile("mail", ".eml");
            draft.toFile().deleteOnExit();
            Files.writeString(draft, message(tos, ccs, subject, text));
            List<String> c = Config.WINDOWS ? List.of("rundll32", "url.dll,FileProtocolHandler", draft.toString()) : List.of(Config.MAC ? "open" : "xdg-open", draft.toString());
            if (!Config.WINDOWS && !Config.MAC && System.getenv("DISPLAY") == null && System.getenv("WAYLAND_DISPLAY") == null) { Msg.error("Install a mail program such as mailx, or set mail_program"); return; }
            new ProcessBuilder(c).redirectErrorStream(true).redirectOutput(ProcessBuilder.Redirect.DISCARD).start();
            Msg.info("Mail", "A draft was opened in the mail program of the desktop.\nSend it from there.");
        } catch (IOException e) { Msg.error("Cannot start the mail program\n" + e.getMessage()); }
        catch (InterruptedException e) { Thread.currentThread().interrupt(); }
    }

    /** Null if something is not an address; none may look like an option of the mail program. */
    static List<String> addresses(String s) {
        List<String> r = new ArrayList<>();
        for (String a : s.split("[,;\\s]+")) if (!a.isEmpty()) { if (!a.matches("[\\w+.%][\\w+.%-]*(@[\\w.-]+)?")) return null; r.add(a); }
        return r;
    }

    static String message(List<String> to, List<String> cc, String subject, String text) {
        return "To: " + String.join(", ", to) + "\r\n" + (cc.isEmpty() ? "" : "Cc: " + String.join(", ", cc) + "\r\n")
            + "Subject: =?UTF-8?B?" + Base64.getEncoder().encodeToString(subject.getBytes(StandardCharsets.UTF_8)) + "?=\r\nX-Unsent: 1\r\nMIME-Version: 1.0\r\n"
            + "Content-Type: text/plain; charset=UTF-8\r\nContent-Transfer-Encoding: base64\r\n\r\n" + Base64.getMimeEncoder().encodeToString(text.replace("\n", "\r\n").getBytes(StandardCharsets.UTF_8)) + "\r\n";
    }

    // ---- macros ----

    /** Number of injected keys still to come; they never start another macro. */
    private static int replaying;

    private static void play(List<Key> l) { replaying = l.size(); Ui.inject.addAll(l); }

    static String pack(List<Key> l) {
        StringJoiner j = new StringJoiner(" ");
        for (Key k : l) if (k.is("paste")) { for (char c : k.text().toCharArray()) j.add(c == '\n' ? "enter" : "U" + (int) c); } else j.add(k.ch() > 0 ? "U" + k.ch() : k.name());
        return j.toString();
    }

    static List<Key> unpack(String s) {
        List<Key> r = new ArrayList<>();
        for (String t : s.split(" ")) if (!t.isEmpty()) r.add(t.matches("U\\d+") ? Key.chr(Integer.parseInt(t.substring(1))) : Key.of(t));
        return r;
    }

    private void record() {
        if (recording == null) { recording = new ArrayList<>(); return; }
        macro = recording;
        recording = null;
        if (macro.isEmpty()) return;
        Key k = Msg.key("Macro", "Press the key for this macro, or Esc to keep it for Ctrl-E only");
        if (k == null || k.is("esc")) return;
        if (k.printable() || k.is("enter")) { Msg.error("Choose a function key or a combination with Ctrl or Alt"); return; }
        if (Keymap.action("editor", k) != null && !Msg.confirm("Macro", Key.label(k.name()) + " already has a function. Replace it by the macro?")) return;
        Config.ini.put("editor_macros", k.name(), pack(macro));
    }

    private void deleteMacro() {
        Map<String, String> m = Config.ini.section("editor_macros");
        if (m.isEmpty()) { Msg.info("Macro", "No macro is bound to a key"); return; }
        List<String> k = new ArrayList<>(m.keySet()), show = new ArrayList<>();
        for (String s : k) show.add(Screen.pad(Key.label(s), 12, false) + Screen.fit(m.get(s), 40));
        int i = Msg.pick("Delete macro", show, 0);
        if (i >= 0) m.remove(k.get(i));
    }

    private void repeat() {
        String s = Msg.input("Repeat", "How many times should the last macro run?", "macrorepeat", "1");
        if (s == null || !s.trim().matches("\\d{1,4}")) return;
        List<Key> l = new ArrayList<>();
        for (int i = Integer.parseInt(s.trim()); i > 0; i--) l.addAll(macro);
        play(l);
    }

    // ---- actions ----

    @Override public List<Menu> menus() {
        return List.of(
            new Menu("&File", "&Open file...", "Open", "&New", "New", "&Save", "Save", "Save &as...", "SaveAs", "-", "", "&Insert file...", "InsertFile", "Cop&y block to file...", "BlockSave", "-", "", "&User menu...", "UserMenu", "&Mail...", "Mail", "&History...", "FileHistory", "-", "", "&Quit", "Quit"),
            new Menu("&Edit", "&Undo", "Undo", "&Redo", "Redo", "-", "", "&Toggle insert/overwrite", "InsertOverwrite", "-", "", "Toggle mar&k", "Mark", "&Mark columns", "MarkColumn", "Mark &all", "MarkAll", "Mark &word", "MarkWord", "Mark &line", "MarkLine", "Unmark", "Unmark", "-", "", "Cop&y block", "Copy", "Mo&ve block", "Move", "&Delete block", "Remove", "-", "", "&Copy to clipboard", "Store", "Cut to cl&ipboard", "Cut", "&Paste from clipboard", "Paste", "-", "", "Be&ginning", "Top", "&End", "Bottom"),
            new Menu("&Search", "&Search...", "Search", "Search &again", "SearchContinue", "&Replace...", "Replace", "Replace a&gain", "ReplaceContinue", "-", "", "&Toggle bookmark", "Bookmark", "&Next bookmark", "BookmarkNext", "&Previous bookmark", "BookmarkPrev", "&Flush bookmarks", "BookmarkFlush"),
            new Menu("&Command", "&Go to line...", "Goto", "Toggle &line numbers", "ShowNumbers", "Go to matching &bracket", "MatchBracket", "Toggle &syntax highlighting", "SyntaxOnOff", "-", "", "&Find definition", "FindDefinition", "Bac&k from definition", "TagBack", "Forwar&d to definition", "TagForward", "Complete &word", "Complete", "-", "", "&Encoding...", "SelectCodepage", "&Reload in encoding...", "Reinterpret", "-", "", "Re&cord/stop macro", "MacroRecord", "Play &macro", "MacroPlay", "Repeat macro...", "MacroRepeat", "Delete macro...", "MacroDelete", "-", "", "Redraw scree&n", "Refresh", "Screen lis&t", "ScreenList"),
            new Menu("For&mat", "Insert &literal...", "InsertLiteral", "Insert &date/time", "InsertDate", "-", "", "&Format paragraph", "ParagraphFormat", "&Sort...", "Sort", "&Paste output of...", "ExternalCommand", "Filter &block through...", "Filter", "-", "", "Spell check &word", "SpellWord", "Spell &check file", "SpellFile", "Spelling lan&guage...", "SpellLanguage"),
            new Menu("&Window", "&Move", "WindowMove", "&Resize", "WindowResize", "&Toggle fullscreen", "WindowFullscreen", "-", "", "&Next", "WindowNext", "&Previous", "WindowPrev", "&List...", "WindowList"),
            new Menu("&Options", "&General...", "Options", "Save &mode...", "SaveMode", "Syntax &highlighting...", "SyntaxChoose", "&Skin...", "Skin", "-", "", "Edit syntax &file", "EditSyntaxFile", "Edit &user menu", "EditEditorMenu"));
    }

    private void menu(int start, boolean dropped) { String a = Menu.run(menus(), start, dropped); if (a != null) { b.step(); action(a); } }

    @Override public boolean action(String a) {
        switch (a) {
            case "Help" -> Help.show("editor");
            case "Menu" -> menu(0, Config.flag("drop_menus", false));
            case "Quit" -> quit();
            case "Save" -> save();
            case "SaveAs" -> saveAs();
            case "New" -> open(null, 0);
            case "Mail" -> mail();
            case "FileHistory" -> FileManager.fileHistory();
            case "MarkWord" -> {
                String s = b.line(b.cursor.line());
                int x = b.cursor.col(), y = x;
                while (x > 0 && wc(s.charAt(x - 1))) x--;
                while (y < s.length() && wc(s.charAt(y))) y++;
                b.markA = new Pos(b.cursor.line(), x); b.markB = new Pos(b.cursor.line(), y); marking = shiftMark = columns = false;
            }
            case "MarkLine" -> { int l = b.cursor.line(); b.markA = new Pos(l, 0); b.markB = l < b.count() - 1 ? new Pos(l + 1, 0) : new Pos(l, b.line(l).length()); marking = shiftMark = columns = false; }
            case "TagBack" -> tagMove(tagBack, tagForward);
            case "TagForward" -> tagMove(tagForward, tagBack);
            case "SpellLanguage" -> spellLanguage();
            case "WindowMove" -> { fullscreen(false); winMode = 1; }
            case "WindowResize" -> { fullscreen(false); winMode = 2; }
            case "WindowFullscreen" -> fullscreen(!full);
            case "WindowNext" -> { List<Editor> l = editors(); if (l.size() > 1) Ui.open(l.get(0)); }
            case "WindowPrev" -> { List<Editor> l = editors(); if (l.size() > 1) { Ui.views.remove(this); Ui.views.add(Ui.views.indexOf(l.get(0)), this); Ui.invalidate(); } }
            case "WindowList" -> {
                List<Editor> l = editors();
                List<String> t = new ArrayList<>();
                for (Editor e : l) t.add(e.title().substring(6));
                int i = Msg.pick("Windows", t, l.size() - 1);
                if (i >= 0) Ui.open(l.get(i));
            }
            case "EditEditorMenu" -> { try { open(VPath.local(Config.editable("menu.editor")), 0); } catch (IOException e) { Msg.error(e.getMessage()); } }
            case "Open" -> { String s = Msg.input("Open file", "File name:", "editopen", ""); if (s != null && !s.isBlank()) try { open(VfsManager.resolve(FileManager.cwd(), s), 0); } catch (IOException e) { Msg.error(e.getMessage()); } }
            case "Mark" -> toggleMark(false);
            case "MarkColumn" -> toggleMark(true);
            case "MarkAll" -> { b.markA = new Pos(0, 0); b.markB = new Pos(b.count() - 1, b.line(b.count() - 1).length()); marking = shiftMark = columns = false; }
            case "Unmark" -> { b.markA = b.markB = null; marking = shiftMark = false; }
            case "Copy" -> copyBlock(false);
            case "Move" -> copyBlock(true);
            case "Remove" -> deleteBlock();
            case "Store" -> { if (b.hasMark()) Clipboard.set(blockText()); }
            case "Cut" -> { if (b.hasMark()) { Clipboard.set(blockText()); deleteBlock(); } }
            case "Paste" -> { String s = Clipboard.get(); if (!s.isEmpty()) insert(s); }
            case "InsertFile" -> {
                String s = Msg.input("Insert file", "File name:", "insertfile", "");
                if (s != null && !s.isBlank()) try (InputStream in = VfsManager.resolve(FileManager.cwd(), s).read()) { insert(new String(in.readAllBytes(), cs).replace("\r\n", "\n")); } catch (IOException e) { Msg.error(FileJob.reason(e)); }
            }
            case "BlockSave" -> {
                String s = Msg.input("Copy block to file", "File name:", "saveblock", "");
                if (s != null && !s.isBlank()) try {
                    VPath p = VfsManager.resolve(FileManager.cwd(), s);
                    if (p.exists() && !Msg.confirm("Copy block", "Overwrite the existing file?")) return true;
                    try (OutputStream o = p.write()) { o.write(blockText().replace("\n", eol).getBytes(cs)); }
                    VfsManager.flush(p.fs());
                } catch (IOException e) { Msg.error(FileJob.reason(e)); }
            }
            case "Search" -> doSearch(false);
            case "SearchContinue" -> doSearch(true);
            case "Replace" -> doReplace(false);
            case "ReplaceContinue" -> doReplace(true);
            case "Undo" -> { if (b.undo()) { wantCol = -1; marking = false; } }
            case "Redo" -> { if (b.redo()) { wantCol = -1; marking = false; } }
            case "InsertOverwrite" -> overwrite = !overwrite;
            case "DeleteLine" -> {
                int l = b.cursor.line();
                if (l < b.count() - 1) b.replace(new Pos(l, 0), new Pos(l + 1, 0), "");
                else if (l > 0) b.replace(new Pos(l - 1, b.line(l - 1).length()), new Pos(l, b.line(l).length()), "");
                else b.replace(new Pos(0, 0), new Pos(0, b.line(0).length()), "");
                go(new Pos(Math.min(l, b.count() - 1), 0));
            }
            case "DeleteToEnd" -> { Pos c = b.cursor; int n = b.line(c.line()).length(); b.replace(c, c.col() < n || c.line() == b.count() - 1 ? new Pos(c.line(), n) : new Pos(c.line() + 1, 0), ""); }
            case "DeleteToHome" -> { Pos c = b.cursor; go(b.replace(new Pos(c.line(), 0), c, "")); }
            case "DeleteToWordBegin" -> go(b.replace(wordLeft(), b.cursor, ""));
            case "DeleteToWordEnd" -> b.replace(b.cursor, wordRight(), "");
            case "Top" -> go(new Pos(0, 0));
            case "Bottom" -> motion("ctrl-end");
            case "Goto" -> { String s = Msg.input("Go to line", "Line number:", "goto", ""); if (s != null) try { gotoLine(Integer.parseInt(s.trim()) - 1); } catch (NumberFormatException e) { Msg.error("Invalid number"); } }
            case "ShowNumbers" -> Config.set("line_numbers", !Config.flag("line_numbers", false));
            case "MatchBracket" -> matchBracket();
            case "SyntaxOnOff" -> syntaxOn = !syntaxOn;
            case "SyntaxChoose" -> {
                List<String> l = new ArrayList<>(List.of("< Auto >", "< None >"));
                for (Syntax s : Syntax.languages()) l.add(s.name);
                int i = Msg.pick("Choose syntax", l, 0);
                if (i == 0) { syntaxOn = true; pickSyntax(); } else if (i == 1) syntaxOn = false;
                else if (i > 1) { syntaxOn = true; syntax = Syntax.languages().get(i - 2); states.clear(); b.dirtyFrom = 0; }
            }
            case "Bookmark" -> { int l = b.cursor.line(); if (!b.bookmarks.remove(l)) b.bookmarks.add(l); }
            case "BookmarkNext" -> { Integer l = b.bookmarks.higher(b.cursor.line()); if (l == null && !b.bookmarks.isEmpty()) l = b.bookmarks.first(); if (l != null) gotoLine(l); }
            case "BookmarkPrev" -> { Integer l = b.bookmarks.lower(b.cursor.line()); if (l == null && !b.bookmarks.isEmpty()) l = b.bookmarks.last(); if (l != null) gotoLine(l); }
            case "BookmarkFlush" -> b.bookmarks.clear();
            case "InsertLiteral" -> {
                Key k = Msg.key("Insert literal", "Press any key");
                if (k != null) { String s = literal(k); if (s != null) insert(s); }
            }
            case "InsertDate" -> insert(java.time.ZonedDateTime.now().format(java.time.format.DateTimeFormatter.ofPattern(Config.str("date_format", "yyyy-MM-dd HH:mm:ss"))));
            case "ParagraphFormat" -> formatParagraph();
            case "Sort" -> sortBlock();
            case "ExternalCommand" -> { String c = Msg.input("Paste output", "Command:", "editcmd", ""); if (c != null && !c.isBlank()) { String o = pipe(c, ""); if (o != null) insert(o); } }
            case "Filter" -> {
                if (!b.hasMark() || columns) { Msg.error("Mark a block of text first"); return true; }
                String c = Msg.input("Filter block", "Command:", "editcmd", "");
                if (c != null && !c.isBlank()) { String o = pipe(c, blockText()); if (o != null) { deleteBlock(); insert(o); } }
            }
            case "SpellWord" -> spell(false);
            case "SpellFile" -> spell(true);
            case "Complete" -> complete();
            case "FindDefinition" -> findDefinition();
            case "MacroRecord" -> record();
            case "MacroPlay" -> { if (recording == null) play(macro); }
            case "MacroRepeat" -> { if (recording == null) repeat(); }
            case "MacroDelete" -> deleteMacro();
            case "UserMenu" -> {
                if (path != null && b.modified() && Msg.query("User menu", "Save the file first?", false, "&Yes", "&No") == 0 && !save()) return true;
                Map<Character, String> x = new HashMap<>();
                x.put('c', "" + (vcol() + 1)); x.put('l', "" + (b.cursor.line() + 1)); x.put('i', " ".repeat(vcol())); x.put('y', syntax == null ? "" : syntax.name);
                b.step();
                FileManager.editorMenu(path, b.hasMark() ? blockText() : "", x, s -> { if (b.hasMark()) deleteBlock(); insert(s); });
                try { if (path != null && !b.modified() && mtime >= 0 && path.stat(true).mtime != mtime) reload(); } catch (IOException ignored) { }
            }
            case "SelectCodepage" -> { Charset c = Charsets.choose(cs); if (c != null) cs = c; }
            case "Reinterpret" -> {
                if (path == null || b.modified()) { Msg.error("Save the file first"); return true; }
                Charset c = Charsets.choose(cs);
                if (c != null) try (InputStream in = path.read()) { decode(in.readAllBytes(), c); } catch (IOException e) { Msg.error(e.getMessage()); }
            }
            case "Options" -> options();
            case "SaveMode" -> {
                String[] m = {"quick", "safe", "backup"};
                Form f = new Form("Save mode", 44);
                Widgets.Radio r = f.radio(Math.max(0, List.of(m).indexOf(Config.str("save_mode", "safe"))), "&Quick save", "&Safe save", "&Make backups with extension:");
                Widgets.Input e = f.input("", null, Config.str("backup_ext", "~"));
                Widgets.Check st = f.check("S&trip trailing blanks", Config.flag("strip_trailing", false));
                f.buttons("&OK", "&Cancel");
                if (f.ok()) { Config.set("save_mode", m[r.sel]); if (!e.get().isBlank()) Config.set("backup_ext", e.get()); Config.set("strip_trailing", st.on); }
            }
            case "EditSyntaxFile" -> { try { open(VPath.local(Config.editable("syntax.conf")), 0); } catch (IOException e) { Msg.error(e.getMessage()); } }
            case "Refresh" -> Ui.repaint();
            case "Skin", "ScreenList", "ScreenNext", "ScreenPrev", "Shell" -> FileManager.global(a);
            default -> { return false; }
        }
        return true;
    }

    /** Reads the file again after a menu command changed it. */
    private void reload() throws IOException {
        Pos c = b.cursor;
        try (InputStream in = path.read()) { decode(in.readAllBytes(), cs); }
        mtime = path.stat(true).mtime;
        go(c);
    }

    private static String literal(Key k) {
        if (k.printable()) return Character.toString(k.ch());
        return switch (k.name()) {
            case "tab" -> "\t"; case "enter" -> "\r"; case "esc" -> "\033"; case "backspace" -> "\b"; case "ctrl-space" -> "\0";
            default -> k.name().matches("ctrl-[a-z]") ? String.valueOf((char) (k.name().charAt(5) - 'a' + 1)) : null;
        };
    }

    private void toggleMark(boolean col) {
        if (marking) { marking = false; b.markB = b.cursor; if (b.markA.equals(b.markB)) b.markA = b.markB = null; return; }
        columns = col; marking = true; shiftMark = false;
        b.markA = b.markB = b.cursor;
    }

    private void options() {
        Form f = new Form("Editor options", 70);
        f.columns();
        String[] m = {"none", "dynamic", "typewriter"};
        Widgets.Radio w = f.radio(Math.max(0, List.of(m).indexOf(Config.str("wrap_mode", "none"))), "&No wrapping", "D&ynamic paragraphs", "Type&writer wrap");
        Widgets.Input wc = f.field("Wrap column:", "" + Config.num("word_wrap_col", 72), 15), tw = f.field("Tab width:", "" + Config.num("tab_width", 8), 15), mg = f.field("Margin line:", "" + Config.num("right_margin", 0), 15);
        f.option("&Fill tabs with spaces", "fill_tabs", false);
        f.option("Fake &half tabs", "half_tabs", false);
        f.option("&Backspace through tabs", "backspace_tabs", true);
        f.option("&Group undo", "group_undo", true);
        f.option("&Confirm before saving", "confirm_save", false);
        f.option("Check the last line break", "check_newline", false);
        f.nextColumn();
        f.option("&Return does autoindent", "autoindent", true);
        f.option("&Line numbers", "line_numbers", false);
        f.option("Visible trailing &spaces", "visible_trailing", true);
        f.option("Visible &tabs", "visible_tabs", true);
        f.option("S&yntax highlighting", "edit_syntax", true);
        f.option("&Persistent selection", "persistent_blocks", true);
        f.option("Save file p&osition", "save_position", true);
        f.option("S&mart Home key", "smart_home", true);
        f.option("Loc&k edited files", "edit_lock", true);
        f.option("C&ursor beyond the line end", "cursor_beyond", false);
        f.option("Cursor after inserted block", "cursor_after_block", true);
        f.option("S&how matching brackets", "show_bracket", true);
        f.endColumns().buttons("&OK", "&Cancel");
        if (!f.ok()) return;
        Config.set("wrap_mode", m[w.sel]);
        try { Config.set("word_wrap_col", Integer.parseInt(wc.get().trim())); Config.set("tab_width", Math.max(1, Math.min(32, Integer.parseInt(tw.get().trim())))); Config.set("right_margin", Math.max(0, Integer.parseInt(mg.get().trim()))); } catch (NumberFormatException e) { Msg.error("Invalid number"); }
        syntaxOn = Config.flag("edit_syntax", true);
    }

    @Override public boolean tick() { return false; }

    /** Test access. */
    public Buffer buffer() { return b; }
}
