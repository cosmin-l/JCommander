package commander.tui;

import commander.tui.Widgets.*;
import java.util.*;
import java.util.function.*;

/** Modal window with controls. Positions inside are relative to the top left border corner. */
public class Dialog {
    public String title;
    public int w, h;
    public boolean error;
    public final List<Widget> items = new ArrayList<>();
    public Widget focus;
    protected boolean closed;
    public int result = -1;
    public Predicate<Key> keys;
    public BooleanSupplier ticker;
    /** Fixed position or -1 for centered. */
    public int fx = -1, fy = -1;
    private Widget capture;

    public Dialog(String title, int w, int h) { this.title = title; this.w = w; this.h = h; }

    public <T extends Widget> T add(T c, int x, int y, int cw) {
        c.x = x; c.y = y; c.dlg = this;
        if (cw > 0) c.w = cw;
        items.add(c);
        if (focus == null && c.focusable()) focus = c;
        return c;
    }

    public long color(String key) {
        if (key.startsWith("input") || key.equals("disabled")) return Skin.get("core." + key);
        return Skin.get((error ? "error." : "dialog.") + (error && key.equals("dtitle") ? "errdtitle" : key));
    }

    String describe() { StringBuilder sb = new StringBuilder(title); for (Widget c : items) sb.append(" | ").append(c instanceof Label l ? l.text.get() : c.label); return sb.toString(); }

    public void close(int r) { result = r; closed = true; }
    public int run() { closed = false; return Ui.run(this); }
    public boolean tick() { return ticker != null && ticker.getAsBoolean(); }
    public int left() { return fx >= 0 ? fx : Math.max(0, (Ui.scr.w - w) / 2); }
    public int top() { return fy >= 0 ? fy : Math.max(0, (Ui.scr.h - h) / 2 - (h < Ui.scr.h - 8 ? 1 : 0)); }

    public void draw(Screen s) {
        int x = left(), y = top();
        long a = color("_default_");
        s.shade(x + w, y + 1, 2, h, Skin.get("core.shadow"));
        s.shade(x + 2, y + h, w, 1, Skin.get("core.shadow"));
        s.fill(x, y, w, h, ' ', a);
        s.box(x + 1, y, w - 2, h, a, Skin.doubleLines);
        if (!title.isEmpty()) { String t = " " + Screen.fit(title, w - 8) + " "; s.text(x + (w - Screen.width(t)) / 2, y, t, color("dtitle")); }
        s.cursor(-1, -1);
        for (Widget c : items) if (c != focus) c.draw(s, x + c.x, y + c.y, false);
        if (focus != null) focus.draw(s, x + focus.x, y + focus.y, true);
    }

    public void next(int d) {
        if (items.isEmpty()) return;
        int i = items.indexOf(focus);
        for (int n = 0; n < items.size(); n++) {
            i = Math.floorMod(i + d, items.size());
            Widget c = items.get(i);
            if (c.focusable() && !c.disabled) { focus = c; if (c instanceof Radio r) r.cur = r.sel; return; }
        }
    }

    public void handle(Key k) {
        if (keys != null && keys.test(k)) return;
        if (k.isMouse()) { mouse(k); return; }
        if (focus != null && !k.is("esc") && focus.key(k)) return;
        switch (k.name()) {
            case "esc", "f10", "ctrl-c", "ctrl-g" -> close(-1);
            case "tab", "down", "right", "ctrl-n", "ctrl-f" -> next(1);
            case "shift-tab", "up", "left", "ctrl-p", "ctrl-b" -> next(-1);
            case "enter" -> { for (Widget c : items) if (c instanceof Button b && b.def) { b.activate(); return; } }
            default -> {
                String n = k.name().startsWith("alt-") ? k.name().substring(4) : k.name();
                if (n.length() != 1) return;
                char ch = Character.toLowerCase(n.charAt(0));
                for (Widget c : items) {
                    if (c.disabled) continue;
                    if (c instanceof Radio r && r.hotkeyPick(ch)) { focus = r; return; }
                    if (Widgets.hotkey(c.label) == ch && c.focusable()) { focus = c; c.activate(); return; }
                }
            }
        }
    }

    private void mouse(Key k) {
        int mx = k.x() - left(), my = k.y() - top();
        if (k.is("mouse-up")) { capture = null; return; }
        if (k.is("mouse-drag")) { if (capture instanceof ListBox) capture.mouse(k, mx - capture.x, Math.max(0, Math.min(capture.h - 1, my - capture.y))); return; }
        for (Widget c : items) if (c.focusable() && !c.disabled && mx >= c.x && mx < c.x + c.w && my >= c.y && my < c.y + c.h) {
            focus = c; capture = c;
            c.mouse(k, mx - c.x, my - c.y);
            return;
        }
    }
}
