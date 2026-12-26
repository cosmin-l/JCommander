package commander.tui;

import commander.Config;
import java.util.*;
import java.util.function.*;

/** All dialog controls. Labels mark their hot key with '&'. */
public final class Widgets {
    private Widgets() {}

    public static String plain(String s) {
        int i = s.indexOf('&');
        return i >= 0 && i + 1 < s.length() && s.charAt(i + 1) != ' ' ? s.substring(0, i) + s.substring(i + 1) : s;
    }

    public static char hotkey(String s) {
        int i = s.indexOf('&');
        return i >= 0 && i + 1 < s.length() && s.charAt(i + 1) != ' ' ? Character.toLowerCase(s.charAt(i + 1)) : 0;
    }

    public static int hot(Screen s, int x, int y, String label, long attr, long hotAttr, int max) {
        int i = label.indexOf('&');
        String p = plain(label);
        int e = s.text(x, y, p, attr, max);
        if (!p.equals(label) && i < max) s.text(x + i, y, p.substring(i, i + 1), hotAttr, 1);
        return e;
    }

    public abstract static class Widget {
        public int x, y, w = 1, h = 1;
        public Dialog dlg;
        public String label = "";
        public boolean disabled;
        public boolean focusable() { return true; }
        public abstract void draw(Screen s, int ox, int oy, boolean focus);
        public boolean key(Key k) { return false; }
        /** Mouse position relative to the widget. */
        public void mouse(Key k, int mx, int my) { }
        public void activate() { }
        long norm() { return dlg.color("_default_"); }
        long focusAttr(boolean f) { return dlg.color(f ? "dfocus" : "_default_"); }
        long hotAttr(boolean f) { return dlg.color(f ? "dhotfocus" : "dhotnormal"); }
    }

    public static class Label extends Widget {
        public Supplier<String> text;
        public boolean center;
        public Label(Supplier<String> t) { text = t; }
        @Override public boolean focusable() { return false; }
        @Override public void draw(Screen s, int ox, int oy, boolean f) {
            String t = Screen.fit(text.get(), w);
            s.cell(ox, oy, w, center ? " ".repeat(Math.max(0, (w - Screen.width(t)) / 2)) + t : t, norm());
        }
    }

    public static class Line extends Widget {
        public Line(String t) { label = t; }
        @Override public boolean focusable() { return false; }
        @Override public void draw(Screen s, int ox, int oy, boolean f) {
            s.hline(ox, oy, w, norm());
            if (!label.isEmpty()) s.text(ox + 1, oy, " " + label + " ", dlg.color("dtitle"), w - 2);
        }
    }

    public static class Button extends Widget {
        public Runnable action;
        public boolean def;
        public Button(String l) { label = l; w = text().length() - (hotkey(l) != 0 ? 1 : 0); }
        private String text() { return def ? "[< " + label + " >]" : "[ " + label + " ]"; }
        public void setDefault() { def = true; w = plain(text()).length(); }
        @Override public void draw(Screen s, int ox, int oy, boolean f) {
            hot(s, ox, oy, text(), focusAttr(f), hotAttr(f), w);
            if (f) s.cursor(ox + (def ? 3 : 2), oy);
        }
        @Override public boolean key(Key k) { if (k.is("enter") || k.is("space")) { activate(); return true; } return false; }
        @Override public void mouse(Key k, int mx, int my) { if (k.is("mouse-down") || k.is("mouse-double")) activate(); }
        @Override public void activate() { if (action != null) action.run(); }
    }

    public static class Check extends Widget {
        public boolean on;
        public Consumer<Boolean> changed;
        public Check(String l, boolean on) { label = l; this.on = on; w = plain(l).length() + 4; }
        @Override public void draw(Screen s, int ox, int oy, boolean f) {
            s.text(ox, oy, on ? "[x] " : "[ ] ", focusAttr(f), 4);
            hot(s, ox + 4, oy, label, focusAttr(f), hotAttr(f), w - 4);
            if (f) s.cursor(ox + 1, oy);
        }
        @Override public boolean key(Key k) { if (k.is("space")) { activate(); return true; } return false; }
        @Override public void mouse(Key k, int mx, int my) { if (k.is("mouse-down") || k.is("mouse-double")) activate(); }
        @Override public void activate() { on = !on; if (changed != null) changed.accept(on); }
    }

