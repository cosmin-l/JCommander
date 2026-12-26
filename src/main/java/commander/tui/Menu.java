package commander.tui;

import java.util.*;

/** One pull-down menu. A null entry is a separator. */
public final class Menu {
    public record Item(String label, String action) {}
    public final String title;
    public final List<Item> items = new ArrayList<>();

    public Menu(String title, String... labelAction) {
        this.title = title;
        for (int i = 0; i + 1 < labelAction.length; i += 2)
            items.add(labelAction[i].equals("-") ? null : new Item(labelAction[i], labelAction[i + 1]));
    }

    public static void bar(Screen s, List<Menu> menus, int active) {
        s.fill(0, 0, s.w, 1, ' ', Skin.get("menu._default_"));
        int x = 1;
        for (int i = 0; i < menus.size(); i++) {
            Menu m = menus.get(i);
            String t = " " + m.title + " ";
            Widgets.hot(s, x, 0, t, Skin.get(i == active ? "menu.menusel" : "menu._default_"), Skin.get(i == active ? "menu.menuhotsel" : "menu.menuhot"), s.w);
            x += Widgets.plain(t).length() + 2;
        }
    }

    /** Runs the menu modally and returns the chosen action or null. */
    public static String run(List<Menu> menus, int start) { return run(menus, start, commander.Config.flag("drop_menus", false)); }

    /** Without "dropped" only the bar is active first: letters choose a title there. */
    public static String run(List<Menu> menus, int start, boolean dropped) {
        if (menus.isEmpty()) return null;
        MenuDialog d = new MenuDialog(menus, Math.max(0, Math.min(start, menus.size() - 1)));
        d.dropped = dropped;
        Ui.run(d);
        return d.result;
    }

    public static int hit(List<Menu> menus, int mx) {
        int x = 1;
        for (int i = 0; i < menus.size(); i++) {
            int l = Widgets.plain(menus.get(i).title).length() + 2;
            if (mx >= x && mx < x + l) return i;
            x += l + 2;
        }
        return -1;
    }

    private static final class MenuDialog extends Dialog {
        final List<Menu> menus;
        int cur, sel, top;
        String result;
        boolean dropped;

        MenuDialog(List<Menu> menus, int cur) { super("", 0, 0); this.menus = menus; this.cur = cur; }

        private int menuLeft() {
            int x = 1;
            for (int i = 0; i < cur; i++) x += Widgets.plain(menus.get(i).title).length() + 4;
            return Math.max(0, Math.min(x - 1, Ui.scr.w - wide() - 4));
        }

        private int wide() {
            int w = 10;
            for (Item it : menus.get(cur).items) if (it != null) w = Math.max(w, Widgets.plain(it.label).length() + 3 + Ui.keyLabel(it.action).length());
            return w;
        }

        private int rows() { return Math.min(menus.get(cur).items.size(), Ui.scr.h - 4); }

        @Override public void draw(Screen s) {
            bar(s, menus, cur);
            if (!dropped) { s.cursor(-1, -1); return; }
            Menu m = menus.get(cur);
            int x = menuLeft(), w = wide(), n = rows();
            if (sel < top) top = sel;
            if (sel >= top + n) top = sel - n + 1;
            long def = Skin.get("menu._default_");
            s.fill(x, 1, w + 4, n + 2, ' ', def);
            s.shade(x + w + 4, 2, 2, n + 2, Skin.get("core.shadow"));
            s.shade(x + 2, n + 3, w + 4, 1, Skin.get("core.shadow"));
            s.box(x, 1, w + 4, n + 2, def, Skin.doubleLines);
            for (int r = 0; r < n; r++) {
                int i = top + r;
                Item it = m.items.get(i);
                if (it == null) { s.hline(x + 1, r + 2, w + 2, def); continue; }
                long a = Skin.get(i == sel ? "menu.menusel" : "menu._default_");
                s.cell(x + 1, r + 2, w + 2, "", a);
                Widgets.hot(s, x + 2, r + 2, it.label, a, Skin.get(i == sel ? "menu.menuhotsel" : "menu.menuhot"), w);
                String k = Ui.keyLabel(it.action);
                s.text(x + 2 + w - k.length(), r + 2, k, a);
            }
            s.cursor(-1, -1);
        }

        private void move(int d) {
            List<Item> l = menus.get(cur).items;
            do sel = Math.floorMod(sel + d, l.size()); while (l.get(sel) == null);
        }

        private void swap(int d) { cur = Math.floorMod(cur + d, menus.size()); sel = top = 0; }

        private void pick() { result = menus.get(cur).items.get(sel).action; close(0); }

        private boolean title(char c) {
            for (int i = 0; i < menus.size(); i++) if (Widgets.hotkey(menus.get(i).title) == c) { cur = i; sel = top = 0; return dropped = true; }
            return false;
        }

        @Override public void handle(Key k) {
            if (!dropped) switch (k.name()) {
                case "down", "enter", "up" -> { dropped = true; return; }
                case "mouse-up", "mouse-drag" -> { return; }
                case "mouse-down", "mouse-double" -> { if (k.y() == 0) dropped = true; else { close(-1); return; } }
                case "home", "end", "pgup", "pgdn", "wheel-up", "wheel-down", "ctrl-n", "ctrl-p" -> { return; }
                default -> { if (k.name().length() == 1) { title(Character.toLowerCase(k.name().charAt(0))); return; } }
            }
            switch (k.name()) {
                case "esc", "f10", "f9", "ctrl-c", "ctrl-g" -> close(-1);
                case "left" -> swap(-1);
                case "right" -> swap(1);
                case "up", "wheel-up", "ctrl-p" -> move(-1);
                case "down", "wheel-down", "ctrl-n" -> move(1);
                case "home", "pgup" -> { sel = -1; move(1); }
                case "end", "pgdn" -> { sel = 0; move(-1); }
                case "enter" -> pick();
                case "mouse-down", "mouse-double", "mouse-drag" -> {
                    if (k.y() == 0) { int m = hit(menus, k.x()); if (m >= 0) { if (m != cur) { cur = m; sel = top = 0; } } else close(-1); return; }
                    int x = menuLeft(), r = k.y() - 2;
                    if (k.x() > x && k.x() < x + wide() + 3 && r >= 0 && r < rows()) { if (menus.get(cur).items.get(top + r) != null) sel = top + r; }
                    else if (!k.is("mouse-drag")) close(-1);
                }
                case "mouse-up" -> {
                    int x = menuLeft(), r = k.y() - 2;
                    if (k.x() > x && k.x() < x + wide() + 3 && r >= 0 && r < rows() && menus.get(cur).items.get(top + r) != null) { sel = top + r; pick(); }
                }
                default -> {
                    String n = k.name().startsWith("alt-") ? k.name().substring(4) : k.name();
                    if (n.length() != 1) return;
                    char c = Character.toLowerCase(n.charAt(0));
                    if (k.name().startsWith("alt-")) {
                        title(c);
                        return;
                    }
                    List<Item> l = menus.get(cur).items;
                    for (int i = 0; i < l.size(); i++) if (l.get(i) != null && Widgets.hotkey(l.get(i).label) == c) { sel = i; pick(); return; }
                }
            }
        }
    }
}
