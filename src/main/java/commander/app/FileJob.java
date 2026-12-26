package commander.app;

import commander.Config;
import commander.tui.*;
import commander.vfs.*;
import java.io.*;
import java.nio.file.*;
import java.util.*;

/** Copy, move or delete in a worker thread with progress, conflict questions and background support. */
public final class FileJob implements Runnable {
    public enum Kind { COPY, MOVE, DELETE }
    static final class Abort extends RuntimeException { Abort() { super(null, null, false, false); } }
    static final class Skip extends RuntimeException { Skip() { super(null, null, false, false); } }
    private enum Policy { ASK, ALL, OLDER, SMALLER, SIZE, NONE }

    public static final List<FileJob> jobs = Collections.synchronizedList(new ArrayList<>());

    public final Kind kind;
    private final List<VPath> sources;
    /** Target directory and name mask. */
    private VPath destDir;
    private String srcMask = "*", destMask = "*";
    private boolean shellMask = true;
    public boolean preserve = true, follow, dive, stable;
    public Runnable onDone;

    volatile String from = "", to = "";
    volatile long fileDone, fileSize, totalDone, totalBytes;
    volatile int count, countTotal;
    volatile boolean paused, aborted, skip, finished, background, waiting;
    private volatile long started;
    private Policy policy = Policy.ASK;
    private boolean skipAll, deleteAll, deleteNone;
    private final Map<Long, VPath> hardlinks = new HashMap<>();
    private Dialog dialog;

    public FileJob(Kind kind, List<VPath> sources) { this.kind = kind; this.sources = sources; }

    public void target(VPath dir, String srcMask, boolean shell, String destMask) { destDir = dir; this.srcMask = srcMask; shellMask = shell; this.destMask = destMask; }

    public String title() { return switch (kind) { case COPY -> "Copy"; case MOVE -> "Move"; case DELETE -> "Delete"; }; }
    public String state() { return finished ? "Done" : waiting ? "Waiting" : paused ? "Stopped" : "Running"; }
    public String summary() { return title() + " " + from; }

    // ---- UI side ----

    public void start(boolean inBackground) {
        started = System.currentTimeMillis();
        jobs.add(this);
        Thread t = new Thread(this, "file-job");
        t.setDaemon(true);
        background = inBackground;
        t.start();
        if (inBackground) return;
        // very short operations finish without flashing a window
        long end = System.currentTimeMillis() + 150;
        while (!finished && !waiting && System.currentTimeMillis() < end) try { Thread.sleep(5); } catch (InterruptedException e) { break; }
        if (!finished) show();
    }

    public void show() {
        Form f = new Form(title(), 68);
        if (kind == Kind.DELETE) {
            f.live(() -> "Deleting: " + from);
            f.live(() -> "Files processed: " + count + (countTotal > 0 ? " / " + countTotal : ""));
        } else {
            f.live(() -> "Source: " + from);
            f.live(() -> "Target: " + to);
            f.gauge(() -> fileSize <= 0 ? -1 : (double) fileDone / fileSize);
            f.live(() -> "File:  " + Fmt.size(fileDone) + " / " + Fmt.size(fileSize) + "   " + rate());
            f.line("Total");
            f.gauge(() -> totalBytes <= 0 ? -1 : (double) totalDone / totalBytes);
            f.live(() -> "Bytes: " + Fmt.size(totalDone) + (totalBytes > 0 ? " / " + Fmt.size(totalBytes) : "") + "   " + eta());
            f.live(() -> "Files processed: " + count + (countTotal > 0 ? " / " + countTotal : ""));
        }
        f.buttons("&Skip", "S&uspend", "&Background", "&Abort");
        dialog = f.done();
        List<Widgets.Button> b = new ArrayList<>();
        for (Widgets.Widget w : dialog.items) if (w instanceof Widgets.Button x) b.add(x);
        b.get(0).action = () -> skip = true;
        b.get(1).action = () -> { paused = !paused; b.get(1).label = paused ? "Con&tinue" : "S&uspend"; b.get(1).w = 11; };
        b.get(2).action = () -> { background = true; dialog.close(2); };
        b.get(3).action = () -> askAbort();
        dialog.keys = k -> { if (k.is("esc") || k.is("f10") || k.is("ctrl-c")) { askAbort(); return true; } return false; };
        dialog.ticker = () -> { if (finished) dialog.close(0); return true; };
        background = false;
        dialog.run();
        dialog = null;
    }

