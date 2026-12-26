package commander.view;

import commander.Config;
import commander.app.Fmt;
import commander.tui.*;
import commander.vfs.VPath;
import java.io.IOException;
import java.nio.charset.*;
import java.util.*;
import java.util.function.*;
import java.util.regex.Matcher;

/** File viewer for text of any size with hex mode, search and in-place hex editing. */
public final class Viewer extends View {
    private final VPath path;
    private final String name;
    private Source src;
    /** Alternative content produced by a filter, and the raw one. */
    public Supplier<Source> parsed, raw;
    private boolean showParsed;
    public Function<Integer, VPath> neighbor;
    public Consumer<VPath> openOther;
    private long top, cur;
    private int left;
    private boolean wrap = Config.flag("view_wrap", true), hex, nroff, ruler, follow, editing, ascii;
    private boolean lowNibble;
    private Charset cs = Charsets.standard();
    private int[] table;
    private final TreeMap<Long, Byte> changes = new TreeMap<>();
    private final long[] marks = new long[10];
    private final SearchDialog search = new SearchDialog();
    private long matchA = -1, matchB = -1;
    private int w = 80, h = 20;
    private final boolean embedded;

    public Viewer(VPath path, Source src, boolean embedded) { this(path, path == null ? "" : path.toString(), src, embedded); }

    public Viewer(VPath path, String name, Source src, boolean embedded) {
        this.path = path; this.name = name; this.src = src; this.embedded = embedded;
        Arrays.fill(marks, -1);
        int zeros = 0;
        for (int i = 0; i < 1024 && i < src.size(); i++) if (src.at(i) == 0) zeros++;
        if (src.at(0) == 0xff && src.at(1) == 0xfe) setCharset(StandardCharsets.UTF_16LE);
        else if (src.at(0) == 0xfe && src.at(1) == 0xff) setCharset(StandardCharsets.UTF_16BE);
        else { setCharset(cs); if (zeros > 0 && !embedded) hex = Config.flag("view_auto_hex", false); }
        nroff = Config.flag("view_nroff", true);
        if (path != null && !embedded && Config.flag("save_position", true)) {
            String p = Config.ini.get("viewpos", path.toString(), null);
            if (p != null) try { top = Math.min(src.size(), Long.parseLong(p)); if (!hex) top = lineStart(top); } catch (NumberFormatException ignored) { }
        }
    }

    public void useParsed(Supplier<Source> p, boolean now) {
        parsed = p;
        raw = () -> { try { return Source.open(path); } catch (IOException e) { return Source.of(new byte[0]); } };
        if (now) toggleParsed();
    }

    private void toggleParsed() {
        if (parsed == null) return;
        Source n = showParsed ? raw.get() : parsed.get();
        if (n == null) return;
        src.close();
        src = n;
        showParsed = !showParsed;
        top = 0; left = 0; matchA = matchB = -1;
    }

    public void release() { src.close(); }

    private void setCharset(Charset c) {
        cs = c;
        table = null;
        if (c.name().equals("UTF-8") || unit() == 2) return;
        table = new int[256];
        for (int i = 0; i < 256; i++) { String s = new String(new byte[]{(byte) i}, c); table[i] = s.isEmpty() ? '.' : s.codePointAt(0); }
    }

    private int unit() { return cs.name().startsWith("UTF-16") ? 2 : 1; }

    private int len;
    /** Decodes the character at an offset and stores its byte length in {@link #len}. Returns -1 at the end. */
    private int decode(long o) {
        int b = src.at(o);
        len = 1;
        if (b < 0) return -1;
        if (unit() == 2) {
            int c = src.at(o + 1);
            len = 2;
            if (c < 0) return b;
            return cs == StandardCharsets.UTF_16LE ? c << 8 | b : b << 8 | c;
        }
        if (table != null) return table[b];
        if (b < 0x80) return b;
        int n = b >= 0xF0 && b < 0xF8 ? 3 : b >= 0xE0 ? 2 : b >= 0xC2 ? 1 : 0;
        if (n == 0 || b >= 0xF8) return -2 - b;
        int cp = b & (0x3F >> n);
        for (int i = 1; i <= n; i++) { int c = src.at(o + i); if ((c & 0xC0) != 0x80 || c < 0) return -2 - b; cp = cp << 6 | c & 0x3F; }
        len = n + 1;
        return cp;
    }

