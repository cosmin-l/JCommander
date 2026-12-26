package commander.tui;

/**
 * One input event. {@code name} is the canonical key name used by the key map, for example
 * "a", "ctrl-x", "alt-enter", "shift-f3", "mouse-down" or "paste".
 */
public record Key(String name, int ch, int x, int y, String text) {
    public static Key of(String name) { return new Key(name, 0, -1, -1, null); }
    public static Key chr(int cp) { return new Key(cp == ' ' ? "space" : Character.toString(cp), cp, -1, -1, null); }
    public static Key mouse(String name, int x, int y) { return new Key(name, 0, x, y, null); }
    public static Key paste(String text) { return new Key("paste", 0, -1, -1, text); }

    public boolean is(String n) { return name.equals(n); }
    public boolean printable() { return ch >= 32 && ch != 127; }
    public boolean isMouse() { return x >= 0; }

    /** Short label for menus, e.g. "C-x" or "M-Enter". */
    public static String label(String name) {
        StringBuilder sb = new StringBuilder();
        String r = name;
        while (true) {
            if (r.startsWith("ctrl-") && r.length() > 5) { sb.append("C-"); r = r.substring(5); }
            else if (r.startsWith("alt-") && r.length() > 4) { sb.append("M-"); r = r.substring(4); }
            else if (r.startsWith("shift-") && r.length() > 6) { sb.append("S-"); r = r.substring(6); }
            else break;
        }
        return sb + (r.length() > 1 ? Character.toUpperCase(r.charAt(0)) + r.substring(1) : r);
    }
}