    private void askAbort() {
        boolean was = paused;
        paused = true;
        if (Msg.query(title(), "Abort this operation?", true, "&Yes", "&No") == 0) { aborted = true; paused = false; } else paused = was;
    }

    public void abort() { aborted = true; paused = false; }

    private String rate() {
        long ms = Math.max(1, System.currentTimeMillis() - started);
        return Fmt.size(totalDone * 1000 / ms) + "/s";
    }

    private String eta() {
        if (totalBytes <= 0 || totalDone <= 0) return "";
        long s = (System.currentTimeMillis() - started) * (totalBytes - totalDone) / totalDone / 1000;
        return String.format("ETA %d:%02d:%02d", s / 3600, s / 60 % 60, s % 60);
    }

    // ---- worker side ----

    private void check() {
        while (paused && !aborted) try { Thread.sleep(50); } catch (InterruptedException e) { throw new Abort(); }
        if (aborted) throw new Abort();
    }

    private void checkSkip() { check(); if (skip) { skip = false; throw new Skip(); } }

    private int ask(String title, String text, String... buttons) {
        waiting = true;
        try { return Ui.call(() -> Msg.query(title, text, true, buttons)); } finally { waiting = false; }
    }

    interface Step { void run() throws IOException; }

    /** Runs one step; on failure asks to skip, retry or abort. Returns false if skipped. */
    private boolean attempt(String what, Step s) {
        while (true) {
            check();
            try { s.run(); return true; }
            catch (IOException | UnsupportedOperationException e) {
                if (skipAll) return false;
                switch (ask("Error", what + "\n" + reason(e), "&Skip", "Skip a&ll", "&Retry", "&Abort")) {
                    case 0 -> { return false; }
                    case 1 -> { skipAll = true; return false; }
                    case 2 -> { }
                    default -> throw new Abort();
                }
            }
        }
    }

    public static String reason(Exception e) {
        if (e instanceof AccessDeniedException) return "Access denied: " + e.getMessage();
        if (e instanceof NoSuchFileException || e instanceof FileNotFoundException && !String.valueOf(e.getMessage()).contains("(")) return "No such file or directory: " + e.getMessage();
        if (e instanceof DirectoryNotEmptyException) return "Directory not empty: " + e.getMessage();
        if (e instanceof FileSystemException f && f.getReason() != null) return f.getReason();
        return e.getMessage() == null ? e.toString() : e.getMessage();
    }

    @Override public void run() {
        try {
            if (Config.flag("compute_totals", true)) for (VPath p : sources) try { scan(p, 0); } catch (IOException ignored) { }
            for (VPath p : sources) {
                check();
                from = p.toString();
                if (kind == Kind.DELETE) { attempt("Cannot delete " + p, () -> delete(p, p.stat(false), true)); continue; }
                String n = Mask.rename(p.name(), srcMask, shellMask, destMask);
                if (n == null || n.isEmpty()) continue;
                VPath d = destDir.child(n);
                attempt("Cannot " + title().toLowerCase() + " " + p, () -> { if (kind == Kind.COPY) copy(p, d, true); else move(p, d); });
            }
        } catch (Abort e) { aborted = true; }
        catch (RuntimeException e) { Ui.post(() -> Msg.error(title() + ": " + e)); }
        finally {
            Set<Vfs> fs = new LinkedHashSet<>();
            for (VPath p : sources) fs.add(p.fs());
            if (destDir != null) fs.add(destDir.fs());
            for (Vfs f : fs) try { from = "Updating archive"; VfsManager.flush(f); }
            catch (IOException | RuntimeException e) { Ui.post(() -> Msg.error("Cannot update the archive: " + e.getMessage())); }
            finished = true;
            jobs.remove(this);
            Ui.post(() -> { if (onDone != null) onDone.run(); });
        }
    }

