package commander.app;

import commander.Config;
import commander.tui.*;
import java.util.*;

/** Hypertext help. Pages start with "[[id]] Title"; links are written as "{Text|id}". */
public final class Help {
    private Help() {}
    private record Link(int line, int col, String text, String to) {}

    public static void show(String page) {
        Map<String, List<String>> pages = new LinkedHashMap<>();
        List<String> cur = null;
        for (String l : Config.text("help.txt").split("\r?\n")) {
            if (l.startsWith("[[")) { int e = l.indexOf("]]"); pages.put(l.substring(2, e), cur = new ArrayList<>(List.of(l.substring(e + 2).strip()))); }
            else if (cur != null) cur.add(l);
        }
        String[] at = {pages.containsKey(page) ? page : "contents"};
        Deque<String> back = new ArrayDeque<>();
        int[] top = {0}, sel = {0};
        int w = Math.min(76, Ui.scr.w - 2), h = Math.max(8, Ui.scr.h - 4);
        Map<String, List<Link>> links = new HashMap<>();
        Map<String, List<String>> plain = new HashMap<>();
        pages.forEach((id, ls) -> {
            List<Link> k = new ArrayList<>(); List<String> p = new ArrayList<>();
            for (int i = 0; i < ls.size(); i++) {
                StringBuilder sb = new StringBuilder();
                String l = ls.get(i);
                for (int c = 0; c < l.length(); c++) {
                    int e = l.charAt(c) == '{' ? l.indexOf('}', c) : -1, m = e < 0 ? -1 : l.indexOf('|', c);
                    if (m > 0 && m < e && pages.containsKey(l.substring(m + 1, e))) { k.add(new Link(i, sb.length(), l.substring(c + 1, m), l.substring(m + 1, e))); sb.append(l, c + 1, m); c = e; }
                    else sb.append(l.charAt(c));
                }
                p.add(sb.toString());
            }
            links.put(id, k); plain.put(id, p);
        });
        Dialog d = new Dialog("Help", w, h) {
            @Override public void draw(Screen s) {
                super.draw(s);
                long a = Skin.get("help._default_");
                s.fill(left() + 2, top() + 1, w - 4, h - 2, ' ', a);
                List<String> p = plain.get(at[0]);
                List<Link> k = links.get(at[0]);
                for (int i = 0; i < h - 3 && top[0] + i < p.size(); i++) s.text(left() + 3, top() + 1 + i, p.get(top[0] + i), i + top[0] == 0 ? Skin.get("help.helpbold") : a, w - 6);
                for (int i = 0; i < k.size(); i++) {
                    Link l = k.get(i);
                    int y = l.line - top[0];
                    if (y >= 0 && y < h - 3) s.text(left() + 3 + l.col, top() + 1 + y, l.text, Skin.get(i == sel[0] ? "help.helpslink" : "help.helplink"), Math.max(0, w - 6 - l.col));
                }
                s.text(left() + 3, top() + h - 2, "Enter: follow   Left: back   C: contents   Esc: close", Skin.get("help.helpbold"), w - 6);
            }
        };
        d.keys = k -> {
            List<String> p = plain.get(at[0]);
            List<Link> l = links.get(at[0]);
            int page1 = h - 4, max = Math.max(0, p.size() - (h - 3));
            switch (k.name()) {
                case "down", "tab" -> { if (sel[0] + 1 < l.size() && l.get(sel[0] + 1).line < top[0] + h - 3) sel[0]++; else top[0] = Math.min(max, top[0] + 1); }
                case "up", "shift-tab" -> { if (sel[0] > 0 && l.get(sel[0] - 1).line >= top[0]) sel[0]--; else top[0] = Math.max(0, top[0] - 1); }
                case "pgdn", "space" -> top[0] = Math.min(max, top[0] + page1);
                case "pgup" -> top[0] = Math.max(0, top[0] - page1);
                case "wheel-down" -> top[0] = Math.min(max, top[0] + 3);
                case "wheel-up" -> top[0] = Math.max(0, top[0] - 3);
                case "home" -> { top[0] = 0; sel[0] = 0; }
                case "end" -> top[0] = max;
                case "enter", "right", "mouse-down" -> {
                    if (k.isMouse()) {
                        int hit = -1;
                        for (int i = 0; i < l.size(); i++) if (l.get(i).line - top[0] == k.y() - d.top() - 1 && k.x() - d.left() - 3 >= l.get(i).col && k.x() - d.left() - 3 < l.get(i).col + l.get(i).text.length()) hit = i;
                        if (hit < 0) return true;
                        sel[0] = hit;
                    }
                    if (sel[0] < l.size()) { back.push(at[0]); at[0] = l.get(sel[0]).to; top[0] = 0; sel[0] = 0; }
                }
                case "left", "backspace", "l" -> { if (!back.isEmpty()) { at[0] = back.pop(); top[0] = 0; sel[0] = 0; } }
                case "c", "C", "f2" -> { back.push(at[0]); at[0] = "contents"; top[0] = 0; sel[0] = 0; }
                case "esc", "f10", "q", "f1" -> d.close(0);
                default -> { }
            }
            return true;
        };
        d.run();
    }
}
