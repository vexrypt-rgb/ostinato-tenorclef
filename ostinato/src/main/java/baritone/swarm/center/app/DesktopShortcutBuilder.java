package baritone.swarm.center.app;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermission;
import java.util.Base64;
import java.util.EnumSet;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * Pure-JDK Desktop shortcut &amp; launcher script builder for Command Center.
 *
 * <p>Security &amp; safety guarantees:
 * <ul>
 *   <li>Strict filename and argument allowlist sanitization (rejects shell metacharacters &amp; path traversal).</li>
 *   <li>NEVER writes auth tokens, passwords, or secrets into generated scripts or shortcuts (DPAPI / {@code auth.bin} untouched).</li>
 *   <li>Includes a duplicate-instance PID lockfile guard in generated scripts so double-clicking warns instead of spawning duplicate swarms.</li>
 *   <li>Only executes on explicit user confirmation; accepts injectable {@code desktopDir} / {@code launchersDir} so tests never touch the real Desktop.</li>
 * </ul>
 */
public final class DesktopShortcutBuilder {

    public enum OsKind {
        WINDOWS,
        LINUX,
        MACOS;

        public static OsKind detect() {
            String os = System.getProperty("os.name", "").toLowerCase(Locale.ROOT);
            if (os.contains("win")) return WINDOWS;
            if (os.contains("mac") || os.contains("darwin")) return MACOS;
            return LINUX;
        }
    }

    public record Request(
            String shortcutName,
            String command,
            String serverTarget,
            int botCount,
            boolean openIsoView,
            int controlPort,
            Path repoRoot,
            Path swarmCenterDir,
            Path desktopDirOverride,
            OsKind osOverride) {

        public OsKind effectiveOs() {
            return osOverride != null ? osOverride : OsKind.detect();
        }

        public Path effectiveDesktopDir() {
            if (desktopDirOverride != null) {
                return desktopDirOverride;
            }
            String home = System.getProperty("user.home", ".");
            return Path.of(home, "Desktop");
        }

        public Path effectiveLaunchersDir() {
            Path base = swarmCenterDir != null ? swarmCenterDir : Path.of(System.getProperty("user.home", "."), ".ostinato-center");
            return base.resolve("launchers");
        }
    }

    public record Result(Path launcherScript, Path iconFile, Path shortcutFile, String summary) {}

    private static final Pattern SAFE_HOST = Pattern.compile("^[A-Za-z0-9._-]{1,128}$");
    private static final Pattern SAFE_COMMAND = Pattern.compile("^[@#]?[A-Za-z0-9 _:=.,/-]{1,220}$");
    private static final Pattern FORBIDDEN_SHELL = Pattern.compile("[&|;`$<>^!%\\r\\n\"'\\\\]");
    private static final Pattern SECRET_PATTERN = Pattern.compile("(?i)(accessToken|bearer\\s+[A-Za-z0-9._-]{12,}|password\\s*=|secret\\s*=|token\\s*=)");

    private DesktopShortcutBuilder() {}

    /** Sanitizes a user-supplied shortcut display name into a safe single-segment file stem. */
    public static String sanitizeFileName(String raw) {
        if (raw == null || raw.isBlank()) {
            throw new IllegalArgumentException("shortcut name is required");
        }
        String cleaned = raw.trim()
                .replaceAll("[^A-Za-z0-9 _()-]", "")
                .replaceAll("\\s+", " ")
                .trim();
        while (cleaned.startsWith(".") || cleaned.startsWith("-")) {
            cleaned = cleaned.substring(1).trim();
        }
        if (cleaned.isEmpty()) {
            throw new IllegalArgumentException("shortcut name contains no valid characters");
        }
        if (cleaned.length() > 64) {
            cleaned = cleaned.substring(0, 64).trim();
        }
        return cleaned;
    }

    public static String sanitizeScriptStem(String rawName) {
        String safe = sanitizeFileName(rawName)
                .toLowerCase(Locale.ROOT)
                .replaceAll("[^a-z0-9_-]+", "-")
                .replaceAll("^-+|-+$", "");
        return safe.isEmpty() ? "ostinato-city" : safe;
    }

    /** Validates and splits {@code host[:port]}, rejecting any shell metacharacters. */
    public static String[] validateServerTarget(String raw) {
        String s = (raw == null || raw.isBlank()) ? "127.0.0.1:25565" : raw.trim();
        if (FORBIDDEN_SHELL.matcher(s).find()) {
            throw new IllegalArgumentException("server target contains forbidden characters");
        }
        String host = s;
        int port = 25565;
        int colon = s.lastIndexOf(':');
        if (colon > 0) {
            host = s.substring(0, colon).trim();
            String portStr = s.substring(colon + 1).trim();
            try {
                port = Integer.parseInt(portStr);
            } catch (NumberFormatException e) {
                throw new IllegalArgumentException("invalid server port: " + portStr);
            }
            if (port < 1 || port > 65535) {
                throw new IllegalArgumentException("server port out of range: " + port);
            }
        }
        if (!SAFE_HOST.matcher(host).matches()) {
            throw new IllegalArgumentException("invalid server host: " + host);
        }
        return new String[]{host, String.valueOf(port)};
    }