    private boolean isNl(long o) {
        if (unit() == 1) return src.at(o) == '\n';
        return cs == StandardCharsets.UTF_16LE ? src.at(o) == '\n' && src.at(o + 1) == 0 : src.at(o) == 0 && src.at(o + 1) == '\n';
    }

    private static final int SCAN = 1 << 18;

    private long lineStart(long o) {
        int u = unit();
        o -= o % u;
        long lim = Math.max(0, o - SCAN);
        while (o > lim && !isNl(o - u)) o -= u;
        return o;
    }

    private long lineEnd(long o) { int u = unit(); while (o < src.size() && !isNl(o)) o += u; return o; }

    /** End of the screen row that starts at the offset; draws it when a screen is given. */
    private long row(long o, Screen s, int x, int y, long attr) {
        int col = 0, u = unit();
        long bold = Skin.get("viewer.bold"), under = Skin.get("viewer.underline"), sel = Skin.get("viewer.selected");
        while (true) {
            int c = decode(o);
            int l = len;
            if (c == -1) return src.size();
            if (isNl(o)) return o + u;
            if (c == '\r' && isNl(o + l)) { o += l; continue; }
            long a = attr;
            long at = o;
            if (nroff) {
                long n = o + l;
                if (src.at(n) == 8) {
                    int d = decode(n + 1);
                    if (d == c) { a = bold; l = (int) (n + 1 + len - o); if (src.at(o + l) == 8) { l += 1; decode(o + l); l += len; } }
                    else if (c == '_') { a = under; c = d; l = (int) (n + 1 + len - o); }
                } else if (c == 27 && src.at(n) == '[') {        // color sequences
                    long e = n + 1;
                    while (e < o + 40 && src.at(e) >= 0x20 && src.at(e) < 0x40) e++;
                    if (src.at(e) == 'm' || src.at(e) == 'K') { o = e + 1; continue; }
                }
            }
            int cw = c == '\t' ? 8 - col % 8 : c < 0 ? 1 : Math.max(Screen.width(c), c == 0 ? 1 : 0);
            if (wrap && col + cw > w) return o;
            if (s != null) {
                if (matchA >= 0 && at >= matchA && at < matchB) a = sel;
                int px = col - (wrap ? 0 : left);
                if (c == '\t') { for (int i = 0; i < cw; i++) if (px + i >= 0 && px + i < w) s.put(x + px + i, y, ' ', a); }
                else if (px >= 0 && px + cw <= w && cw > 0) s.text(x + px, y, c < 32 ? "." : Character.toString(c), a, 2);
                if (!wrap && px > w) { o = lineEnd(o); continue; }
            }
            col += cw;
            o += l;
        }
    }

    private long next(long o) { return hex ? Math.min(src.size(), o + bpl()) : wrap ? row(o, null, 0, 0, 0) : Math.min(src.size(), lineEnd(o) + unit()); }

    private long prev(long o) {
        if (o <= 0) return 0;
        if (hex) return Math.max(0, o - bpl());
        long s = lineStart(o - unit());
        if (!wrap) return s;
        while (true) { long n = row(s, null, 0, 0, 0); if (n >= o || n <= s) return s; s = n; }
    }

    private int bpl() { return 4 * Math.max(1, (w - 10) / 17); }

    private long lastPage() { long o = src.size(); if (hex) { o = o - o % bpl(); if (o == src.size()) o = Math.max(0, o - bpl()); return Math.max(0, o - (long) (h - 1) * bpl()); } for (int i = 0; i < h && o > 0; i++) o = prev(o); return o; }

    // ---- drawing ----

    @Override public String title() { return "View: " + name; }
    @Override public String context() { return "viewer"; }
    @Override public commander.vfs.Vfs vfs() { return path == null ? null : path.fs(); }

