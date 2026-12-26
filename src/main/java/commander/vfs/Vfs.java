package commander.vfs;

import java.io.*;
import java.util.List;

/** A file system. Paths are absolute and always use '/'. */
public abstract class Vfs {
    public abstract String display(String path);
    public abstract List<Entry> list(String path) throws IOException;
    /** Metadata of one file; throws FileNotFoundException if it does not exist. */
    public abstract Entry stat(String path, boolean follow) throws IOException;
    public abstract InputStream read(String path, long offset) throws IOException;
    public abstract OutputStream write(String path, boolean append) throws IOException;
    public abstract void mkdir(String path) throws IOException;
    /** Removes a file, link or empty directory. */
    public abstract void delete(String path, boolean dir) throws IOException;
    /** Renames within this file system. */
    public abstract void rename(String from, String to) throws IOException;
    public void setTimes(String path, long mtime, long atime) throws IOException { }
    public void chmod(String path, int mode) throws IOException { throw unsupported("chmod"); }
    public void chown(String path, String owner, String group) throws IOException { throw unsupported("chown"); }
    public void symlink(String path, String target) throws IOException { throw unsupported("symbolic links"); }
    public void hardlink(String path, String existing) throws IOException { throw unsupported("hard links"); }
    /** Free and total bytes, or null if unknown. */
    public long[] space(String path) { return null; }
    /** Encoding of the file names, or null if it cannot be chosen. */
    public java.nio.charset.Charset names() { return null; }
    public void names(java.nio.charset.Charset c) throws IOException { throw unsupported("a choice of the file name encoding"); }
    /** Recreates a fifo or device node of the same file system. */
    public void special(String path, String source) throws IOException { throw unsupported("special files"); }
    /** Commits pending changes, used by archives. */
    public void flush() throws IOException { }
    public void close() { }
    public boolean isLocal() { return false; }
    public String root() { return "/"; }
    /** Path of the container that leads into this file system, or null. */
    public VPath origin() { return null; }

    protected static IOException unsupported(String what) { return new IOException("Not supported by this file system: " + what); }

    public static String parentOf(String p) {
        int i = p.lastIndexOf('/', p.length() - 2);
        return i <= 0 ? "/" : p.substring(0, i);
    }

    public String parent(String path) { return path.equals(root()) ? null : parentOf(path); }
    public String child(String path, String name) { return path.endsWith("/") ? path + name : path + "/" + name; }
}
