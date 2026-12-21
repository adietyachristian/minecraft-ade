package dev.mcade.core;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Locale;

/**
 * Cross-platform shell resolution for spawning interactive shells and agent commands in herdr-core.
 */
public final class ShellUtils {
    private static final boolean IS_WINDOWS = System.getProperty("os.name", "")
            .toLowerCase(Locale.ROOT).contains("win");

    private ShellUtils() {}

    public static boolean isWindows() {
        return IS_WINDOWS;
    }

    /**
     * Returns argv to execute a user-entered command string in the platform's login/interactive shell.
     */
    public static List<String> wrapCommand(String command) {
        if (IS_WINDOWS) {
            return List.of("cmd.exe", "/K", command);
        }
        String shell = resolveUnixShell();
        String lower = shell.toLowerCase(Locale.ROOT);
        if (lower.endsWith("/zsh") || lower.endsWith("/bash")) {
            return List.of(shell, "-lic", command);
        }
        return List.of(shell, "-c", command);
    }

    /**
     * Returns the default interactive shell display command for preset buttons.
     */
    public static String defaultShellPreset() {
        if (IS_WINDOWS) {
            return "powershell.exe";
        }
        String shell = resolveUnixShell();
        return shell.endsWith("/sh") ? shell : shell + " -l";
    }

    public static String resolveUnixShell() {
        String env = System.getenv("SHELL");
        if (env != null && !env.isBlank() && Files.isExecutable(Path.of(env))) {
            return env;
        }
        for (String candidate : List.of("/bin/zsh", "/bin/bash", "/bin/sh")) {
            if (Files.isExecutable(Path.of(candidate))) {
                return candidate;
            }
        }
        return "/bin/sh";
    }
}
