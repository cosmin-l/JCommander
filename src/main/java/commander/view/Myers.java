package commander.view;

import java.util.*;

/** Line difference with the O(ND) algorithm by Eugene Myers. */
public final class Myers {
    private Myers() {}
    /** A changed region: lines a1..a2 of the first text correspond to b1..b2 of the second. */
    public record Hunk(int a1, int a2, int b1, int b2) {}
    private static final int MAX_D = 3000;

    public static List<Hunk> diff(List<String> a, List<String> b) {
        Map<String, Integer> ids = new HashMap<>();
        int[] x = new int[a.size()], y = new int[b.size()];
        for (int i = 0; i < x.length; i++) x[i] = ids.computeIfAbsent(a.get(i), k -> ids.size());
        for (int i = 0; i < y.length; i++) y[i] = ids.computeIfAbsent(b.get(i), k -> ids.size());
        int lo = 0, n = x.length, m = y.length;
        while (lo < n && lo < m && x[lo] == y[lo]) lo++;
        while (n > lo && m > lo && x[n - 1] == y[m - 1]) { n--; m--; }
        List<Hunk> r = new ArrayList<>();
        if (lo == n && lo == m) return r;
        boolean[] da = new boolean[x.length], db = new boolean[y.length];
        mark(x, y, lo, n, m, da, db);
        int i = 0, j = 0;
        while (i < x.length || j < y.length) {
            int s = i, t = j;
            while (i < x.length && da[i]) i++;
            while (j < y.length && db[j]) j++;
            if (s != i || t != j) r.add(new Hunk(s, i, t, j)); else { i++; j++; }
        }
        return r;
    }

    private static void mark(int[] x, int[] y, int off, int nEnd, int mEnd, boolean[] da, boolean[] db) {
        int n = nEnd - off, m = mEnd - off, max = Math.min(n + m, MAX_D);
        int[] v = new int[2 * max + 3];
        List<int[]> trace = new ArrayList<>();
        for (int d = 0; d <= max; d++) {
            trace.add(Arrays.copyOfRange(v, max + 1 - d, max + 2 + d));
            for (int k = -d; k <= d; k += 2) {
                int i = k == -d || k != d && v[max + 1 + k - 1] < v[max + 1 + k + 1] ? v[max + 1 + k + 1] : v[max + 1 + k - 1] + 1;
                int j = i - k;
                while (i < n && j < m && x[off + i] == y[off + j]) { i++; j++; }
                v[max + 1 + k] = i;
                if (i >= n && j >= m) { back(trace, d, n, m, off, da, db); return; }
            }
        }
        // too different: treat the whole middle part as changed
        Arrays.fill(da, off, nEnd, true);
        Arrays.fill(db, off, mEnd, true);
    }

    private static void back(List<int[]> trace, int dEnd, int n, int m, int off, boolean[] da, boolean[] db) {
        int i = n, j = m;
        for (int d = dEnd; d > 0; d--) {
            int[] v = trace.get(d);                       // holds diagonals -d..d as they were before round d
            int k = i - j;
            int pk = k == -d || k != d && v[d + k - 1] < v[d + k + 1] ? k + 1 : k - 1;
            int pi = v[d + pk], pj = pi - pk;
            while (i > pi && j > pj && i > 0 && j > 0 && !(pk == k + 1 ? j == pj + 1 && i == pi : i == pi + 1 && j == pj)) { i--; j--; }
            if (pk == k + 1) db[off + pj] = true; else da[off + pi] = true;
            i = pi; j = pj;
        }
    }
}
