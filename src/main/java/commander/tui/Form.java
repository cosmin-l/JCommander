package commander.tui;

import commander.Config;
import commander.tui.Widgets.*;
import java.util.*;
import java.util.function.*;

/** Builds dialogs row by row, optionally with two columns. */
public final class Form {
    public final Dialog d;
    private int row = 1, col, x0 = 3, cw, splitRow, maxRow;
    private boolean split;
    private final List<Input> inputs = new ArrayList<>();
    /** Completion used by path inputs; installed by the application. */
    public static BiFunction<String, Integer, Completion> fileCompleter;

    public Form(String title, int w) { d = new Dialog(title, Math.min(w, Math.max(20, Ui.scr.w)), 3); cw = d.w - 6; }

    public Form error() { d.error = true; return this; }

    private <T extends Widget> T put(T c, int w, int h) { d.add(c, x0, row, w); c.h = h; row += h; return c; }

    public Form text(String t) { for (String l : wrap(t, cw)) { put(new Label(() -> l), cw, 1); } return this; }
    public Form centered(String t) { for (String l : wrap(t, cw)) { put(new Label(() -> l), cw, 1).center = true; } return this; }
    public Label live(Supplier<String> t) { return put(new Label(t), cw, 1); }
    public Gauge gauge(DoubleSupplier v) { return put(new Gauge(v), cw, 1); }
    public Form line() { return line(""); }
    public Form line(String t) { put(new Line(t), cw, 1); return this; }
    public Form gap() { row++; return this; }

    public Input input(String label, String history, String value) {
        if (!label.isEmpty()) text(label);
        Input i = put(new Input(history, value), cw, 1);
        i.completer = fileCompleter;
        inputs.add(i);
        return i;
    }

    public Input password(String label) { Input i = input(label, null, ""); i.password = true; return i; }

    /** Label and entry on the same row. */
    public Input field(String label, String value, int lw) {
        Widget l = new Label(() -> label);
        d.add(l, x0, row, lw);
        Input i = d.add(new Input(null, value), x0 + lw, row, cw - lw);
        inputs.add(i);
        row++;
        return i;
    }

    public Check check(String label, boolean on) { return put(new Check(label, on), 0, 1); }
    /** Checkbox bound to a configuration flag; stored when the dialog is accepted. */
    public Check option(String label, String key, boolean def) {
        Check c = check(label, Config.flag(key, def));
        onOk.add(() -> Config.set(key, c.on));
        return c;
    }
    public final List<Runnable> onOk = new ArrayList<>();

    public Radio radio(int sel, String... items) { return put(new Radio(sel, items), 0, items.length); }
    public ListBox list(List<String> items, int sel, int h) { return put(new ListBox(items, sel), cw - 1, h); }

    public Form columns() { split = true; splitRow = row; maxRow = row; col = 0; cw = (d.w - 8) / 2; return this; }
    public Form nextColumn() { maxRow = Math.max(maxRow, row); row = splitRow; x0 = 5 + cw; return this; }
    public Form endColumns() { row = Math.max(maxRow, row); split = false; x0 = 3; cw = d.w - 6; return this; }

    /** Adds the closing button row; the first button is the default and buttons report their index. */
    public Form buttons(String... labels) {
        if (split) endColumns();
        line();
        List<Button> bs = new ArrayList<>();
        for (int i = 0; i < labels.length; i++) {
            Button b = new Button(labels[i]);
            if (i == 0) b.setDefault();
            int r = i;
            b.action = () -> d.close(r);
            bs.add(b);
        }
        int i = 0;
        while (i < bs.size()) {
            int j = i, len = 0;
            while (j < bs.size() && len + bs.get(j).w + 1 <= d.w - 4) len += bs.get(j++).w + 1;
            if (j == i) j++;
            int x = Math.max(2, (d.w - len + 1) / 2);
            for (int k = i; k < j; k++) { d.add(bs.get(k), x, row, 0); x += bs.get(k).w + 1; }
            row++;
            i = j;
        }
        return this;
    }

    public Dialog done() { d.h = row + 1; return d; }

    public int run() {
        done();
        int r = d.run();
        if (r == 0) {
            for (Input i : inputs) if (i.history != null) Config.addHistory(i.history, i.get());
            onOk.forEach(Runnable::run);
        }
        return r;
    }

    public boolean ok() { return run() == 0; }

    public static List<String> wrap(String t, int w) {
        List<String> r = new ArrayList<>();
        for (String p : t.split("\n", -1)) {
            StringBuilder l = new StringBuilder();
            for (String word : p.split(" ", -1)) {
                while (Screen.width(word) > w) {
                    if (!l.isEmpty()) { r.add(l.toString()); l.setLength(0); }
                    String c = Screen.cut(word, w);
                    if (c.isEmpty()) break;
                    r.add(c); word = word.substring(c.length());
                }
                if (!l.isEmpty() && Screen.width(l.toString()) + 1 + Screen.width(word) > w) { r.add(l.toString()); l.setLength(0); }
                else if (!l.isEmpty()) l.append(' ');
                l.append(word);
            }
            r.add(l.toString());
        }
        return r;
    }
}