    /** Applies the options of %view{...}: hex, text, nroff, unformatted. */
    public Viewer mode(String o) {
        for (String s : o.split("[,;\\s]+")) switch (s) { case "hex" -> hex = true; case "ascii", "text" -> hex = false; case "nroff" -> nroff = true; case "unform", "unformatted" -> nroff = false; default -> { } }
        return this;
    }

    @Override public void draw(Screen s) {
        int y = 1;
        if (ruler) {
            for (int i = 0; i < s.w; i++) { int c = i + left + 1; s.put(i, 1, c % 10 == 0 ? '0' + c / 10 % 10 : c % 5 == 0 ? '+' : '·', Skin.get("viewer.ruler")); }
            y = 2;
        }
        drawBody(s, 0, y, s.w, s.h - 1 - y);
        long st = Skin.get("statusbar._default_");
        long pos = hex ? cur : top;
        String r = " " + Fmt.commas(pos) + "/" + Fmt.commas(src.size()) + "  " + cs.name() + (follow ? "  FOLLOW" : "") + (editing ? "  EDIT" : "") + (changes.isEmpty() ? "" : " *") + String.format(" %4d%%", src.size() == 0 ? 100 : Math.min(100, (hex ? cur : endOffset()) * 100 / src.size()));
        s.cell(0, 0, s.w, Screen.pad(" " + Screen.fit(name, Math.max(4, s.w - r.length() - 2)), Math.max(0, s.w - r.length()), false) + r, st);
        keyBar(s, hex ? new String[]{"Help", editing ? "View" : "Edit", "Quit", "Ascii", "Goto", "Save", "HxSrch", parsed == null ? "" : showParsed ? "Raw" : "Parse", nroff ? "Unform" : "Format", "Quit"}
            : new String[]{"Help", wrap ? "UnWrap" : "Wrap", "Quit", "Hex", "Goto", "", "Search", parsed == null ? "" : showParsed ? "Raw" : "Parse", nroff ? "Unform" : "Format", "Quit"});
    }

    private long end;
    private long endOffset() { return end; }

    public void drawBody(Screen s, int x, int y, int bw, int bh) {
        w = bw; h = Math.max(1, bh);
        long a = Skin.get(embedded ? "core._default_" : "viewer._default_");
        s.fill(x, y, w, h, ' ', a);
        long o = top;
        for (int r = 0; r < h && (o < src.size()); r++) {
            if (hex) { drawHex(s, x, y + r, o, a); o = Math.min(src.size(), o + bpl()); }
            else { long n = row(o, s, x, y + r, a); if (!wrap) n = Math.min(src.size(), lineEnd(o) + unit()); if (n <= o) break; o = n; }
        }
        end = o;
    }

    private void drawHex(Screen s, int x, int y, long o, long a) {
        int n = bpl(), px = x + 10;
        s.text(x, y, String.format("%08X", o), Skin.get("viewer.bold"), 8);
        int tx = x + 10 + n * 3 + n / 4;
        for (int i = 0; i < n; i++) {
            int b = src.at(o + i);
            if (b < 0) break;
            long c = a;
            Byte ch = changes.get(o + i);
            if (ch != null) { b = ch & 255; c = Skin.get("viewer.changed"); }
            if (matchA >= 0 && o + i >= matchA && o + i < matchB) c = Skin.get("viewer.selected");
            boolean at = editing && o + i == cur;
            s.text(px, y, String.format("%02X", b), at && !ascii ? Skin.get("core.selected") : c, 2);
            int g = table != null ? table[b] : b < 0x80 ? b : '.';
            s.put(tx + i, y, g < 32 || g == 127 || g >= 128 && g < 160 ? '.' : g, at && ascii ? Skin.get("core.selected") : c);
            if (at) s.cursor(ascii ? tx + i : px + (lowNibble ? 1 : 0), y);
            px += 3 + (i % 4 == 3 ? 1 : 0);
        }
    }

    // ---- input ----

    @Override public boolean tick() {
        if (!follow || !src.refresh()) return false;
        top = lastPage();
        return true;
    }

