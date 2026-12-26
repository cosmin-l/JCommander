package commander.vfs;

import java.time.*;
import java.util.*;
import java.util.regex.*;

/** Parses "ls -l" style listings in several date formats. */
public final class LsParser {
    private LsParser() {}
    private static final Pattern P = Pattern.compile(
        "^([-dlcbpsDC][-rwxsStTl]{9})[.+@]?\\s+(\\d+)\\s+(\\S+)\\s+(\\S+)\\s+(?:(\\d+),\\s*(\\d+)|(\\d+))\\s+"
        + "(?:(\\d{4}-\\d\\d-\\d\\d)[ T](\\d\\d:\\d\\d(?::\\d\\d)?)(?:\\.\\d+)?(?: ([-+]\\d{4}))?|(\\d\\d)-(\\d\\d)-(\\d{2,4})\\s+(\\d\\d:\\d\\d(?::\\d\\d)?)|(?:\\w{3}\\s+)?(\\w{3})\\s+(\\d{1,2})\\s+(\\d\\d?:\\d\\d(?::\\d\\d)?\\s+\\d{4}|\\d{4}|\\d\\d?:\\d\\d(?::\\d\\d)?)) (.*)$");
    private static final List<String> MON = List.of("jan", "feb", "mar", "apr", "may", "jun", "jul", "aug", "sep", "oct", "nov", "dec");

    public static Entry parse(String line) {
        Matcher m = P.matcher(line);
        if (!m.matches()) return null;
        String name = m.group(18);
        Entry e = new Entry(name);
        e.mode = Entry.parsePerm(m.group(1));
        e.nlink = Integer.parseInt(m.group(2));
        e.owner = m.group(3); e.group = m.group(4);
        try { e.uid = Integer.parseInt(e.owner); } catch (NumberFormatException ignored) { }
        try { e.gid = Integer.parseInt(e.group); } catch (NumberFormatException ignored) { }
        if (m.group(7) != null) e.size = Long.parseLong(m.group(7));
        try {
            LocalDateTime t;
            ZoneId z = ZoneId.systemDefault();
            if (m.group(8) != null) {
                t = LocalDateTime.parse(m.group(8) + "T" + m.group(9));
                if (m.group(10) != null) z = ZoneOffset.of(m.group(10));
            } else if (m.group(11) != null) {
                int y = Integer.parseInt(m.group(13));
                if (y < 100) y += y < 70 ? 2000 : 1900;
                t = LocalDate.of(y, Integer.parseInt(m.group(11)), Integer.parseInt(m.group(12))).atTime(LocalTime.parse(m.group(14)));
            } else {
                int mon = MON.indexOf(m.group(15).toLowerCase()) + 1, day = Integer.parseInt(m.group(16));
                String r = m.group(17);
                if (r.indexOf(':') < 0) t = LocalDate.of(Integer.parseInt(r), mon, day).atStartOfDay();
                else {
                    String[] p = r.split("\\s+");
                    LocalTime lt = LocalTime.parse(p[0].length() == 4 || p[0].length() == 7 ? "0" + p[0] : p[0]);
                    int y = p.length > 1 ? Integer.parseInt(p[1]) : LocalDate.now().getYear();
                    t = LocalDate.of(y, mon, day).atTime(lt);
                    if (p.length == 1 && t.isAfter(LocalDateTime.now().plusDays(1))) t = t.minusYears(1);
                }
            }
            e.mtime = e.atime = e.ctime = t.atZone(z).toInstant().toEpochMilli();
        } catch (DateTimeException | IllegalArgumentException ignored) { }
        if (e.isLink()) {
            int a = name.indexOf(" -> ");
            if (a >= 0) { e.name = name.substring(0, a); e.link = name.substring(a + 4); }
        }
        return e;
    }
}