    private void scan(VPath p, int depth) throws IOException {
        check();
        Entry e = p.stat(follow);
        scan(p, e, depth);
    }

    private void scan(VPath p, Entry e, int depth) throws IOException {
        check();
        if (e.isRealDir() && depth < 200) {
            from = p.toString();
            for (Entry c : p.list()) try { scan(p.child(c.name), c, depth + 1); } catch (IOException ignored) { }
            countTotal++;
        } else { countTotal++; if (e.isRegular()) totalBytes += e.size; }
    }

    private void copy(VPath s, VPath d, boolean top) throws IOException {
        check();
        from = s.toString(); to = d.toString();
        Entry e = s.stat(follow);
        if (e.isRealDir()) { copyDir(s, d, e); return; }
        if (s.same(d)) throw new IOException("Source and target are the same file");
        if (e.isLink()) {
            if (!prepareTarget(e, d, false)) return;
            String t = e.link;
            if (stable && s.isLocal() && t != null && !Path.of(t).isAbsolute()) {
                Path abs = s.nio().getParent().resolve(t).normalize();
                try { t = d.isLocal() ? d.nio().getParent().relativize(abs).toString() : abs.toString(); } catch (IllegalArgumentException x) { t = abs.toString(); }
            }
            d.fs().symlink(d.path(), t);
            copied = true;
            count++;
            return;
        }
        if (!e.isRegular()) {
            if (!s.isLocal() || !d.isLocal()) throw new IOException("Special files can only be copied between local directories: " + s);
            if (!prepareTarget(e, d, false)) return;
            if (d.exists()) d.fs().delete(d.path(), false);
            d.fs().special(d.path(), s.path());
            copied = true;
            count++;
            return;
        }
        if (preserve && e.nlink > 1 && e.ino != 0 && !follow && s.isLocal() && d.isLocal()) {
            VPath first = hardlinks.get(e.ino);
            if (first != null && first.exists() && !d.exists()) { d.fs().hardlink(d.path(), first.path()); copied = true; count++; return; }
            hardlinks.put(e.ino, d);
        }
        copyFile(s, d, e);
    }

    private void copyDir(VPath s, VPath d, Entry e) throws IOException {
        if (d.startsWith(s)) throw new IOException("Cannot copy a directory into itself: " + s);
        boolean existed = d.isDir();
        if (!existed) {
            if (d.exists()) throw new IOException("A file with this name already exists: " + d);
            d.fs().mkdir(d.path());
        }
        for (Entry c : s.list()) {
            VPath cs = s.child(c.name);
            attempt("Cannot copy " + cs, () -> copy(cs, d.child(c.name), false));
        }
        if (preserve && !existed) attributes(e, d);
        count++;
    }

    private void attributes(Entry e, VPath d) {
        try { if (!Config.WINDOWS || !d.isLocal()) d.fs().chmod(d.path(), e.mode & 07777); } catch (IOException | RuntimeException ignored) { }
        if (e.uid >= 0 && d.isLocal() && "root".equals(System.getProperty("user.name"))) try { d.fs().chown(d.path(), e.owner, e.group); } catch (IOException | RuntimeException ignored) { }
        try { if (e.mtime != 0) d.fs().setTimes(d.path(), e.mtime, e.atime); } catch (IOException | RuntimeException ignored) { }
    }

    private long resumeAt;