    public static class Radio extends Widget {
        public final String[] items;
        public int sel, cur;
        public Consumer<Integer> changed;
        public Radio(int sel, String... items) {
            this.items = items; this.sel = cur = sel; h = items.length;
            for (String i : items) w = Math.max(w, plain(i).length() + 4);
        }
        @Override public void draw(Screen s, int ox, int oy, boolean f) {
            for (int i = 0; i < items.length; i++) {
                boolean c = f && i == cur;
                s.text(ox, oy + i, i == sel ? "(*) " : "( ) ", focusAttr(c), 4);
                hot(s, ox + 4, oy + i, items[i], focusAttr(c), hotAttr(c), w - 4);
                if (c) s.cursor(ox + 1, oy + i);
            }
        }
        private void pick(int i) { sel = cur = i; if (changed != null) changed.accept(i); }
        @Override public boolean key(Key k) {
            switch (k.name()) {
                case "up" -> { if (cur == 0) return false; cur--; }
                case "down" -> { if (cur == items.length - 1) return false; cur++; }
                case "space" -> pick(cur);
                default -> { return false; }
            }
            return true;
        }
        @Override public void mouse(Key k, int mx, int my) { if ((k.is("mouse-down") || k.is("mouse-double")) && my < items.length) pick(my); }
        public boolean hotkeyPick(char c) {
            for (int i = 0; i < items.length; i++) if (hotkey(items[i]) == c) { pick(i); return true; }
            return false;
        }
    }

    /** Text entry with history and completion. */
    public static class Input extends Widget {
        public final LineEdit ed = new LineEdit();
        public String history;
        public boolean password;
        public BiFunction<String, Integer, Completion> completer;
        public Runnable changed;
        private List<String> hist;
        private int hpos = -1, off;
        private String draft = "";

        public Input(String history, String value) { this.history = history; ed.set(value); ed.fresh = !value.isEmpty(); }
        public String get() { return ed.get(); }

        @Override public void draw(Screen s, int ox, int oy, boolean f) {
            long a = dlg.color(disabled ? "disabled" : "input");
            if (history != null) { s.text(ox + w - 3, oy, "[^]", norm(), 3); }
            int vw = history != null ? w - 3 : w;
            drawLine(s, ox, oy, vw, f, a);
        }

        private void drawLine(Screen s, int ox, int oy, int vw, boolean f, long a) {
            String t = password ? "*".repeat(ed.text.length()) : ed.get();
            if (ed.pos < off) off = ed.pos;
            while (Screen.width(t.substring(off, ed.pos)) >= vw) off++;
            if (off > t.length()) off = t.length();
            s.cell(ox, oy, vw, t.substring(off), ed.fresh ? dlg.color("inputunchanged") : a);
            if (ed.mark >= 0) {
                int m1 = Math.max(off, Math.min(ed.mark, ed.pos)), m2 = Math.max(ed.mark, ed.pos);
                int px = Screen.width(t.substring(off, m1));
                if (px < vw && m1 < m2) s.text(ox + px, oy, t.substring(m1, m2), dlg.color("inputmark"), vw - px);
            }
            if (f) s.cursor(ox + Screen.width(t.substring(off, ed.pos)), oy);
        }

        private void recall(int d) {
            if (history == null) return;
            if (hist == null) hist = Config.history(history);
            if (hist.isEmpty()) return;
            if (hpos < 0) { if (d > 0) return; draft = ed.get(); hpos = hist.size(); }
            hpos += d;
            if (hpos >= hist.size()) { hpos = -1; ed.set(draft); }
            else { hpos = Math.max(0, hpos); ed.set(hist.get(hpos)); }
            if (changed != null) changed.run();
        }

        void popup() {
            if (history == null) return;
            List<String> l = Config.history(history);
            if (l.isEmpty()) return;
            int i = Msg.pick("History", l, l.size() - 1);
            if (i >= 0) { ed.set(l.get(i)); if (changed != null) changed.run(); }
        }

        @Override public boolean key(Key k) {
            switch (k.name()) {
                case "alt-p", "ctrl-up" -> { recall(-1); return true; }
                case "alt-n", "ctrl-down" -> { recall(1); return true; }
                case "alt-h" -> { popup(); return true; }
                case "alt-tab", "ctrl-alt-i" -> { if (completer != null) Completion.apply(ed, completer); return true; }
                case "ctrl-q" -> { Key q = Ui.nextKey(); if (q.printable()) ed.insert(q.name()); return true; }
                default -> { }
            }
            boolean r = ed.key(k);
            if (r && changed != null) changed.run();
            return r;
        }

        @Override public void mouse(Key k, int mx, int my) {
            if (!k.is("mouse-down") && !k.is("mouse-double")) return;
            if (history != null && mx >= w - 3) { popup(); return; }
            ed.fresh = false;
            ed.pos = Math.min(ed.text.length(), off + mx);
        }
    }

