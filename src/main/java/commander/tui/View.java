package commander.tui;

import java.util.List;

/** A full-screen window such as the file manager, a viewer or an editor. */
public abstract class View {
    public Runnable onClose;
    public abstract String title();
    public abstract void draw(Screen s);
    public abstract void handle(Key k);
    /** Called regularly; returns true if a redraw is needed. */
    public boolean tick() { return false; }
    /** Asks to close; returns false if the user cancelled. */
    public boolean canClose() { return true; }
    public abstract String context();
    /** File system the view still needs, or null. */
    public commander.vfs.Vfs vfs() { return null; }
    public List<Menu> menus() { return List.of(); }
    public abstract boolean action(String name);

    public final void close() {
        Ui.views.remove(this);
        Ui.invalidate();
        if (onClose != null) { Runnable r = onClose; onClose = null; r.run(); }
    }

    /** Draws the function key bar; labels come in pairs 1..10. */
    public static void keyBar(Screen s, String... labels) {
        int y = s.h - 1, n = labels.length;
        long num = Skin.get("buttonbar.hotkey"), txt = Skin.get("buttonbar.button");
        for (int i = 0; i < n; i++) {
            int x = i * s.w / n, e = (i + 1) * s.w / n;
            String d = String.valueOf(i + 1);
            if (i == 9 || n <= 9) { } else d = " " + d;
            s.cell(x, y, d.length(), d, num);
            s.cell(x + d.length(), y, e - x - d.length(), labels[i] == null ? "" : labels[i], txt);
        }
    }

    /** Maps a click on the function key bar to a key name or null. */
    public static Key keyBarHit(Key k) {
        if (!k.is("mouse-down") && !k.is("mouse-double") || k.y() != Ui.scr.h - 1) return null;
        for (int i = 0; i < 10; i++) if (k.x() < (i + 1) * Ui.scr.w / 10) return Key.of("f" + (i + 1));
        return null;
    }
}