    private void moveCur(long to) {
        cur = Math.max(0, Math.min(Math.max(0, src.size() - 1), to));
        while (cur < top) top = Math.max(0, top - bpl());
        while (cur >= top + (long) h * bpl()) top += bpl();
        lowNibble = false;
    }

    private boolean hexKey(Key k) {
        int n = bpl();
        switch (k.name()) {
            case "left" -> moveCur(cur - 1); case "right" -> moveCur(cur + 1); case "up" -> moveCur(cur - n); case "down" -> moveCur(cur + n);
            case "pgup" -> moveCur(cur - (long) n * h); case "pgdn" -> moveCur(cur + (long) n * h);
            case "home" -> moveCur(cur - (cur - top) % n); case "end" -> moveCur(cur - (cur - top) % n + n - 1);
            case "ctrl-home" -> { top = 0; moveCur(0); } case "ctrl-end" -> moveCur(src.size() - 1);
            case "tab" -> { ascii = !ascii; lowNibble = false; }
            case "backspace" -> { long p = Math.max(0, cur - 1); changes.remove(p); moveCur(p); }
            default -> {
                if (!k.printable()) return false;
                if (ascii) {
                    byte[] b = Character.toString(k.ch()).getBytes(cs);
                    for (byte v : b) { changes.put(cur, v); moveCur(cur + 1); }
                    return true;
                }
                int d = Character.digit(k.ch(), 16);
                if (d < 0) return true;
                int old = changes.containsKey(cur) ? changes.get(cur) & 255 : Math.max(0, src.at(cur));
                changes.put(cur, (byte) (lowNibble ? old & 0xF0 | d : old & 0x0F | d << 4));
                if (lowNibble) moveCur(cur + 1); else lowNibble = true;
            }
        }
        return true;
    }

    private boolean saveChanges() {
        try { for (Map.Entry<Long, Byte> e : changes.entrySet()) src.write(e.getKey(), e.getValue()); changes.clear(); return true; }
        catch (IOException e) { Msg.error("Cannot save: " + e.getMessage()); return false; }
    }

    @Override public boolean canClose() {
        if (changes.isEmpty()) return true;
        int r = Msg.query("Quit", "The file was changed. Save it?", true, "&Yes", "&No", "&Cancel");
        return r == 0 ? saveChanges() : r == 1;
    }

    private void quit() {
        if (!canClose()) return;
        if (path != null && !showParsed && Config.flag("save_position", true)) {
            Map<String, String> m = Config.ini.section("viewpos");
            m.remove(path.toString());
            if (top > 0) m.put(path.toString(), "" + top);
            while (m.size() > 200) m.remove(m.keySet().iterator().next());
        }
        release();
        close();
    }

    public void handleEmbedded(Key k) { navigate(k.name(), k); }

    @Override public void handle(Key k) {
        Key b = keyBarHit(k);
        if (b != null) k = b;
        if (editing && hexKey(k)) return;
        if (hex && k.is("f2")) { action("HexEdit"); return; }
        String a = Keymap.action("viewer", k);
        if (a != null && action(a)) return;
        navigate(k.name(), k);
    }

