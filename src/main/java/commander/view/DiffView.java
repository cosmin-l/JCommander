package commander.view;

import commander.app.*;
import commander.edit.Editor;
import commander.tui.*;
import commander.vfs.*;
import java.io.*;
import java.nio.charset.*;
import java.util.*;

/** Side by side comparison of two text files with merging. */
public final class DiffView extends View {
    private record Row(int a, int b, int hunk) {}

    private final VPath[] path;
    @SuppressWarnings("unchecked") private final List<String>[] text = new List[2];
    private final Charset[] cs = {StandardCharsets.UTF_8, StandardCharsets.UTF_8};
    private final boolean[] changed = new boolean[2];
    private List<Myers.Hunk> hunks = List.of();
    private final List<Row> rows = new ArrayList<>();
    private int top, left, split = 50, tab = 8, h = 20;
    private int hunk = -1;
    private boolean numbers, status = true;
    private boolean noCase, noSpace, spaceChange, stripCr = true;
    private final SearchDialog search = new SearchDialog();
    private int found = -1;

    public DiffView(VPath a, VPath b) throws IOException { path = new VPath[]{a, b}; load(0); load(1); compare(); }

    private Charset force;

    private void load(int i) throws IOException {
        byte[] d;
        try (InputStream in = path[i].read()) { d = in.readAllBytes(); }
        String t;
        if (force != null) { cs[i] = force; t = new String(d, force); }
        else try { t = StandardCharsets.UTF_8.newDecoder().decode(java.nio.ByteBuffer.wrap(d)).toString(); cs[i] = StandardCharsets.UTF_8; }
        catch (CharacterCodingException e) { cs[i] = StandardCharsets.ISO_8859_1; t = new String(d, cs[i]); }
        text[i] = new ArrayList<>(Arrays.asList(t.split("\n", -1)));
        changed[i] = false;
    }

    private String key(String s) {
        if (stripCr && s.endsWith("\r")) s = s.substring(0, s.length() - 1);
        if (noSpace) s = s.replaceAll("\\s+", ""); else if (spaceChange) s = s.replaceAll("\\s+", " ").stripTrailing();
        return noCase ? s.toLowerCase() : s;
    }

    private void compare() {
        List<String> a = new ArrayList<>(), b = new ArrayList<>();
        for (String s : text[0]) a.add(key(s));
        for (String s : text[1]) b.add(key(s));
        hunks = Myers.diff(a, b);
        rows.clear();
        int i = 0, j = 0;
        for (int n = 0; n < hunks.size(); n++) {
            Myers.Hunk k = hunks.get(n);
            while (i < k.a1()) rows.add(new Row(i++, j++, -1));
            while (i < k.a2() || j < k.b2()) rows.add(new Row(i < k.a2() ? i++ : -1, j < k.b2() ? j++ : -1, n));
        }
        while (i < text[0].size() && j < text[1].size()) rows.add(new Row(i++, j++, -1));
        top = Math.max(0, Math.min(top, rows.size() - 1));
    }

    @Override public String title() { return "Diff: " + path[0].name() + " " + path[1].name(); }
    @Override public String context() { return "diffviewer"; }
    @Override public Vfs vfs() { return path[0].isLocal() ? path[1].fs() : path[0].fs(); }

    @Override public void draw(Screen s) {
        long def = Skin.get("diffviewer._default_"), st = Skin.get("statusbar._default_");
        h = Math.max(1, s.h - 2);
        int lw = Math.max(6, Math.min(s.w - 7, s.w * split / 100)), rw = s.w - lw - 1;
        s.fill(0, 0, s.w, 1, ' ', st);
        s.text(1, 0, (changed[0] ? "*" : "") + Screen.fit(path[0].toString(), lw - 3), st, lw - 1);
        String info = hunks.isEmpty() ? "identical" : (hunk >= 0 ? hunk + 1 : 1) + "/" + hunks.size();
        s.text(lw + 2, 0, (changed[1] ? "*" : "") + Screen.fit(path[1].toString(), Math.max(4, rw - 4 - info.length())), st);
        s.text(s.w - info.length() - 1, 0, info, st);
        for (int y = 0; y < h; y++) {
            int n = top + y;
            s.fill(0, y + 1, s.w, 1, ' ', def);
            s.put(lw, y + 1, '│', def);
            if (n >= rows.size()) continue;
            Row r = rows.get(n);
            side(s, 0, y + 1, lw, 0, r, n == found);
            side(s, lw + 1, y + 1, rw, 1, r, n == found);
        }
        keyBar(s, "Help", "Save", "", "Edit", "Merge", "", "Search", "", "Options", "Quit");
    }