    /** Validates a swarm/city command line against shell injection and secret leakage. */
    public static String validateCommand(String raw) {
        String cmd = raw == null ? "" : raw.trim();
        if (cmd.isEmpty()) {
            throw new IllegalArgumentException("command is required");
        }
        if (FORBIDDEN_SHELL.matcher(cmd).find() || !SAFE_COMMAND.matcher(cmd).matches()) {
            throw new IllegalArgumentException("command contains unsafe characters (allowed: letters, digits, @ # _ - : = . , / space)");
        }
        if (SECRET_PATTERN.matcher(cmd).find()) {
            throw new IllegalArgumentException("refusing to write credentials or tokens into a launcher script");
        }
        return cmd;
    }

    public static Path previewShortcutPath(Request req) {
        String display = sanitizeFileName(req.shortcutName());
        OsKind os = req.effectiveOs();
        String ext = switch (os) {
            case WINDOWS -> ".lnk";
            case LINUX -> ".desktop";
            case MACOS -> ".command";
        };
        return req.effectiveDesktopDir().resolve(display + ext);
    }

    public static Path previewLauncherPath(Request req) {
        String stem = sanitizeScriptStem(req.shortcutName());
        String ext = req.effectiveOs() == OsKind.WINDOWS ? ".bat" : ".sh";
        return req.effectiveLaunchersDir().resolve(stem + ext);
    }

    /**
     * Generates the sanitized launcher script, pure-JDK icon, and native Desktop shortcut.
     * Call ONLY after explicit user confirmation.
     */
    public static Result create(Request req) throws IOException {
        if (req == null) {
            throw new IllegalArgumentException("request is required");
        }
        String displayName = sanitizeFileName(req.shortcutName());
        String stem = sanitizeScriptStem(displayName);
        String safeCmd = validateCommand(req.command());
        String[] hp = validateServerTarget(req.serverTarget());
        String host = hp[0];
        int port = Integer.parseInt(hp[1]);
        int bots = Math.max(1, Math.min(100, req.botCount()));
        int controlPort = (req.controlPort() >= 1024 && req.controlPort() <= 65535) ? req.controlPort() : 18080;

        Path launchersDir = req.effectiveLaunchersDir().toAbsolutePath().normalize();
        Path desktopDir = req.effectiveDesktopDir().toAbsolutePath().normalize();
        Path repoRoot = (req.repoRoot() != null ? req.repoRoot() : Path.of(".")).toAbsolutePath().normalize();
        Files.createDirectories(launchersDir);
        Files.createDirectories(desktopDir);

        OsKind os = req.effectiveOs();
        Path launcherPath = launchersDir.resolve(stem + (os == OsKind.WINDOWS ? ".bat" : ".sh"));
        Path iconPath = launchersDir.resolve(stem + (os == OsKind.WINDOWS ? ".ico" : ".png"));
        Path shortcutPath = previewShortcutPath(req).toAbsolutePath().normalize();

        // 1. Write custom pure-JDK isometric Town + Backrooms icon
        if (os == OsKind.WINDOWS) {
            CityIconGenerator.writeIco(iconPath);
        } else {
            CityIconGenerator.writePng(iconPath, 64);
        }

        // 2. Write sanitized launcher script with duplicate-instance guard & zero secrets
        String script = (os == OsKind.WINDOWS)
                ? renderWindowsBat(displayName, stem, repoRoot, host, port, bots, controlPort, safeCmd, req.openIsoView())
                : renderPosixSh(displayName, stem, repoRoot, host, port, bots, controlPort, safeCmd, req.openIsoView());
        Files.writeString(launcherPath, script, StandardCharsets.UTF_8);
        if (os != OsKind.WINDOWS) {
            makeExecutable(launcherPath);
        }

        // 3. Create native Desktop shortcut
        switch (os) {
            case WINDOWS -> createWindowsLnk(shortcutPath, launcherPath, iconPath, repoRoot, displayName);
            case LINUX -> {
                String desktopEntry = "[Desktop Entry]\n"
                        + "Version=1.0\n"
                        + "Type=Application\n"
                        + "Name=" + displayName + "\n"
                        + "Comment=Launch Ostinato Living City & Backrooms (" + bots + " bots)\n"
                        + "Exec=\"" + launcherPath + "\"\n"
                        + "Icon=" + iconPath + "\n"
                        + "Path=" + repoRoot + "\n"
                        + "Terminal=false\n"
                        + "Categories=Game;Utility;\n";
                Files.writeString(shortcutPath, desktopEntry, StandardCharsets.UTF_8);
                makeExecutable(shortcutPath);
            }
            case MACOS -> {
                String cmdScript = "#!/usr/bin/env bash\nset -euo pipefail\nexec \"" + launcherPath + "\"\n";
                Files.writeString(shortcutPath, cmdScript, StandardCharsets.UTF_8);
                makeExecutable(shortcutPath);
            }
        }

        return new Result(launcherPath, iconPath, shortcutPath,
                "Created Desktop shortcut: " + shortcutPath);
    }