    private void navigate(String n, Key k) {
        switch (n) {
            case "up", "k", "y", "ctrl-p", "ctrl-y", "backspace", "alt-k" -> top = prev(top);
            case "down", "j", "e", "enter", "ctrl-n", "ctrl-e", "alt-j" -> { if (end < src.size()) top = next(top); }
            case "wheel-up" -> { for (int i = 0; i < 3; i++) top = prev(top); }
            case "wheel-down" -> { for (int i = 0; i < 3 && end < src.size(); i++) { top = next(top); recompute(); } }
            case "pgdn", "space", "ctrl-v" -> { if (end < src.size()) { long o = top; for (int i = 0; i < h - 1; i++) o = next(o); top = o; recompute(); if (end >= src.size() && !hex) top = Math.max(0, Math.min(top, Math.max(lastPage(), 0))); } }
            case "pgup", "b", "alt-v" -> { for (int i = 0; i < h - 1; i++) top = prev(top); }
            case "d" -> { for (int i = 0; i < h / 2; i++) { recompute(); if (end < src.size()) top = next(top); } }
            case "u" -> { for (int i = 0; i < h / 2; i++) top = prev(top); }
            case "home", "g", "ctrl-home", "alt-<" -> { top = 0; left = 0; }
            case "end", "G", "ctrl-end", "alt->" -> top = lastPage();
            case "left", "h" -> { if (hex) top = Math.max(0, top - 1); else if (!wrap) left = Math.max(0, left - 1); }
            case "right", "l" -> { if (hex) top = Math.min(src.size(), top + 1); else if (!wrap) left++; }
            case "ctrl-left" -> left = Math.max(0, left - 10);
            case "ctrl-right" -> { if (!wrap) left += 10; }
            case "mouse-down", "mouse-double" -> { if (k.y() == 0) return; navigate(k.y() < h / 3 ? "pgup" : k.y() > h * 2 / 3 ? "pgdn" : "none", k); }
            default -> { return; }
        }
        recompute();
        cur = Math.max(top, Math.min(cur, end));
    }

    private void recompute() { long o = top; for (int r = 0; r < h && o < src.size(); r++) { long n = next(o); if (n <= o) break; o = n; } end = o; }

    @Override public boolean action(String a) {
        switch (a) {
            case "Quit" -> quit();
            case "Help" -> commander.app.Help.show("viewer");
            case "WrapMode" -> { wrap = !wrap; left = 0; top = lineStart(top); Config.set("view_wrap", wrap); }
            case "HexMode" -> { hex = !hex; editing = false; cur = top; if (hex) top -= top % bpl(); else top = lineStart(top); cur = top; }
            case "HexEdit" -> { if (hex) { editing = !editing; cur = Math.max(cur, top); } }
            case "Save" -> { if (!changes.isEmpty() && saveChanges()) Msg.info("Hex editor", "Changes were saved"); }
            case "Goto" -> gotoDialog();
            case "Search" -> { if (search.ask(false, true, false) == 0) find(search.backwards ? (matchA >= 0 ? matchA : top) : top, search.backwards); }
            case "SearchBackward" -> { search.backwards = true; if (search.ask(false, true, false) == 0) find(matchA >= 0 ? matchA : end, search.backwards); }
            case "SearchContinue" -> again(false);
            case "SearchOpposite" -> again(true);
            case "MagicMode" -> toggleParsed();
            case "NroffMode" -> nroff = !nroff;
            case "Ruler" -> ruler = !ruler;
            case "Follow" -> { follow = !follow; if (follow) { src.refresh(); top = lastPage(); } }
            case "SelectCodepage" -> { Charset c = Charsets.choose(cs); if (c != null) setCharset(c); }
            case "SetBookmark" -> { int i = digit("Bookmark to set (0-9)"); if (i >= 0) marks[i] = top; }
            case "GotoBookmark" -> { int i = digit("Bookmark to visit (0-9)"); if (i >= 0 && marks[i] >= 0) top = marks[i]; }
            case "FileNext", "FilePrev" -> {
                if (neighbor == null || openOther == null) return true;
                VPath p = neighbor.apply(a.equals("FileNext") ? 1 : -1);
                if (p != null && canClose()) { changes.clear(); quit(); openOther.accept(p); }
            }
            case "ScreenList", "ScreenNext", "ScreenPrev", "Shell" -> commander.app.FileManager.global(a);
            default -> { return false; }
        }
        return true;
    }

    private static int digit(String t) { String s = Msg.input("Bookmark", t, null, "0"); return s != null && s.matches("\\d") ? s.charAt(0) - '0' : -1; }

