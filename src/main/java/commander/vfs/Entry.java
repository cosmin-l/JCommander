package commander.vfs;

/** Metadata of one directory entry. Mode uses the Unix bit layout on every platform. */
public final class Entry {
    public static final int S_IFMT = 0170000, S_IFDIR = 0040000, S_IFREG = 0100000, S_IFLNK = 0120000,
        S_IFCHR = 0020000, S_IFBLK = 0060000, S_IFIFO = 0010000, S_IFSOCK = 0140000;
    public String name;
    public long size, mtime, atime, ctime, ino;
    public int mode = S_IFREG | 0644, uid = -1, gid = -1, nlink = 1;
    public String owner = "", group = "", link;
    /** Set for symbolic links that resolve to directories, and for dangling ones. */
    public boolean linkToDir, broken, linkExec;
    public boolean marked;
    /** Windows hidden or system attribute; dot files are recognized by name. */
    public boolean hiddenAttr;
    /** Total size of a directory once computed, or -1. */
    public long dirSize = -1;

    public Entry(String name) { this.name = name; }
    void hidden(boolean h) { hiddenAttr = h; }
    public boolean isHidden() { return hiddenAttr || name.startsWith(".") && !isUp(); }
    public static Entry dir(String name) { Entry e = new Entry(name); e.mode = S_IFDIR | 0755; return e; }

    public boolean isLink() { return (mode & S_IFMT) == S_IFLNK; }
    public boolean isRealDir() { return (mode & S_IFMT) == S_IFDIR; }
    public boolean isDir() { return isRealDir() || linkToDir; }
    public boolean isRegular() { return (mode & S_IFMT) == S_IFREG; }
    public boolean isExec() { return !isDir() && (isLink() ? linkExec : (mode & 0111) != 0); }
    public boolean isUp() { return name.equals(".."); }
    public String ext() { int d = name.lastIndexOf('.'); return d <= 0 ? "" : name.substring(d + 1); }

    public char typeChar() {
        return switch (mode & S_IFMT) {
            case S_IFDIR -> '/';
            case S_IFLNK -> broken ? '!' : linkToDir ? '~' : '@';
            case S_IFCHR -> '-'; case S_IFBLK -> '+'; case S_IFIFO -> '|'; case S_IFSOCK -> '=';
            default -> (mode & 0111) != 0 ? '*' : ' ';
        };
    }

    public static String permString(int m) {
        char t = switch (m & S_IFMT) {
            case S_IFDIR -> 'd'; case S_IFLNK -> 'l'; case S_IFCHR -> 'c'; case S_IFBLK -> 'b'; case S_IFIFO -> 'p'; case S_IFSOCK -> 's'; default -> '-';
        };
        char[] c = {t, bit(m, 0400, 'r'), bit(m, 0200, 'w'), bit(m, 0100, 'x'), bit(m, 040, 'r'), bit(m, 020, 'w'), bit(m, 010, 'x'), bit(m, 4, 'r'), bit(m, 2, 'w'), bit(m, 1, 'x')};
        if ((m & 04000) != 0) c[3] = c[3] == 'x' ? 's' : 'S';
        if ((m & 02000) != 0) c[6] = c[6] == 'x' ? 's' : 'S';
        if ((m & 01000) != 0) c[9] = c[9] == 'x' ? 't' : 'T';
        return new String(c);
    }

    private static char bit(int m, int b, char c) { return (m & b) != 0 ? c : '-'; }

    public static int parsePerm(String p) {
        int m = switch (p.charAt(0)) {
            case 'd' -> S_IFDIR; case 'l' -> S_IFLNK; case 'c' -> S_IFCHR; case 'b' -> S_IFBLK; case 'p' -> S_IFIFO; case 's' -> S_IFSOCK; default -> S_IFREG;
        };
        for (int i = 1; i < 10 && i < p.length(); i++) {
            char c = p.charAt(i);
            if (c != '-' && c != 'S' && c != 'T') m |= 1 << (9 - i);
            if (c == 's' || c == 'S') m |= i == 3 ? 04000 : 02000;
            if (c == 't' || c == 'T') m |= 01000;
        }
        return m;
    }
}
