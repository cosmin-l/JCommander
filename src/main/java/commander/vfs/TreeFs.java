package commander.vfs;

import java.io.*;
import java.util.*;

/** File system backed by an in-memory directory tree, the base of all archive types. */
public abstract class TreeFs extends Vfs {
    protected interface Opener { InputStream open() throws IOException; }

    protected static final class Node {
        Entry e;
        Map<String, Node> kids;
        Opener src;
        File temp;
        Node(Entry e) { this.e = e; if (e.isRealDir()) kids = new LinkedHashMap<>(); }
    }

    protected final VPath origin;
    private final String scheme;
    protected Node root = new Node(Entry.dir("/"));
    protected boolean dirty;

    protected TreeFs(VPath origin, String scheme) { this.origin = origin; this.scheme = scheme; }

    @Override public VPath origin() { return origin; }
    @Override public String display(String p) { return origin + "/" + scheme + "://" + p.substring(1); }

    /** Adds an entry given its path inside the archive, creating missing parents. */
    protected Node add(String path, Entry e, Opener src) {
        path = path.replace('\\', '/');
        Node n = root;
        String[] parts = path.split("/");
        List<String> clean = new ArrayList<>();
        for (String p : parts) { if (p.isEmpty() || p.equals(".")) continue; if (p.equals("..")) continue; clean.add(p); }
        if (clean.isEmpty()) return root;
        for (int i = 0; i < clean.size() - 1; i++) {
            Node k = n.kids.get(clean.get(i));
            if (k == null || k.kids == null) { Entry d = Entry.dir(clean.get(i)); d.mtime = e.mtime; n.kids.put(clean.get(i), k = new Node(d)); }
            n = k;
        }
        e.name = clean.get(clean.size() - 1);
        Node old = n.kids.get(e.name), x = new Node(e);
        if (old != null && old.kids != null && x.kids != null) { old.e = e; return old; }
        x.src = src;
        n.kids.put(e.name, x);
        return x;
    }

    protected Node find(String path) {
        Node n = root;
        for (String p : path.split("/")) if (!p.isEmpty()) { if (n.kids == null || (n = n.kids.get(p)) == null) return null; }
        return n;
    }

    /** Follows symbolic links that stay inside the archive. */
    private Node resolve(String path, int depth) {
        Node n = root;
        String at = "";
        for (String p : path.split("/")) {
            if (p.isEmpty() || p.equals(".")) continue;
            if (p.equals("..")) { at = at.isEmpty() ? "" : at.substring(0, at.lastIndexOf('/')); n = find(at + "/"); continue; }
            if (n == null || n.kids == null) return null;
            n = n.kids.get(p);
            if (n == null) return null;
            if (n.e.isLink() && n.e.link != null) {
                if (depth > 20) return null;
                String t = n.e.link.startsWith("/") ? n.e.link : at + "/" + n.e.link;
                n = resolve(t, depth + 1);
                if (n == null) return null;
            }
            at += "/" + p;
        }
        return n;
    }

    private Node need(String path) throws IOException { Node n = find(path); if (n == null) n = resolve(path, 0); if (n == null) throw new FileNotFoundException(display(path)); return n; }

    @Override public List<Entry> list(String path) throws IOException {
        Node n = need(path);
        if (n.kids == null) n = resolve(path, 0);
        if (n == null || n.kids == null) throw new IOException("Not a directory: " + display(path));
        List<Entry> r = new ArrayList<>();
        for (Node k : n.kids.values()) {
            if (k.e.isLink()) { Node t = resolve(path + "/" + k.e.name, 0); k.e.linkToDir = t != null && t.kids != null; k.e.broken = t == null; }
            r.add(k.e);
        }
        return r;
    }

    @Override public Entry stat(String path, boolean follow) throws IOException {
        Node n = need(path);
        if (follow && n.e.isLink()) { n = resolve(path, 0); if (n == null) throw new FileNotFoundException(display(path)); }
        return n.e;
    }

    @Override public InputStream read(String path, long offset) throws IOException {
        Node n = need(path);
        if (n.e.isLink()) n = resolve(path, 0);
        if (n == null) throw new FileNotFoundException(display(path));
        if (n.kids != null) throw new IOException("Is a directory: " + display(path));
        InputStream in = open(n);
        in.skipNBytes(offset);
        return in;
    }

    protected InputStream open(Node n) throws IOException {
        if (n.temp != null) return new FileInputStream(n.temp);
        return n.src == null ? InputStream.nullInputStream() : n.src.open();
    }

    protected void writable() throws IOException { throw new IOException("This archive type is read-only"); }

    private Node parentNode(String path) throws IOException {
        Node n = find(parentOf(path));
        if (n == null || n.kids == null) throw new FileNotFoundException(display(parentOf(path)));
        return n;
    }

    private static String last(String p) { return p.substring(p.lastIndexOf('/') + 1); }

    @Override public OutputStream write(String path, boolean append) throws IOException {
        writable();
        Node dir = parentNode(path);
        Node old = dir.kids.get(last(path));
        File t = File.createTempFile("cmdr", null);
        t.deleteOnExit();
        if (append && old != null) try (InputStream in = open(old); OutputStream o = new FileOutputStream(t)) { in.transferTo(o); }
        return new FilterOutputStream(new FileOutputStream(t, append)) {
            boolean done;
            @Override public void write(byte[] b, int o, int n) throws IOException { out.write(b, o, n); }
            @Override public void close() throws IOException {
                if (done) return;
                done = true;
                super.close();
                Entry e = new Entry(last(path));
                if (old != null && old.e.isRegular()) e.mode = old.e.mode;
                e.size = t.length();
                e.mtime = System.currentTimeMillis();
                Node n = new Node(e);
                n.temp = t;
                dir.kids.put(e.name, n);
                dirty = true;
            }
        };
    }

    @Override public void mkdir(String path) throws IOException {
        writable();
        Node p = parentNode(path);
        if (p.kids.containsKey(last(path))) throw new IOException("Already exists: " + display(path));
        Entry e = Entry.dir(last(path));
        e.mtime = System.currentTimeMillis();
        p.kids.put(e.name, new Node(e));
        dirty = true;
    }

    @Override public void delete(String path, boolean dir) throws IOException {
        writable();
        Node n = find(path);
        if (n == null) throw new FileNotFoundException(display(path));
        if (n.kids != null && !n.kids.isEmpty()) throw new IOException("Directory not empty: " + display(path));
        parentNode(path).kids.remove(last(path));
        dirty = true;
    }

    @Override public void rename(String a, String b) throws IOException {
        writable();
        Node n = find(a);
        if (n == null) throw new FileNotFoundException(display(a));
        Node to = parentNode(b);
        parentNode(a).kids.remove(last(a));
        n.e.name = last(b);
        to.kids.put(n.e.name, n);
        dirty = true;
    }

    @Override public void setTimes(String p, long m, long a) throws IOException { writable(); need(p).e.mtime = m; dirty = true; }
    @Override public void chmod(String p, int m) throws IOException { writable(); Entry e = need(p).e; e.mode = e.mode & Entry.S_IFMT | m & 07777; dirty = true; }
    @Override public void symlink(String p, String t) throws IOException {
        writable();
        Entry e = new Entry(last(p));
        e.mode = Entry.S_IFLNK | 0777; e.link = t; e.mtime = System.currentTimeMillis();
        parentNode(p).kids.put(e.name, new Node(e));
        dirty = true;
    }
}
