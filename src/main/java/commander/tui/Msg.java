package commander.tui;

import java.util.List;

/** Ready-made small dialogs. */
public final class Msg {
    private Msg() {}

    private static int width(String t, int min) {
        int w = min;
        for (String l : t.split("\n")) w = Math.max(w, Screen.width(l) + 8);
        return Math.max(24, Math.min(w, Math.max(30, Ui.scr.w - 6)));
    }

    public static int query(String title, String text, boolean error, String... buttons) {
        int bw = 8;
        for (String b : buttons) bw += b.length() + 6;
        Form f = new Form(title, width(text, bw));
        if (error) f.error();
        return f.centered(text).buttons(buttons).run();
    }

    public static void info(String title, String text) { query(title, text, false, "&OK"); }
    public static void error(String text) { query("Error", text == null ? "Unknown error" : text, true, "&Dismiss"); }
    public static boolean confirm(String title, String text) { return query(title, text, false, "&Yes", "&No") == 0; }

    public static String input(String title, String label, String history, String value) {
        Form f = new Form(title, 64);
        Widgets.Input i = f.input(label, history, value);
        f.buttons("&OK", "&Cancel");
        return f.ok() ? i.get() : null;
    }

    public static String password(String title, String label) {
        Form f = new Form(title, 56);
        Widgets.Input i = f.password(label);
        f.buttons("&OK", "&Cancel");
        return f.ok() ? i.get() : null;
    }

    /** Waits for one key of any kind. */
    public static Key key(String title, String text) {
        Dialog d = new Dialog(title, width(text, 24), 3);
        Key[] got = {null};
        d.add(new Widgets.Label(() -> text), 4, 1, d.w - 8).center = true;
        d.keys = k -> { if (k.isMouse()) return true; got[0] = k; d.close(0); return true; };
        d.run();
        return got[0];
    }

    /** Simple list; returns the chosen index or -1. */
    public static int pick(String title, List<String> items, int sel) {
        int w = title.length() + 10;
        for (String s : items) w = Math.max(w, Screen.width(s) + 10);
        w = Math.min(w, Ui.scr.w - 4);
        Form f = new Form(title, w);
        Widgets.ListBox l = f.list(items, sel, Math.max(1, Math.min(items.size(), Ui.scr.h - 6)));
        l.enter = () -> f.d.close(0);
        f.done();
        return f.d.run() == 0 && !items.isEmpty() ? l.sel : -1;
    }
}