    private void side(Screen s, int x, int y, int w, int side, Row r, boolean hit) {
        int l = side == 0 ? r.a : r.b, o = side == 0 ? r.b : r.a;
        long a = Skin.get(hit ? "viewer.selected" : l < 0 ? "diffviewer.removed" : r.hunk < 0 ? "diffviewer._default_" : o < 0 ? "diffviewer.added" : "diffviewer.changedline");
        if (r.hunk >= 0 || hit) s.fill(x, y, w, 1, ' ', a);
        if (status) { s.put(x, y, r.hunk < 0 ? ' ' : l < 0 ? ' ' : o < 0 ? side == 0 ? '-' : '+' : '*', a); x++; w--; }
        if (numbers) { s.text(x, y, l < 0 ? "" : Fmt.pad("" + (l + 1), 6), a); x += 7; w -= 7; }
        if (l < 0 || w <= 0) return;
        String t = line(side, l), u = o >= 0 ? line(1 - side, o) : null;
        int p = 0, e = t.length();
        if (u != null && r.hunk >= 0) {
            while (p < t.length() && p < u.length() && t.charAt(p) == u.charAt(p)) p++;
            int ue = u.length();
            while (e > p && ue > p && t.charAt(e - 1) == u.charAt(ue - 1)) { e--; ue--; }
        } else p = e;
        int c = 0;
        long hl = Skin.get("diffviewer.changednew");
        for (int i = 0; i < t.length() && c - left < w; ) {
            int cp = t.codePointAt(i), cw = cp == '\t' ? tab - c % tab : Math.max(1, Screen.width(cp));
            long at = i >= p && i < e ? hl : a;
            if (c >= left) { if (cp == '\t') s.fill(x + c - left, y, Math.min(cw, w - c + left), 1, ' ', at); else s.text(x + c - left, y, cp < 32 ? "." : Character.toString(cp), at, w - c + left); }
            c += cw;
            i += Character.charCount(cp);
        }
    }

    private String line(int side, int l) { String s = text[side].get(l); return s.endsWith("\r") ? s.substring(0, s.length() - 1) : s; }

    @Override public void handle(Key k) {
        Key b = keyBarHit(k);
        if (b != null) k = b;
        String a = Keymap.action("diffviewer", k);
        if (a != null && action(a)) return;
        switch (k.name()) {
            case "up", "k", "ctrl-p" -> scroll(-1); case "down", "j", "ctrl-n" -> scroll(1);
            case "wheel-up" -> scroll(-3); case "wheel-down" -> scroll(3);
            case "pgup", "b", "alt-v" -> scroll(-h + 1); case "pgdn", "space", "ctrl-v" -> scroll(h - 1);
            case "home", "g", "ctrl-home" -> { top = 0; left = 0; } case "end", "G", "ctrl-end" -> top = Math.max(0, rows.size() - h);
            case "left" -> left = Math.max(0, left - 1); case "right" -> left++;
            case "ctrl-left" -> left = Math.max(0, left - 8); case "ctrl-right" -> left += 8;
            case "2", "3", "4", "8" -> tab = k.ch() - '0';
            case ">" -> split = Math.min(90, split + 5); case "<" -> split = Math.max(10, split - 5); case "=" -> split = 50;
            default -> { }
        }
    }

    private void scroll(int d) { top = Math.max(0, Math.min(Math.max(0, rows.size() - 1), top + d)); }

    private int firstRow(int hk) { for (int i = 0; i < rows.size(); i++) if (rows.get(i).hunk == hk) return i; return 0; }

    private void hunkMove(int d) {
        if (hunks.isEmpty()) return;
        int n = hunk;
        if (n >= 0 && firstRow(n) != top && firstRow(n) < rows.size() - h) n = -1;
        if (n < 0) {                                     // continue from the visible position
            for (int i = 0; i < hunks.size(); i++) { int f = firstRow(i); if (d > 0 ? f > top || f == top && hunk < 0 : f < top) { n = i; if (d > 0) break; } }
            if (n < 0) return;
        } else n = Math.max(0, Math.min(hunks.size() - 1, n + d));
        hunk = n;
        top = firstRow(n);
    }

    private void merge(int from) {
        if (hunks.isEmpty()) return;
        int n = hunk;
        if (n < 0 || n >= hunks.size()) { n = -1; for (int i = top; i < rows.size() && n < 0; i++) n = rows.get(i).hunk; if (n < 0) return; }
        Myers.Hunk k = hunks.get(n);
        int to = 1 - from;
        List<String> src = new ArrayList<>(from == 0 ? text[0].subList(k.a1(), k.a2()) : text[1].subList(k.b1(), k.b2()));
        List<String> dst = to == 0 ? text[0].subList(k.a1(), k.a2()) : text[1].subList(k.b1(), k.b2());
        dst.clear();
        dst.addAll(src);
        changed[to] = true;
        compare();
        hunk = hunks.isEmpty() ? -1 : Math.min(n, hunks.size() - 1);
    }