    /** Candidates for the word starting at {@code start}. */
    public record Completion(int start, List<String> items) {
        public static void apply(LineEdit ed, BiFunction<String, Integer, Completion> f) {
            Completion c = f.apply(ed.get(), ed.pos);
            if (c == null || c.items.isEmpty()) return;
            String common = c.items.get(0);
            for (String s : c.items) { int i = 0; while (i < common.length() && i < s.length() && common.charAt(i) == s.charAt(i)) i++; common = common.substring(0, i); }
            String cur = ed.get().substring(c.start, ed.pos);
            if (c.items.size() > 1 && common.length() <= cur.length()) {
                int i = Msg.pick("Completion", c.items, 0);
                if (i < 0) return;
                common = c.items.get(i);
            }
            ed.fresh = false; ed.mark = -1;
            ed.text.replace(c.start, ed.pos, common);
            ed.pos = c.start + common.length();
        }
    }

    public static class ListBox extends Widget {
        public List<String> items;
        public int sel, top;
        public Runnable enter, moved;
        public Predicate<Key> keys;
        public boolean search = true;
        private String typed = "";
        public ListBox(List<String> items, int sel) { this.items = items; this.sel = Math.max(0, sel); }

        @Override public void draw(Screen s, int ox, int oy, boolean f) {
            sel = Math.max(0, Math.min(sel, items.size() - 1));
            top = Math.max(0, Math.min(top, Math.max(0, items.size() - h)));
            if (sel < top) top = sel;
            if (sel >= top + h) top = sel - h + 1;
            for (int i = 0; i < h; i++) {
                int n = top + i;
                String t = n < items.size() ? items.get(n) : "";
                s.cell(ox, oy + i, w, " " + Screen.fit(t, w - 2), n == sel && n < items.size() ? focusAttr(true) : norm());
            }
            if (items.size() > h) {
                int p = items.size() <= 1 ? 0 : sel * (h - 1) / (items.size() - 1);
                for (int i = 0; i < h; i++) s.put(ox + w, oy + i, i == p ? '█' : '│', norm());
            }
            if (f) s.cursor(ox, oy + sel - top);
        }

        public void move(int to) {
            int o = sel;
            sel = Math.max(0, Math.min(items.size() - 1, to));
            if (o != sel && moved != null) moved.run();
        }

        @Override public boolean key(Key k) {
            if (keys != null && keys.test(k)) return true;
            String was = typed;
            typed = "";
            switch (k.name()) {
                case "up", "ctrl-p" -> move(sel - 1);
                case "down", "ctrl-n" -> move(sel + 1);
                case "pgup", "alt-v" -> move(sel - h + 1);
                case "pgdn", "ctrl-v" -> move(sel + h - 1);
                case "home", "ctrl-home" -> move(0);
                case "end", "ctrl-end" -> move(items.size() - 1);
                case "enter" -> { if (enter == null) return false; if (!items.isEmpty()) enter.run(); }
                default -> {
                    if (!search || !k.printable()) return false;
                    typed = was + Character.toString(k.ch()).toLowerCase();
                    for (int i = 0; i < items.size(); i++) if (items.get(i).strip().toLowerCase().startsWith(typed)) { move(i); return true; }
                    typed = "";
                    return false;                       // let the dialog try its hot keys
                }
            }
            return true;
        }

        @Override public void mouse(Key k, int mx, int my) {
            if (k.is("wheel-up")) move(sel - 3);
            else if (k.is("wheel-down")) move(sel + 3);
            else if (top + my < items.size() && !k.is("mouse-up")) {
                move(top + my);
                if (k.is("mouse-double") && enter != null) enter.run();
            }
        }
    }

    public static class Gauge extends Widget {
        public DoubleSupplier value;
        public Gauge(DoubleSupplier v) { value = v; }
        @Override public boolean focusable() { return false; }
        @Override public void draw(Screen s, int ox, int oy, boolean f) {
            double v = value.getAsDouble();
            if (v < 0) { s.cell(ox, oy, w, "", norm()); return; }
            v = Math.min(1, v);
            int bw = w - 7, n = (int) (bw * v);
            s.put(ox, oy, '[', norm());
            s.fill(ox + 1, oy, bw, 1, ' ', norm());
            s.fill(ox + 1, oy, n, 1, ' ', Skin.get("core.gauge"));
            s.put(ox + 1 + bw, oy, ']', norm());
            s.text(ox + bw + 2, oy, String.format("%4d%%", (int) (v * 100)), norm());
        }
    }
}
