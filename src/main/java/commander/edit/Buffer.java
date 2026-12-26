package commander.edit;

import java.util.*;

/** Text as a list of lines. Every change goes through {@link #replace}, which records undo information. */
public final class Buffer {
    public record Pos(int line, int col) implements Comparable<Pos> {
        @Override public int compareTo(Pos o) { return line != o.line ? line - o.line : col - o.col; }
    }
    private record Edit(Pos at, String removed, String inserted, Pos before, int group) {}

    public final ArrayList<String> lines = new ArrayList<>(List.of(""));
    private final ArrayDeque<Edit> undo = new ArrayDeque<>(), redo = new ArrayDeque<>();
    private int group, savedDepth;
    public Pos cursor = new Pos(0, 0);
    /** Block anchor and end; null when nothing is selected. */
    public Pos markA, markB;
    public final TreeSet<Integer> bookmarks = new TreeSet<>();
    /** First line whose syntax state may have changed. */
    public int dirtyFrom;
    private String lastTyped = "";

    public void load(String text) {
        lines.clear();
        int s = 0, e;
        while ((e = text.indexOf('\n', s)) >= 0) { lines.add(text.substring(s, e)); s = e + 1; }
        lines.add(text.substring(s));
        undo.clear(); redo.clear(); savedDepth = 0; dirtyFrom = 0;
        cursor = new Pos(0, 0); markA = markB = null; bookmarks.clear();
    }

    public int count() { return lines.size(); }
    public String line(int i) { return lines.get(i); }
    public boolean modified() { return undo.size() != savedDepth; }
    public void saved() { savedDepth = undo.size(); }
    /** Starts a new undo step. */
    public void step() { group++; lastTyped = ""; }

    /** Typed text joins the previous step while the user keeps writing a word. */
    public void typingStep(String s) {
        boolean word = !s.isEmpty() && Character.isLetterOrDigit(s.charAt(0));
        if (!(word && lastTyped.equals("w"))) group++;
        lastTyped = word ? "w" : "";
    }

    public Pos clamp(Pos p) {
        int l = Math.max(0, Math.min(p.line, lines.size() - 1));
        return new Pos(l, Math.max(0, Math.min(p.col, lines.get(l).length())));
    }

    public String text(Pos a, Pos b) {
        if (a.compareTo(b) > 0) { Pos t = a; a = b; b = t; }
        if (a.line == b.line) return lines.get(a.line).substring(a.col, b.col);
        StringBuilder sb = new StringBuilder(lines.get(a.line).substring(a.col));
        for (int i = a.line + 1; i < b.line; i++) sb.append('\n').append(lines.get(i));
        return sb.append('\n').append(lines.get(b.line), 0, b.col).toString();
    }

    public String all() { return String.join("\n", lines); }

    /** Replaces the range and returns the position after the inserted text. */
    public Pos replace(Pos a, Pos b, String ins) {
        if (a.compareTo(b) > 0) { Pos t = a; a = b; b = t; }
        String rem = text(a, b);
        if (rem.isEmpty() && ins.isEmpty()) return a;
        if (undo.size() < savedDepth) savedDepth = -1;
        undo.addLast(new Edit(a, rem, ins, cursor, group));
        redo.clear();
        return apply(a, b, ins);
    }

    private static Pos after(Pos a, String s) {
        int n = 0, last = -1;
        for (int i = s.indexOf('\n'); i >= 0; i = s.indexOf('\n', i + 1)) { n++; last = i; }
        return n == 0 ? new Pos(a.line, a.col + s.length()) : new Pos(a.line + n, s.length() - last - 1);
    }

    private Pos apply(Pos a, Pos b, String ins) {
        String head = lines.get(a.line).substring(0, a.col), tail = lines.get(b.line).substring(b.col);
        Pos end = after(a, ins);
        if (a.line == b.line && end.line == a.line) lines.set(a.line, head + ins + tail);
        else {
            List<String> n = new ArrayList<>(Arrays.asList((head + ins + tail).split("\n", -1)));
            List<String> sub = lines.subList(a.line, b.line + 1);
            int common = Math.min(sub.size(), n.size());
            for (int i = 0; i < common; i++) sub.set(i, n.get(i));
            if (n.size() > common) lines.addAll(a.line + common, n.subList(common, n.size()));
            else if (sub.size() > common) sub.subList(common, sub.size()).clear();
        }
        dirtyFrom = Math.min(dirtyFrom, a.line);
        markA = shift(markA, a, b, end);
        markB = shift(markB, a, b, end);
        int d = end.line - b.line;
        if (d != 0 && !bookmarks.isEmpty()) {
            TreeSet<Integer> m = new TreeSet<>();
            for (int l : bookmarks) if (l <= a.line) m.add(l); else if (l > b.line) m.add(l + d);
            bookmarks.clear(); bookmarks.addAll(m);
        }
        return end;
    }

    private static Pos shift(Pos p, Pos a, Pos b, Pos end) {
        if (p == null || p.compareTo(a) <= 0) return p;
        if (p.compareTo(b) < 0) return a;
        return p.line == b.line ? new Pos(end.line, end.col + p.col - b.col) : new Pos(p.line + end.line - b.line, p.col);
    }

    public boolean undo() { return revert(undo, redo, true); }
    public boolean redo() { return revert(redo, undo, false); }

    private boolean revert(ArrayDeque<Edit> from, ArrayDeque<Edit> to, boolean back) {
        if (from.isEmpty()) return false;
        int g = from.peekLast().group;
        while (!from.isEmpty() && from.peekLast().group == g) {
            Edit e = from.pollLast();
            Pos end = apply(e.at, after(e.at, back ? e.inserted : e.removed), back ? e.removed : e.inserted);
            cursor = back ? clamp(e.before) : end;
            to.addLast(e);
        }
        lastTyped = "";
        return true;
    }

    public boolean hasMark() { return markA != null && markB != null && !markA.equals(markB); }
    public Pos start() { return markA.compareTo(markB) <= 0 ? markA : markB; }
    public Pos end() { return markA.compareTo(markB) <= 0 ? markB : markA; }
}