    private void gotoDialog() {
        Form f = new Form("Goto", 44);
        Widgets.Input i = f.input("", "goto", "");
        Widgets.Radio r = f.radio(0, "&Line number", "Pe&rcents", "&Decimal offset", "He&xadecimal offset");
        f.buttons("&OK", "&Cancel");
        if (!f.ok()) return;
        try {
            String t = i.get().trim();
            long o;
            switch (r.sel) {
                case 0 -> { long n = Long.parseLong(t) - 1; o = 0; while (n-- > 0 && o < src.size()) o = Math.min(src.size(), lineEnd(o) + unit()); }
                case 1 -> o = src.size() * Math.min(100, Long.parseLong(t.replace("%", ""))) / 100;
                case 2 -> o = Long.parseLong(t);
                default -> o = Long.parseLong(t.replaceFirst("^0[xX]", ""), 16);
            }
            jump(o);
        } catch (NumberFormatException e) { Msg.error("Invalid number"); }
    }

    public void gotoLine(int n) { long o = 0; while (--n > 0 && o < src.size()) o = Math.min(src.size(), lineEnd(o) + unit()); jump(o); matchA = o; matchB = lineEnd(o); }

    private void jump(long o) {
        o = Math.max(0, Math.min(src.size(), o));
        if (hex) { top = o - o % bpl(); cur = o; } else {
            top = lineStart(o);
            if (wrap) while (true) { long n = row(top, null, 0, 0, 0); if (n > o || n <= top) break; top = n; }
        }
    }

    private void again(boolean flip) {
        if (search.pattern == null && search.hex == null) { action("Search"); return; }
        boolean back = search.backwards ^ flip;
        find(matchA < 0 ? top : back ? matchA : matchA + 1, back);
    }

    private void find(long from, boolean back) {
        long[] m = search.hex != null ? findHex(from, back) : findText(from, back);
        if (m == null) { Msg.info("Search", "Search string not found"); return; }
        matchA = m[0]; matchB = m[1];
        cur = matchA;
        if (matchA < top || matchA >= end) { jump(matchA); if (!hex) for (int i = 0; i < Math.min(3, h / 4); i++) top = prev(top); }
        if (!hex && !wrap) {
            int col = 0;
            for (long o = lineStart(matchA); o < matchA; ) { int c = decode(o); int l = Math.max(1, len); col += c == '\t' ? 8 - col % 8 : 1; o += l; }
            if (col < left || col >= left + w - 5) left = Math.max(0, col - w / 2);
        }
    }

    private long[] findHex(long from, boolean back) {
        byte[] p = search.hex;
        for (long o = back ? from - 1 : from; o >= 0 && o + p.length <= src.size(); o += back ? -1 : 1) {
            int i = 0;
            while (i < p.length && src.at(o + i) == (p[i] & 255)) i++;
            if (i == p.length) return new long[]{o, o + p.length};
        }
        return null;
    }

    private static final int CHUNK = 1 << 18, OVERLAP = 1 << 12;

    private long[] findText(long from, boolean back) {
        long a = back ? Math.max(0, from - CHUNK) : Math.max(0, from);
        while (true) {
            if (back) a = a == 0 ? 0 : lineStart(a);
            long stop = back ? Math.min(from, a + 2L * CHUNK) : Math.min(src.size(), a + CHUNK + OVERLAP);
            StringBuilder sb = new StringBuilder();
            long[] off = new long[(int) Math.max(0, stop - a) * 2 + 2];
            for (long o = a; o < stop; ) {
                int c = decode(o), l = len;
                off[sb.length()] = o;
                if (c < 0) c = 0xFFFD;
                sb.appendCodePoint(c);
                if (c > 0xFFFF) off[sb.length() - 1] = o;
                o += l;
                off[sb.length()] = o;
            }
            Matcher m = search.pattern.matcher(sb);
            m.useTransparentBounds(true);
            long[] r = null;
            int at = 0;
            while (at <= sb.length() && m.find(at)) {
                if (m.end() == m.start()) { at = m.end() + 1; continue; }
                r = new long[]{off[m.start()], off[m.end()]};
                if (!back) return r;
                at = m.start() + 1;
            }
            if (r != null) return r;
            if (back) { if (a == 0) return null; from = Math.min(from, a + OVERLAP); a = Math.max(0, a - CHUNK); }
            else { if (stop >= src.size()) return null; a = stop - OVERLAP; }
        }
    }
}