    private boolean save() {
        for (int i = 0; i < 2; i++) if (changed[i]) {
            try (OutputStream o = path[i].write()) { o.write(String.join("\n", text[i]).getBytes(cs[i])); changed[i] = false; }
            catch (IOException e) { Msg.error("Cannot save " + path[i] + "\n" + FileJob.reason(e)); return false; }
            try { VfsManager.flush(path[i].fs()); } catch (IOException e) { Msg.error(e.getMessage()); return false; }
        }
        return true;
    }

    @Override public boolean canClose() {
        if (!changed[0] && !changed[1]) return true;
        int r = Msg.query("Quit", "Files were changed by merging. Save them?", true, "&Yes", "&No", "&Cancel");
        return r == 0 ? save() : r == 1;
    }

    private void edit(int i) {
        if (!canClose()) return;
        Editor e = Editor.open(path[i], Math.max(1, (top < rows.size() ? i == 0 ? rows.get(top).a : rows.get(top).b : 0) + 1));
        if (e != null) e.onClose = () -> { try { load(0); load(1); compare(); } catch (IOException x) { Msg.error(x.getMessage()); } };
    }

    private void find(boolean again) {
        if ((!again || search.pattern == null) && search.ask(false, false, false) != 0) return;
        int d = search.backwards ? -1 : 1;
        for (int i = found >= 0 && again ? found + d : top; i >= 0 && i < rows.size(); i += d) {
            Row r = rows.get(i);
            if (r.a >= 0 && search.pattern.matcher(line(0, r.a)).find() || r.b >= 0 && search.pattern.matcher(line(1, r.b)).find()) { found = i; top = Math.max(0, i - h / 3); return; }
        }
        Msg.info("Search", "Search string not found");
    }

    @Override public boolean action(String a) {
        switch (a) {
            case "Quit" -> { if (canClose()) close(); }
            case "Help" -> Help.show("diffviewer");
            case "Save" -> save();
            case "Edit" -> edit(0);
            case "EditOther" -> edit(1);
            case "Merge" -> merge(0);
            case "MergeOther" -> merge(1);
            case "Search" -> find(false);
            case "SearchContinue" -> find(true);
            case "HunkNext" -> hunkMove(1);
            case "HunkPrev" -> hunkMove(-1);
            case "Goto" -> {
                String s = Msg.input("Go to line", "Line number of the left file:", "goto", "");
                if (s != null) try { int n = Integer.parseInt(s.trim()) - 1; for (int i = 0; i < rows.size(); i++) if (rows.get(i).a >= n) { top = i; break; } } catch (NumberFormatException e) { Msg.error("Invalid number"); }
            }
            case "SelectCodepage" -> {
                if (changed[0] || changed[1]) { Msg.error("Save the files first"); return true; }
                Charset c = Charsets.choose(cs[0]);
                if (c != null) try { force = c; load(0); load(1); compare(); } catch (IOException e) { Msg.error(e.getMessage()); }
            }
            case "ShowNumbers" -> numbers = !numbers;
            case "ShowSymbols" -> status = !status;
            case "Swap" -> {
                if (!canClose()) return true;
                VPath p = path[0]; path[0] = path[1]; path[1] = p;
                try { load(0); load(1); compare(); } catch (IOException e) { Msg.error(e.getMessage()); }
            }
            case "Redo" -> { if (canClose()) try { load(0); load(1); compare(); } catch (IOException e) { Msg.error(e.getMessage()); } }
            case "Options" -> {
                Form f = new Form("Diff options", 48);
                Widgets.Check c = f.check("Ignore &case", noCase), sc = f.check("Ignore &space changes", spaceChange), sp = f.check("Ignore &all space", noSpace), cr = f.check("&Ignore trailing carriage return", stripCr);
                f.buttons("&OK", "&Cancel");
                if (f.ok()) { noCase = c.on; spaceChange = sc.on; noSpace = sp.on; stripCr = cr.on; hunk = -1; compare(); }
            }
            case "ScreenList", "ScreenNext", "ScreenPrev", "Shell" -> FileManager.global(a);
            default -> { return false; }
        }
        return true;
    }

    /** Test access. */
    public int hunkCount() { return hunks.size(); }
}