    /** Resolves a conflict with an existing target. Returns false if the file has to be skipped. */
    private boolean prepareTarget(Entry e, VPath d, boolean mayAppend) throws IOException {
        resumeAt = 0;
        Entry t;
        try { t = d.stat(false); } catch (FileNotFoundException x) { return true; }
        if (t.isRealDir()) throw new IOException("Cannot overwrite directory " + d);
        Policy p = policy;
        if (skipEmpty && e.size == 0 && t.size > 0) return skipped(e);
        if (!Config.flag("confirm_overwrite", true) && p == Policy.ASK) p = Policy.ALL;
        if (p == Policy.ASK) {
            waiting = true;
            int[] r = {-1};
            Policy[] all = {null};
            try {
                Ui.call(() -> { overwriteDialog(e, t, d, mayAppend, r, all); return null; });
            } finally { waiting = false; }
            if (r[0] < 0) throw new Abort();
            if (skipEmpty && e.size == 0 && t.size > 0) { if (all[0] != null) policy = all[0]; return skipped(e); }
            if (all[0] != null) { policy = p = all[0]; }
            else if (r[0] == 1) return skipped(e);
            else if (r[0] == 2 || r[0] == 3) { resumeAt = r[0] == 2 ? -1 : t.size; return true; }
            else p = Policy.ALL;
        }
        boolean go = switch (p) {
            case ALL, ASK -> true;
            case NONE -> false;
            case OLDER -> e.mtime > t.mtime;
            case SMALLER -> t.size < e.size;
            case SIZE -> e.size != t.size;
        };
        if (!go) return skipped(e);
        if (t.isLink() || e.isLink()) d.fs().delete(d.path(), false);
        return true;
    }

    private boolean skipped(Entry e) { count++; totalDone += e.size; return false; }

    private boolean skipEmpty;

    private void overwriteDialog(Entry s, Entry t, VPath d, boolean append, int[] r, Policy[] all) {
        Form f = new Form("File exists", 66).error();
        f.text(Screen.fit(d.toString(), 58));
        f.text("New:      " + Fmt.pad(Fmt.commas(s.size), 16) + "  " + Fmt.date(s.mtime));
        f.text("Existing: " + Fmt.pad(Fmt.commas(t.size), 16) + "  " + Fmt.date(t.mtime));
        f.line();
        Widgets.Check z = f.check("Never replace a &file by an empty one", skipEmpty);
        f.text("Overwrite this file?");
        List<String> l = new ArrayList<>(List.of("&Yes", "&No", "A&ppend"));
        if (append && t.size < s.size && t.size > 0) l.add("&Resume");
        int n1 = l.size();
        l.addAll(List.of("&All", "&Older", "Non&e", "S&maller", "&Size differs", "A&bort"));
        f.buttons(l.toArray(new String[0]));
        for (Widgets.Widget w : f.d.items) if (w instanceof Widgets.Button) { f.d.focus = w; break; }
        int k = f.done().run();
        skipEmpty = z.on;
        if (k < 0 || k == l.size() - 1) return;
        r[0] = k;
        if (k >= n1) all[0] = new Policy[]{Policy.ALL, Policy.OLDER, Policy.NONE, Policy.SMALLER, Policy.SIZE}[k - n1];
    }

    private void copyFile(VPath s, VPath d, Entry e) throws IOException {
        fileDone = 0; fileSize = e.size;
        if (!prepareTarget(e, d, true)) return;
        long at = resumeAt;
        boolean append = at != 0, created = !append;
        long base = totalDone;
        if (at > 0) { fileDone = at; totalDone += at; }
        boolean ok = false;
        if (d.isLocal() && e.size > 1 << 20 && Config.flag("check_space", true)) {
            long[] free = d.fs().space(d.parent() == null ? d.path() : d.parent().path());
            long have = d.exists() ? d.stat(true).size : 0;
            if (free != null && free[1] > 0 && free[0] + have < e.size - Math.max(0, at)) throw new IOException("Not enough free space: " + Fmt.size(e.size) + " needed, " + Fmt.size(free[0]) + " available");
        }
        // with safe overwriting the old file stays until the new one is complete
        VPath safe = created && d.isLocal() && Config.flag("safe_overwrite", false) && d.exists() ? VPath.local(Files.createTempFile(d.nio().toRealPath().getParent(), ".cmdr", ".new")) : null;
        VPath w = safe != null ? safe : d;
        try (InputStream in = s.fs().read(s.path(), Math.max(0, at)); OutputStream out = w.fs().write(w.path(), append)) {
            byte[] b = new byte[1 << 18];
            for (int n; (n = in.read(b)) >= 0; ) {
                checkSkip();
                out.write(b, 0, n);
                fileDone += n; totalDone += n;
            }
            ok = true;
        } catch (Skip x) { totalDone = base + e.size; }
        finally {
            if (!ok && created && (aborted || !Config.flag("keep_partial", false))) {
                boolean keep = safe == null && aborted && fileDone > 0 && ask("Incomplete file", "Only a part of the file was written:\n" + d + "\nKeep it?", "&Delete", "&Keep") == 1;
                if (!keep) try { w.fs().delete(w.path(), false); } catch (IOException ignored) { }
            } else if (!ok && safe != null) try { Files.deleteIfExists(safe.nio()); } catch (IOException ignored) { }
        }
        if (!ok) { count++; return; }
        if (safe != null) {
            Path t = d.nio().toRealPath();
            try { Files.setPosixFilePermissions(safe.nio(), Files.getPosixFilePermissions(t)); } catch (UnsupportedOperationException | IOException ignored) { }
            Files.move(safe.nio(), t, StandardCopyOption.REPLACE_EXISTING);
        }
        copied = true;
        if (preserve) attributes(e, d);
        count++;
    }