    static String renderWindowsBat(String displayName, String stem, Path repoRoot,
                                   String host, int port, int bots, int controlPort,
                                   String safeCmd, boolean openIsoView) {
        StringBuilder sb = new StringBuilder();
        sb.append("@echo off\r\n");
        sb.append("setlocal enabledelayedexpansion\r\n");
        sb.append("REM Generated by Ostinato Command Center - ").append(displayName).append("\r\n");
        sb.append("REM No auth tokens or passwords are stored in this launcher.\r\n");
        sb.append("set \"LOCK_FILE=%~dp0").append(stem).append(".lock\"\r\n");
        sb.append("if exist \"%LOCK_FILE%\" (\r\n");
        sb.append("  set /p EXISTING_PID=<\"%LOCK_FILE%\"\r\n");
        sb.append("  if not \"!EXISTING_PID!\"==\"\" (\r\n");
        sb.append("    tasklist /FI \"PID eq !EXISTING_PID!\" 2>NUL | find /I \"!EXISTING_PID!\" >NUL\r\n");
        sb.append("    if not errorlevel 1 (\r\n");
        sb.append("      echo [Ostinato] Swarm launcher already running ^(PID !EXISTING_PID!^). Focusing existing session.\r\n");
        sb.append("      exit /b 0\r\n");
        sb.append("    )\r\n");
        sb.append("  )\r\n");
        sb.append(")\r\n");
        sb.append("for /f \"tokens=2 delims=,\" %%P in ('wmic process where \"name='cmd.exe'\" get ProcessId^,CommandLine /format:csv 2^>nul ^| find /i \"").append(stem).append("\"') do set \"MY_PID=%%P\"\r\n");
        sb.append("if \"%MY_PID%\"==\"\" set \"MY_PID=%RANDOM%\"\r\n");
        sb.append("echo %MY_PID%>\"%LOCK_FILE%\"\r\n");
        sb.append("set \"REPO_ROOT=").append(repoRoot).append("\"\r\n");
        sb.append("set \"MC_HOST=").append(host).append("\"\r\n");
        sb.append("set \"MC_PORT=").append(port).append("\"\r\n");
        sb.append("set \"BOT_COUNT=").append(bots).append("\"\r\n");
        sb.append("set \"CTRL_PORT=").append(controlPort).append("\"\r\n");
        sb.append("set \"CITY_CMD=").append(safeCmd).append("\"\r\n");
        sb.append("start \"Ostinato Headless Swarm\" /MIN cmd /c \"call \"%REPO_ROOT%\\scripts\\start-headless-multi.bat\" --bots %BOT_COUNT% --prefix CityBot --host %MC_HOST% --port %MC_PORT% --control-port %CTRL_PORT% --stagger-ms 150 --seconds 0 --with-tenorclef --swarm-auto --no-stdin\"\r\n");
        sb.append("powershell -NoProfile -Command \"for($i=0;$i -lt 45;$i++){ try { $b=Invoke-RestMethod -Uri 'http://127.0.0.1:%CTRL_PORT%/bots' -TimeoutSec 2; if($b.bots.Count -ge 1){ break } } catch {}; Start-Sleep -Seconds 1 }; Start-Sleep -Seconds 3; try { Invoke-RestMethod -Method Post -Uri 'http://127.0.0.1:%CTRL_PORT%/bots/CityBot1/command' -ContentType 'text/plain' -Body $env:CITY_CMD | Out-Null } catch {}\"\r\n");
        if (openIsoView) {
            sb.append("pushd \"%REPO_ROOT%\\ostinato\"\r\n");
            sb.append("start \"Ostinato Command Center\" /B cmd /c \"gradlew.bat --no-daemon -p center-app run --args=\"--control-port %CTRL_PORT% --layout city --pos 80,60\"\"\r\n");
            sb.append("popd\r\n");
        }
        sb.append("del /q \"%LOCK_FILE%\" 2>NUL\r\n");
        sb.append("endlocal\r\n");
        return sb.toString();
    }

