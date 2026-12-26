package commander.vfs;

import java.io.*;
import java.util.*;

/**
 * Deleted files of an ext2 file system, found by scanning the inode tables of a partition or an image.
 * Names are gone for good, so files are called after their inode. ext3 and ext4 erase the block list when
 * they delete, there only files removed by other means can be found.
 */
public final class UndelFs extends TreeFs {
    private static final int EXTENTS = 0x80000, MAX_FILES = 100_000;
    private final String source;
    private final RandomAccessFile f;
    private final int bs;
    private final long blocks, first;
    private final long[] bitmapAt;
    private final Map<Integer, byte[]> bitmaps = new HashMap<>();
    private final int perGroup;

    public UndelFs(VPath device) throws IOException {
        super(device, "undel");
        source = device.toString();
        f = new RandomAccessFile(device.file(), "r");
        try {
            byte[] sb = at(1024, 1024);
            if (u16(sb, 56) != 0xEF53) throw new IOException("Not an ext2 file system: " + source);
            if (u32(sb, 24) > 6) throw new IOException("Unsupported block size");
            bs = 1024 << (int) u32(sb, 24);
            boolean dyn = u32(sb, 76) > 0, wide = (u32(sb, 96) & 0x80) != 0;
            long inodes = u32(sb, 0), ipg = u32(sb, 40);
            blocks = u32(sb, 4) | (wide ? u32(sb, 0x150) << 32 : 0);
            first = u32(sb, 20);
            perGroup = (int) u32(sb, 32);
            int isize = dyn ? u16(sb, 88) : 128, dsize = wide ? Math.max(32, u16(sb, 254)) : 32;
            if (ipg == 0 || perGroup <= 0 || isize < 128) throw new IOException("Damaged file system");
            int groups = (int) ((blocks - first + perGroup - 1) / perGroup);
            bitmapAt = new long[groups];
            byte[] gd = at((first + 1) * bs, Math.multiplyExact(groups, dsize));
            int found = 0;
            for (int g = 0; g < groups; g++) {
                int o = g * dsize;
                bitmapAt[g] = u32(gd, o) | (dsize >= 64 ? u32(gd, o + 0x20) << 32 : 0);
                long table = u32(gd, o + 8) | (dsize >= 64 ? u32(gd, o + 0x28) << 32 : 0);
                if (table <= 0 || table >= blocks) continue;
                if ((u16(gd, o + 18) & 1) != 0 && (u32(sb, 100) & 0x410) != 0) continue;          // inode table never initialized
                int chunk = (int) Math.max(1, 65536 / isize);
                for (long i = 0; i < ipg && g * ipg + i < inodes; i += chunk) {
                    int n = (int) Math.min(chunk, ipg - i);
                    byte[] t;
                    try { t = at(table * bs + i * isize, n * isize); } catch (EOFException e) { break; }
                    for (int k = 0; k < n; k++) if (found < MAX_FILES && inode(t, k * isize, g * ipg + i + k + 1)) found++;
                }
            }
            if (found == 0) throw new IOException("No recoverable files were found on " + source + "\n(ext3 and ext4 erase the block list of deleted files)");
        } catch (IOException | RuntimeException e) { f.close(); throw e instanceof IOException x ? x : new IOException("Damaged file system: " + e, e); }
    }

    private synchronized byte[] at(long pos, int len) throws IOException { byte[] b = new byte[len]; f.seek(pos); f.readFully(b); return b; }
    private static int u16(byte[] b, int o) { return b[o] & 255 | (b[o + 1] & 255) << 8; }
    private static long u32(byte[] b, int o) { return u16(b, o) | (long) u16(b, o + 2) << 16; }

