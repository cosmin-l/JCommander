package commander.tui;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.util.*;
import java.util.concurrent.*;

/** The single-threaded UI: view stack, modal dialogs and the event loop. */
public final class Ui {
    private Ui() {}
    public static Term term;
    public static Screen scr = new Screen(80, 24);
    /** Open full-screen views; the last one is active. */
    public static final List<View> views = new ArrayList<>();
    static final List<Dialog> dialogs = new ArrayList<>();
    private static final ConcurrentLinkedQueue<Runnable> tasks = new ConcurrentLinkedQueue<>();
    private static KeyDecoder decoder;
    private static boolean dirty = true;
    public static Thread thread = Thread.currentThread();
    /** Keys injected by tests or macros. */
    public static final Deque<Key> inject = new ArrayDeque<>();
    private static long lastTick;
    private static int starved;

    public static void init(Term t, int escTimeout) {
        term = t;
        thread = Thread.currentThread();
        decoder = new KeyDecoder(t::read);
        decoder.escTimeout = escTimeout;
        t.enter();
        scr.resize(t.width(), t.height());
    }

    public static void escTimeout(int ms) { if (decoder != null) decoder.escTimeout = ms; }
    public static View active() { return views.isEmpty() ? null : views.get(views.size() - 1); }

    public static void open(View v) { views.remove(v); views.add(v); invalidate(); }
    public static void invalidate() { dirty = true; }

    /** Forces a complete repaint. */
    public static void repaint() { scr.invalidate(); if (term != null) term.write("\033[0m\033[2J"); dirty = true; }

    public static String keyLabel(String action) { View v = active(); return v == null ? "" : Keymap.label(v.context(), action); }

    public static void draw() {
        scr.cursor(-1, -1);
        View v = active();
        if (v != null) v.draw(scr);
        for (int i = 0; i < dialogs.size(); i++) dialogs.get(i).draw(scr);
        if (term != null) term.write(scr.flush());
    }

    /** Forgets all views, dialogs and pending work; used by tests. */
    public static void reset() { views.clear(); dialogs.clear(); tasks.clear(); inject.clear(); starved = 0; }

    public static void post(Runnable r) { tasks.add(r); }

    /** Runs code on the UI thread and waits for the result; used by background workers to ask questions. */
    public static <T> T call(Callable<T> c) {
        try {
            if (Thread.currentThread() == thread) return c.call();
            FutureTask<T> f = new FutureTask<>(c);
            tasks.add(f);
            return f.get();
        } catch (ExecutionException e) { throw new RuntimeException(e.getCause()); }
        catch (InterruptedException e) { throw new CancellationException(); }
        catch (Exception e) { throw new RuntimeException(e); }
    }

    private static void idle() {
        Runnable r;
        while ((r = tasks.poll()) != null) { r.run(); dirty = true; }
        long now = System.currentTimeMillis();
        if (now - lastTick < 100) return;
        lastTick = now;
        if (term != null && (term.width() != scr.w || term.height() != scr.h)) {
            scr.resize(term.width(), term.height());
            repaint();
        }
        for (Dialog d : new ArrayList<>(dialogs)) if (d.tick()) dirty = true;
        View v = active();
        if (v != null && v.tick()) dirty = true;
    }

    public static Key nextKey() {
        try {
            while (true) {
                Key k = pollKey(100);
                if (k != null) return k;
            }
        } catch (IOException e) { throw new UncheckedIOException(e); }
    }

    /** Processes pending work and returns a key if one arrives in time. */
    public static Key pollKey(int timeout) throws IOException {
        idle();
        if (!inject.isEmpty()) { dirty = true; return inject.poll(); }
        if (decoder == null) {                              // headless: used by tests
            if (dirty) { dirty = false; draw(); }
            if (!tasks.isEmpty()) starved = 0;
            else if (++starved > 1000) { starved = 0; throw new IllegalStateException("No input for dialog: " + (dialogs.isEmpty() ? "none" : dialogs.get(dialogs.size() - 1).describe())); }
            try { Thread.sleep(2); } catch (InterruptedException e) { throw new IOException(e); }
            return null;
        }
        starved = 0;
        Key k = dirty ? decoder.read(1) : null;
        if (k == null && dirty) { dirty = false; draw(); }
        if (k == null) k = decoder.read(timeout);
        if (k != null) {
            dirty = true;
            if (k.is("eof")) throw new IOException("terminal closed");
        }
        return k;
    }

    static int run(Dialog d) {
        dialogs.add(d);
        dirty = true;
        try {
            while (!d.closed) {
                Key k = nextKeyOrClosed(d);
                if (k == null) break;
                if (k.is("ctrl-l")) { repaint(); continue; }
                d.handle(k);
            }
        } finally { dialogs.remove(d); dirty = true; }
        return d.result;
    }

    private static Key nextKeyOrClosed(Dialog d) {
        try {
            while (!d.closed) { Key k = pollKey(50); if (k != null) return k; }
            return null;
        } catch (IOException e) { throw new UncheckedIOException(e); }
    }

    public static void mainLoop() {
        while (!views.isEmpty()) {
            Key k = nextKey();
            View v = active();
            if (v == null) break;
            if (k.is("ctrl-l") && v.context().equals("panel")) { repaint(); continue; }
            try { v.handle(k); }
            catch (UncheckedIOException e) { Msg.error(e.getCause().getMessage() == null ? e.getCause().toString() : e.getCause().getMessage()); }
            catch (RuntimeException | StackOverflowError | OutOfMemoryError e) { Msg.error("Internal error: " + e); }
        }
    }

    /** Leaves full-screen mode while a foreground program owns the terminal. */
    public static void suspended(Runnable r) {
        term.leave(true);
        try { r.run(); } finally { term.enter(); repaint(); }
    }
}