    static String renderPosixSh(String displayName, String stem, Path repoRoot,
                                String host, int port, int bots, int controlPort,
                                String safeCmd, boolean openIsoView) {
        StringBuilder sb = new StringBuilder();
        sb.append("#!/usr/bin/env bash\n");
        sb.append("# Generated by Ostinato Command Center - ").append(displayName).append("\n");
        sb.append("# No auth tokens or passwords are stored in this launcher.\n");
        sb.append("set -euo pipefail\n");
        sb.append("SCRIPT_DIR=\"$(cd \"$(dirname \"$0\")\" && pwd)\"\n");
        sb.append("LOCK_FILE=\"$SCRIPT_DIR/").append(stem).append(".lock\"\n");
        sb.append("if [ -f \"$LOCK_FILE\" ]; then\n");
        sb.append("  EXISTING_PID=\"$(cat \"$LOCK_FILE\" 2>/dev/null || true)\"\n");
        sb.append("  if [ -n \"$EXISTING_PID\" ] && kill -0 \"$EXISTING_PID\" 2>/dev/null; then\n");
        sb.append("    echo \"[Ostinato] Swarm launcher already running (PID $EXISTING_PID).\"\n");
        sb.append("    exit 0\n");
        sb.append("  fi\n");
        sb.append("fi\n");
        sb.append("echo $$ > \"$LOCK_FILE\"\n");
        sb.append("trap 'rm -f \"$LOCK_FILE\"' EXIT\n");
        sb.append("REPO_ROOT='").append(repoRoot.toString().replace("'", "")).append("'\n");
        sb.append("\"$REPO_ROOT/scripts/start-headless-multi.sh\" --bots ").append(bots)
                .append(" --prefix CityBot --host '").append(host).append("' --port ").append(port)
                .append(" --control-port ").append(controlPort).append(" --stagger-ms 150 --seconds 0 --with-tenorclef --swarm-auto --no-stdin &\n");
        sb.append("for _i in $(seq 1 45); do curl -sf \"http://127.0.0.1:").append(controlPort).append("/bots\" >/dev/null && break; sleep 1; done\n");
        sb.append("sleep 3\n");
        sb.append("curl -sf -X POST -H 'Content-Type: text/plain' --data '").append(safeCmd)
                .append("' \"http://127.0.0.1:").append(controlPort).append("/bots/CityBot1/command\" >/dev/null || true\n");
        if (openIsoView) {
            sb.append("(cd \"$REPO_ROOT/ostinato\" && ./gradlew --no-daemon -p center-app run --args='--control-port ")
                    .append(controlPort).append(" --layout city') &\n");
        }
        sb.append("wait\n");
        return sb.toString();
    }

    private static void createWindowsLnk(Path lnkPath, Path targetBat, Path iconIco, Path workDir, String description)
            throws IOException {
        // Parameterized PowerShell via environment variables (zero shell interpolation of user paths/names)
        String ps = "$ws = New-Object -ComObject WScript.Shell; "
                + "$s = $ws.CreateShortcut($env:OST_LNK); "
                + "$s.TargetPath = $env:OST_TARGET; "
                + "$s.WorkingDirectory = $env:OST_WORKDIR; "
                + "$s.IconLocation = $env:OST_ICON; "
                + "$s.Description = $env:OST_DESC; "
                + "$s.WindowStyle = 7; "
                + "$s.Save()";
        String encoded = Base64.getEncoder().encodeToString(ps.getBytes(StandardCharsets.UTF_16LE));
        ProcessBuilder pb = new ProcessBuilder(
                "powershell.exe", "-NoProfile", "-NonInteractive", "-WindowStyle", "Hidden", "-EncodedCommand", encoded);
        pb.environment().put("OST_LNK", lnkPath.toString());
        pb.environment().put("OST_TARGET", targetBat.toString());
        pb.environment().put("OST_WORKDIR", workDir.toString());
        pb.environment().put("OST_ICON", iconIco.toString() + ",0");
        pb.environment().put("OST_DESC", description);
        pb.redirectErrorStream(true);
        try {
            Process proc = pb.start();
            String output = new String(proc.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
            int exit = proc.waitFor();
            if (exit != 0 || !Files.isRegularFile(lnkPath)) {
                throw new IOException("PowerShell CreateShortcut failed (exit=" + exit + "): " + output.trim());
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IOException("Shortcut creation interrupted", e);
        }
    }

    private static void makeExecutable(Path p) {
        try {
            Set<PosixFilePermission> perms = EnumSet.of(
                    PosixFilePermission.OWNER_READ, PosixFilePermission.OWNER_WRITE, PosixFilePermission.OWNER_EXECUTE,
                    PosixFilePermission.GROUP_READ, PosixFilePermission.GROUP_EXECUTE,
                    PosixFilePermission.OTHERS_READ, PosixFilePermission.OTHERS_EXECUTE);
            Files.setPosixFilePermissions(p, perms);
        } catch (UnsupportedOperationException | IOException ignored) {
        }
    }
}
