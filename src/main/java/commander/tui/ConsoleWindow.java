package commander.tui;

import com.sun.jna.platform.win32.*;
import com.sun.jna.ptr.IntByReference;
import commander.Config;
import java.lang.management.ManagementFactory;
import java.nio.file.Path;
import java.util.*;

/** Starts the program again in a console window of its own; the output window of an IDE is not a terminal. */
public final class ConsoleWindow {
    private ConsoleWindow() {}
    private static final String CHILD = "commander.child";

    /** True if an IDE or the Gradle "run" task started the program. Scripts get an error message instead of a window. */
    public static boolean wanted() {
        if (!Config.WINDOWS || Boolean.getBoolean(CHILD)) return false;
        return Boolean.getBoolean("commander.window") || ManagementFactory.getRuntimeMXBean().getInputArguments().stream().anyMatch(a -> a.contains("idea_rt.jar"))
            || System.getProperty("java.class.path", "").contains("idea_rt.jar");
    }

    /** Runs the program in a new window, waits for it and returns its exit code. */
    public static int run(String mainClass, String[] args) {
        List<String> c = new ArrayList<>(List.of(Path.of(System.getProperty("java.home"), "bin", "java.exe").toString(), "--enable-native-access=ALL-UNNAMED",
            "-D" + CHILD + "=true", "-cp", System.getProperty("java.class.path"), mainClass));
        c.addAll(List.of(args));
        StringJoiner line = new StringJoiner(" ");
        for (String a : c) line.add(quote(a));
        WinBase.PROCESS_INFORMATION p = new WinBase.PROCESS_INFORMATION();
        Kernel32 k = Kernel32.INSTANCE;
        if (!k.CreateProcess(null, line.toString(), null, null, false, new WinDef.DWORD(WinBase.CREATE_NEW_CONSOLE), null, null, new WinBase.STARTUPINFO(), p))
            throw new IllegalStateException("cannot open a console window, error " + k.GetLastError());
        // stopping the program in the IDE closes the window too
        ProcessHandle.of(p.dwProcessId.longValue()).ifPresent(h -> Runtime.getRuntime().addShutdownHook(new Thread(h::destroy)));
        k.WaitForSingleObject(p.hProcess, WinBase.INFINITE);
        IntByReference code = new IntByReference();
        k.GetExitCodeProcess(p.hProcess, code);
        k.CloseHandle(p.hThread);
        k.CloseHandle(p.hProcess);
        return code.getValue();
    }

    /** Quotes an argument the way the C runtime of Windows splits it. */
    static String quote(String s) {
        if (!s.isEmpty() && !s.matches("(?s).*[\\s\"].*")) return s;
        return '"' + s.replaceAll("(\\\\*)\"", "$1$1\\\\\"").replaceAll("(\\\\+)$", "$1$1") + '"';
    }
}