    /** Set once a file was completely copied; a move deletes its source only then. */
    private boolean copied;

    private void move(VPath s, VPath d) throws IOException {
        check();
        from = s.toString(); to = d.toString();
        Entry e = s.stat(false);
        boolean same = s.same(d);
        if (same && s.name().equals(d.name())) throw new IOException("Source and target are the same file");
        if (e.isRealDir() && !same && d.startsWith(s)) throw new IOException("Cannot move a directory into itself: " + s);
        if (s.fs() == d.fs()) {
            boolean mergeDir = e.isRealDir() && !same && d.isDir();
            if (!mergeDir) {
                if (!same) { if (!prepareTarget(e, d, false)) return; if (resumeAt == 0 && !e.isLink() && d.exists() && !d.fs().isLocal()) d.fs().delete(d.path(), false); }
                if (resumeAt == 0) try { s.fs().rename(s.path(), d.path()); count++; totalDone += e.size; return; }
                catch (LocalFs.CrossDevice x) { if (!e.isRealDir() && d.exists() && !same) d.fs().delete(d.path(), false); }
            }
        }
        if (e.isRealDir()) {
            boolean existed = d.isDir();
            if (!existed) d.fs().mkdir(d.path());
            boolean[] all = {true};
            for (Entry c : s.list()) {
                VPath cs = s.child(c.name);
                if (!attempt("Cannot move " + cs, () -> move(cs, d.child(c.name)))) all[0] = false;
            }
            if (preserve && !existed) attributes(e, d);
            if (all[0] && s.list().isEmpty()) s.fs().delete(s.path(), true);
            count++;
            return;
        }
        copied = false;
        long had = resumeAt;
        if (had != 0) appendTo(s, d, e, had); else copy(s, d, true);
        if (copied) s.fs().delete(s.path(), false);          // only after a complete copy
    }

    private void appendTo(VPath s, VPath d, Entry e, long at) throws IOException {
        fileDone = Math.max(0, at); fileSize = e.size;
        try (InputStream in = s.fs().read(s.path(), Math.max(0, at)); OutputStream out = d.fs().write(d.path(), true)) {
            byte[] b = new byte[1 << 18];
            for (int n; (n = in.read(b)) >= 0; ) { check(); out.write(b, 0, n); fileDone += n; totalDone += n; }
        }
        copied = true;
        count++;
    }

    private void delete(VPath p, Entry e, boolean top) throws IOException {
        check();
        from = p.toString();
        if (e.isRealDir()) {
            List<Entry> l = p.list();
            if (!l.isEmpty() && top && Config.flag("confirm_recursive_delete", true) && !deleteAll) {
                if (deleteNone) return;
                switch (ask("Delete", "Directory not empty. Delete it recursively?\n" + p, "&Yes", "&No", "&All", "Non&e", "A&bort")) {
                    case 0 -> { }
                    case 1 -> { return; }
                    case 2 -> deleteAll = true;
                    case 3 -> { deleteNone = true; return; }
                    default -> throw new Abort();
                }
            }
            for (Entry c : l) { VPath cp = p.child(c.name); attempt("Cannot delete " + cp, () -> delete(cp, c, false)); }
            if (p.list().isEmpty()) p.fs().delete(p.path(), true);
        } else p.fs().delete(p.path(), false);
        count++;
    }
}
