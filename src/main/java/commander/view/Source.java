package commander.view;

import commander.vfs.*;
import java.io.*;
import java.nio.file.*;

/** Random access to file contents with a small page cache. */
public abstract class Source implements Closeable {
    public abstract long size();
    /** Unsigned byte at the offset, or -1 outside the data. */
    public abstract int at(long off);
    /** Picks up growth or truncation; returns true if the data changed. */
    public boolean refresh() { return false; }
    public void write(long off, byte b) throws IOException { throw new IOException("Read-only"); }
    @Override public void close() { }

    public static Source open(VPath p) throws IOException { return new FileSource(VfsManager.localCopy(p), p.isLocal()); }
    public static Source of(byte[] b) {
        return new Source() {
            @Override public long size() { return b.length; }
            @Override public int at(long o) { return o < 0 || o >= b.length ? -1 : b[(int) o] & 255; }
        };
    }

    private static final class FileSource extends Source {
        private static final int PAGE = 1 << 16, PAGES = 16;
        private final Path path;
        private final RandomAccessFile f;
        private final boolean writable;
        private long size;
        private final byte[][] data = new byte[PAGES][];
        private final long[] no = new long[PAGES];
        private final int[] len = new int[PAGES];

        FileSource(Path p, boolean writable) throws IOException {
            path = p; this.writable = writable;
            if (Files.isDirectory(p)) throw new IOException("Is a directory: " + p);
            f = new RandomAccessFile(p.toFile(), "r");
            size = f.length();
            java.util.Arrays.fill(no, -1);
        }

        @Override public long size() { return size; }

        @Override public int at(long o) {
            if (o < 0 || o >= size) return -1;
            long n = o / PAGE;
            int s = (int) (n % PAGES);
            if (no[s] != n) {
                try {
                    if (data[s] == null) data[s] = new byte[PAGE];
                    f.seek(n * PAGE);
                    int got = 0, r;
                    while (got < PAGE && (r = f.read(data[s], got, PAGE - got)) > 0) got += r;
                    len[s] = got; no[s] = n;
                } catch (IOException e) { return -1; }
            }
            int i = (int) (o % PAGE);
            return i < len[s] ? data[s][i] & 255 : -1;
        }

        @Override public boolean refresh() {
            try { long n = f.length(); if (n == size) return false; size = n; java.util.Arrays.fill(no, -1); return true; } catch (IOException e) { return false; }
        }

        @Override public void write(long off, byte b) throws IOException {
            if (!writable) throw new IOException("Only local files can be changed in the hex editor");
            try (RandomAccessFile w = new RandomAccessFile(path.toFile(), "rw")) { w.seek(off); w.write(b); }
            java.util.Arrays.fill(no, -1);
        }

        @Override public void close() { try { f.close(); } catch (IOException ignored) { } }
    }
}
