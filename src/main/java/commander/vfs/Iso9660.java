package commander.vfs;

import java.io.*;
import java.nio.charset.*;
import java.time.*;
import java.util.*;

/** Minimal ISO 9660 reader with Joliet and Rock Ridge names. */
final class Iso9660 implements Closeable {
    interface Open { InputStream open() throws IOException; }
    interface Sink { void add(String path, Entry e, Open o); }

    private static final int SECTOR = 2048;
    private final RandomAccessFile f;
    private final File file;
    private final Sink sink;
    private boolean joliet;

    Iso9660(File file, Sink sink) throws IOException {
        this.file = file; this.sink = sink;
        f = new RandomAccessFile(file, "r");
        byte[] primary = null, jol = null;
        for (int s = 16; s < 64; s++) {
            byte[] b = sector(s, SECTOR);
            if (!new String(b, 1, 5, StandardCharsets.ISO_8859_1).equals("CD001")) break;
            if (b[0] == 1) primary = b;
            if (b[0] == 2 && b[88] == '%' && b[89] == '/' && (b[90] == '@' || b[90] == 'C' || b[90] == 'E')) jol = b;
            if (b[0] == (byte) 255) break;
        }
        if (primary == null) { f.close(); throw new IOException("Not an ISO 9660 image"); }
        boolean rr = rockRidge(primary);
        joliet = jol != null && !rr;
        byte[] vd = joliet ? jol : primary;
        dir(le(vd, 156 + 2), le(vd, 156 + 10), "", new HashSet<>());
    }

    private byte[] sector(long n, int len) throws IOException { byte[] b = new byte[len]; f.seek(n * SECTOR); f.readFully(b); return b; }
    private static int le(byte[] b, int o) { return b[o] & 255 | (b[o + 1] & 255) << 8 | (b[o + 2] & 255) << 16 | (b[o + 3] & 255) << 24; }

    private boolean rockRidge(byte[] vd) throws IOException {
        byte[] b = sector(le(vd, 158), SECTOR);
        int l = b[0] & 255;
        return l > 40 && new String(b, 0, l, StandardCharsets.ISO_8859_1).contains("SP\u0007\u0001\u00be\u00ef");
    }

    private void dir(int lba, int size, String path, Set<Integer> seen) throws IOException {
        if (!seen.add(lba) || size < 0 || size > 1 << 26) return;
        byte[] b = sector(lba, size);
        for (int p = 0; p < b.length; ) {
            int len = b[p] & 255;
            if (len == 0) { p = (p / SECTOR + 1) * SECTOR; continue; }
            int nl = b[p + 32] & 255;
            boolean isDir = (b[p + 25] & 2) != 0;
            if (!(nl == 1 && (b[p + 33] == 0 || b[p + 33] == 1))) {
                String name = new String(b, p + 33, nl, joliet ? StandardCharsets.UTF_16BE : StandardCharsets.ISO_8859_1);
                int semi = name.lastIndexOf(';');
                if (semi > 0) name = name.substring(0, semi);
                if (name.endsWith(".")) name = name.substring(0, name.length() - 1);
                Entry e = isDir ? Entry.dir(name) : new Entry(name);
                e.size = isDir ? 0 : le(b, p + 10) & 0xffffffffL;
                try {
                    e.mtime = e.atime = e.ctime = LocalDateTime.of(1900 + (b[p + 18] & 255), b[p + 19], b[p + 20], b[p + 21], b[p + 22], b[p + 23])
                        .toInstant(ZoneOffset.ofTotalSeconds(b[p + 24] * 900)).toEpochMilli();
                } catch (DateTimeException ignored) { }
                StringBuilder rr = new StringBuilder(), link = new StringBuilder();
                for (int s = p + 33 + nl + (nl % 2 == 0 ? 1 : 0); s + 4 < p + len; ) {
                    int sl = b[s + 2] & 255;
                    if (sl < 4 || s + sl > p + len) break;
                    if (b[s] == 'N' && b[s + 1] == 'M' && (b[s + 4] & 6) == 0) rr.append(new String(b, s + 5, sl - 5, StandardCharsets.UTF_8));
                    if (b[s] == 'P' && b[s + 1] == 'X') e.mode = le(b, s + 4);
                    if (b[s] == 'S' && b[s + 1] == 'L') for (int c = s + 5; c + 1 < s + sl; c += 2 + (b[c + 1] & 255)) {
                        if (link.length() > 0 && link.charAt(link.length() - 1) != '/') link.append('/');
                        link.append((b[c] & 8) != 0 ? "/" : (b[c] & 4) != 0 ? ".." : (b[c] & 2) != 0 ? "." : new String(b, c + 2, b[c + 1] & 255, StandardCharsets.UTF_8));
                    }
                    s += sl;
                }
                if (rr.length() > 0) name = rr.toString();
                if (link.length() > 0) e.link = link.toString();
                long start = (le(b, p + 2) & 0xffffffffL) * SECTOR, n = e.size;
                sink.add(path + name, e, () -> ArchiveFs.slice(file, start, n));
                if (isDir) dir(le(b, p + 2), le(b, p + 10), path + name + "/", seen);
            }
            p += len;
        }
    }

    @Override public void close() throws IOException { f.close(); }
}
