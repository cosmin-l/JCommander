package commander.vfs;

import java.io.*;
import java.nio.file.*;
import java.util.List;

/** A location inside some file system. */
public record VPath(Vfs fs, String path) {
    public static VPath local(Path p) { return new VPath(LocalFs.I, LocalFs.from(p)); }
    public static VPath local(String p) { return local(Path.of(p)); }

    public String name() {
        String p = path.endsWith("/") ? path.substring(0, path.length() - 1) : path;
        return p.substring(p.lastIndexOf('/') + 1);
    }

    /** Parent directory; leaving the root of an archive leads to the directory that holds it. */
    public VPath parent() {
        String p = fs.parent(path);
        if (p != null) return new VPath(fs, p);
        VPath o = fs.origin();
        return o == null ? null : o.parent();
    }

    public VPath child(String name) { return new VPath(fs, fs.child(path, name)); }
    public boolean isLocal() { return fs.isLocal(); }
    public Path nio() { return LocalFs.to(path); }
    public File file() { return nio().toFile(); }
    public Entry stat(boolean follow) throws IOException { return fs.stat(path, follow); }
    public List<Entry> list() throws IOException { return fs.list(path); }
    public InputStream read() throws IOException { return fs.read(path, 0); }
    public OutputStream write() throws IOException { return fs.write(path, false); }

    public boolean exists() { try { stat(false); return true; } catch (IOException e) { return false; } }
    public boolean isDir() { try { return stat(true).isDir(); } catch (IOException e) { return false; } }

    public boolean startsWith(VPath o) {
        if (fs != o.fs) return false;
        String a = path, b = o.path.endsWith("/") ? o.path : o.path + "/";
        if (fs.isLocal() && commander.Config.WINDOWS) { a = a.toLowerCase(); b = b.toLowerCase(); }
        return (a + "/").startsWith(b);
    }

    public boolean same(VPath o) { return o != null && startsWith(o) && o.startsWith(this); }
    @Override public String toString() { return fs.display(path); }
}