    private boolean inode(byte[] t, int o, long number) {
        int mode = u16(t, o);
        long deleted = u32(t, o + 20);
        if (deleted == 0 || (mode & Entry.S_IFMT) != Entry.S_IFREG || u16(t, o + 26) != 0) return false;
        long size = u32(t, o + 4) | u32(t, o + 108) << 32;
        if (size <= 0 || size > blocks * bs * 64) return false;
        int count = (int) Math.min(Integer.MAX_VALUE, (size + bs - 1) / bs);
        long[] map;
        try { map = (u32(t, o + 32) & EXTENTS) != 0 ? extents(Arrays.copyOfRange(t, o + 40, o + 100), count) : pointers(t, o + 40, count); }
        catch (IOException | RuntimeException e) { return false; }
        if (map == null) return false;
        int lost = 0, real = 0;
        try { for (long b : map) if (b != 0) { real++; if (used(b)) lost++; } } catch (IOException e) { return false; }
        if (real == 0 || lost == real) return false;                              // everything was overwritten
        Entry e = new Entry("");
        e.mode = mode;
        e.size = size;
        e.ino = number;
        e.uid = u16(t, o + 2); e.gid = u16(t, o + 24);
        e.owner = "" + e.uid; e.group = "" + e.gid;
        e.nlink = 0;
        e.mtime = deleted * 1000; e.atime = u32(t, o + 8) * 1000; e.ctime = u32(t, o + 16) * 1000;
        add("inode-" + number + (lost > 0 ? "-damaged" : ""), e, () -> new Blocks(map, size));
        return true;
    }

    /** True if the block belongs to another file by now. */
    private boolean used(long b) throws IOException {
        if (b < first || b >= blocks) return true;
        int g = (int) ((b - first) / perGroup), i = (int) ((b - first) % perGroup);
        byte[] m = bitmaps.get(g);
        if (m == null) { if (bitmaps.size() > 256) bitmaps.clear(); bitmaps.put(g, m = at(bitmapAt[g] * bs, bs)); }
        return (m[i >> 3] >> (i & 7) & 1) != 0;
    }

    private long[] pointers(byte[] t, int o, int count) throws IOException {
        long[] r = new long[count];
        int[] n = {0};
        for (int i = 0; i < 12 && n[0] < count; i++) r[n[0]++] = check(u32(t, o + i * 4));
        for (int level = 1; level <= 3 && n[0] < count; level++) indirect(check(u32(t, o + 44 + level * 4)), level, r, n);
        return r;
    }

    private long check(long b) throws IOException { if (b >= blocks) throw new IOException("bad block"); return b; }

    private void indirect(long block, int level, long[] r, int[] n) throws IOException {
        long span = 1;
        for (int i = 0; i < level; i++) span *= bs / 4;
        if (block == 0) { n[0] = (int) Math.min(r.length, n[0] + span); return; }      // a hole
        byte[] b = at(block * bs, bs);
        for (int i = 0; i < bs / 4 && n[0] < r.length; i++) {
            long p = check(u32(b, i * 4));
            if (level == 1) r[n[0]++] = p; else indirect(p, level - 1, r, n);
        }
    }

    private long[] extents(byte[] node, int count) throws IOException { long[] r = new long[count]; return extents(node, r, 0) ? r : null; }

    private boolean extents(byte[] b, long[] r, int depth) throws IOException {
        if (u16(b, 0) != 0xF30A || depth > 5) return false;
        int n = u16(b, 2);
        boolean any = false;
        for (int i = 0; i < n && 12 + i * 12 + 12 <= b.length; i++) {
            int o = 12 + i * 12;
            if (u16(b, 6) > 0) { any |= extents(at(check(u32(b, o + 4) | (long) u16(b, o + 8) << 32) * bs, bs), r, depth + 1); continue; }
            long log = u32(b, o), len = u16(b, o + 4), start = (long) u16(b, o + 6) << 32 | u32(b, o + 8);
            if (len > 32768) continue;                                                // reserved but never written
            for (long k = 0; k < len && log + k < r.length; k++) { r[(int) (log + k)] = check(start + k); any = true; }
        }
        return any;
    }

    private final class Blocks extends InputStream {
        final long[] map; long left; int i, off;
        byte[] cur;
        Blocks(long[] map, long size) { this.map = map; left = size; }
        @Override public int read() throws IOException { byte[] b = new byte[1]; return read(b, 0, 1) < 0 ? -1 : b[0] & 255; }
        @Override public int read(byte[] b, int o, int n) throws IOException {
            if (n == 0) return 0;
            if (left <= 0 || i >= map.length) return -1;
            if (cur == null) cur = map[i] == 0 ? new byte[bs] : at(map[i] * bs, bs);
            int k = (int) Math.min(Math.min(n, bs - off), left);
            System.arraycopy(cur, off, b, o, k);
            off += k; left -= k;
            if (off == bs) { off = 0; i++; cur = null; }
            return k;
        }
    }

    @Override public String display(String p) { return "undel://" + source + "!" + p; }
    @Override protected void writable() throws IOException { throw new IOException("Copy the files to another file system, this one must not be written to"); }
    @Override public void close() { try { f.close(); } catch (IOException ignored) { } }
}
