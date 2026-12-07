package baritone.swarm.center.app;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Locale;

/**
 * Ostinato: a Desktop shortcut that starts combat academy training: a headless fleet sized by hand (bots, tick threads,
 * fleet heap, fights at once) against a server, then the Command Center on its academy layout, and optionally the
 * machine benchmark first. Built on {@link DesktopShortcutBuilder}'s checks and its native shortcut writers.
 *
 * <p>No secret is written: the RCON password is read when the launcher runs, from the {@code OSTINATO_RCON_PASSWORD}
 * environment variable or else from a file the user keeps next to the launchers ({@code rcon-password}), and handed to
 * the fleet in that environment variable, so it is on no command line either.
 */
public final class TrainingShortcutBuilder {

    /** The environment variable the fleet reads the RCON password from (as {@code RconAdmin.PASSWORD_ENV}). */
    public static final String PASSWORD_ENV = "OSTINATO_RCON_PASSWORD";
    /** The file, next to the launchers folder, a launcher reads the password from when the variable is not set. */
    public static final String PASSWORD_FILE = "rcon-password";

    /**
     * The shortcut's settings. {@code serverTarget}: the Minecraft server; {@code rconTarget}: its RCON
     * ({@code host[:port]}, port 25575 when left out); {@code heapGb}: the fleet's -Xmx; {@code fightsAtOnce}: the
     * academy's cells at once when a plan does not say; {@code benchmarkFirst}: run the machine benchmark up to
     * {@code bots} as soon as the fleet answers.
     */
    public record Request(String shortcutName, String serverTarget, String rconTarget, int bots, int tickThreads, int heapGb,
                          int fightsAtOnce, int controlPort, boolean benchmarkFirst, boolean openCenter, Path repoRoot,
                          Path swarmCenterDir, Path desktopDirOverride, DesktopShortcutBuilder.OsKind osOverride) {

        DesktopShortcutBuilder.Request asShortcut() {
            return new DesktopShortcutBuilder.Request(shortcutName, "@academy", serverTarget, bots, openCenter, controlPort,
                    repoRoot, swarmCenterDir, desktopDirOverride, osOverride);
        }
    }

    /** The validated, clamped settings a launcher is rendered from. */
    record Settings(String name, String stem, String host, int port, String rconHost, int rconPort, int bots, int tickThreads,
                    int heapGb, int fights, int controlPort, boolean benchmarkFirst, boolean openCenter, Path repoRoot) {

        /** The fleet's -D settings (no spaces in any of them, so the launch scripts can split them on spaces). */
        String jvmProps() {
            return "-Dostinato.rcon.host=" + rconHost + " -Dostinato.rcon.port=" + rconPort
                    + " -Dostinato.pvp.logdir=headless-bot-logs/pvp/fights -Dostinato.academy.concurrent=" + fights;
        }

        String fleetArgs() {
            return "--bots " + bots + " --prefix Trainee --host " + host + " --port " + port + " --control-port " + controlPort
                    + " --tick-threads " + tickThreads + " --stagger-ms 200 --seconds 0 --no-stdin";
        }

        /** The benchmark climbs from 10 bots (or fewer) to the shortcut's bots in about ten steps. */
        String benchmarkJson() {
            int from = Math.min(10, bots - (bots % 2));
            int step = Math.max(2, (bots / 10) - ((bots / 10) % 2));
            return "{\"from\":" + Math.max(2, from) + ",\"to\":" + bots + ",\"stepBy\":" + step + "}";
        }
    }

    private TrainingShortcutBuilder() {}

    static Settings settings(Request req) {
        if (req == null) throw new IllegalArgumentException("request is required");
        String name = DesktopShortcutBuilder.sanitizeFileName(req.shortcutName());
        String stem = DesktopShortcutBuilder.sanitizeScriptStem(name);
        String[] hp = DesktopShortcutBuilder.validateServerTarget(req.serverTarget());
        String rcon = req.rconTarget() == null || req.rconTarget().isBlank() ? hp[0] + ":25575" : req.rconTarget().trim();
        if (rcon.indexOf(':') < 0) rcon = rcon + ":25575";
        String[] rp = DesktopShortcutBuilder.validateServerTarget(rcon);
        int bots = Math.max(2, Math.min(100, req.bots()));
        bots -= bots % 2;
        int threads = Math.max(1, Math.min(64, req.tickThreads()));
        int heap = Math.max(1, Math.min(64, req.heapGb()));
        int fights = Math.max(1, Math.min(50, req.fightsAtOnce()));
        int ctrl = req.controlPort() >= 1024 && req.controlPort() <= 65535 ? req.controlPort() : 18085;
        Path repo = (req.repoRoot() != null ? req.repoRoot() : Path.of(".")).toAbsolutePath().normalize();
        return new Settings(name, stem, hp[0], Integer.parseInt(hp[1]), rp[0], Integer.parseInt(rp[1]), bots, threads, heap, fights,
                ctrl, req.benchmarkFirst(), req.openCenter(), repo);
    }

    /** One line about what the launcher starts. */
    static String describe(Settings s) {
        return String.format(Locale.ROOT, "Combat academy training: %d bots, %d tick threads, %d GB fleet heap, %d fights at once%s",
                s.bots(), s.tickThreads(), s.heapGb(), s.fights(), s.benchmarkFirst() ? ", machine benchmark first" : "");
    }

    /** Writes the launcher, its icon and the Desktop shortcut. Call only after the user confirmed. */
    public static DesktopShortcutBuilder.Result create(Request req) throws IOException {
        Settings s = settings(req);
        DesktopShortcutBuilder.Request shortcut = req.asShortcut();
        DesktopShortcutBuilder.OsKind os = shortcut.effectiveOs();
        Path launchersDir = shortcut.effectiveLaunchersDir().toAbsolutePath().normalize();
        Path desktopDir = shortcut.effectiveDesktopDir().toAbsolutePath().normalize();
        Files.createDirectories(launchersDir);
        Files.createDirectories(desktopDir);
        boolean windows = os == DesktopShortcutBuilder.OsKind.WINDOWS;
        Path launcher = launchersDir.resolve(s.stem() + (windows ? ".bat" : ".sh"));
        Path icon = launchersDir.resolve(s.stem() + (windows ? ".ico" : ".png"));
        Path link = DesktopShortcutBuilder.previewShortcutPath(shortcut).toAbsolutePath().normalize();
        if (windows) CityIconGenerator.writeIco(icon);
        else CityIconGenerator.writePng(icon, 64);
        Files.writeString(launcher, windows ? renderWindowsBat(s) : renderPosixSh(s), StandardCharsets.UTF_8);
        if (!windows) DesktopShortcutBuilder.makeExecutable(launcher);
        switch (os) {
            case WINDOWS -> DesktopShortcutBuilder.createWindowsLnk(link, launcher, icon, s.repoRoot(), describe(s));
            case LINUX -> {
                // in a terminal: the fleet's log and the launcher's warnings (no RCON password, say) are to be read
                String entry = "[Desktop Entry]\nVersion=1.0\nType=Application\nName=" + s.name() + "\nComment=" + describe(s)
                        + "\nExec=\"" + launcher + "\"\nIcon=" + icon + "\nPath=" + s.repoRoot() + "\nTerminal=true\nCategories=Game;Utility;\n";
                Files.writeString(link, entry, StandardCharsets.UTF_8);
                DesktopShortcutBuilder.makeExecutable(link);
            }
            case MACOS -> {
                Files.writeString(link, "#!/usr/bin/env bash\nset -euo pipefail\nexec \"" + launcher + "\"\n", StandardCharsets.UTF_8);
                DesktopShortcutBuilder.makeExecutable(link);
            }
        }
        return new DesktopShortcutBuilder.Result(launcher, icon, link, "Created training shortcut: " + link);
    }

    static String renderPosixSh(Settings s) {
        StringBuilder sb = new StringBuilder();
        sb.append("#!/usr/bin/env bash\n");
        sb.append("# Generated by Ostinato Command Center - ").append(s.name()).append("\n");
        sb.append("# ").append(describe(s)).append(".\n");
        sb.append("# No password is stored here: the RCON password is read at run time from ").append(PASSWORD_ENV).append("\n");
        sb.append("# or, when that is not set, from the first line of ../").append(PASSWORD_FILE).append(" next to this launcher's folder.\n");
        sb.append("set -euo pipefail\n");
        sb.append("SCRIPT_DIR=\"$(cd \"$(dirname \"$0\")\" && pwd)\"\n");
        sb.append("REPO_ROOT='").append(s.repoRoot().toString().replace("'", "")).append("'\n");
        sb.append("CTRL_PORT=").append(s.controlPort()).append("\n");
        sb.append("open_center() {\n");
        if (s.openCenter()) {
            sb.append("  (cd \"$REPO_ROOT/ostinato\" && ./gradlew --no-daemon -p center-app run --args=\"--control-port $CTRL_PORT --layout academy\") &\n");
        } else {
            sb.append("  echo \"[Ostinato] Fleet control: http://127.0.0.1:$CTRL_PORT (open the Command Center with --layout academy --control-port $CTRL_PORT)\"\n");
        }
        sb.append("}\n");
        sb.append("if curl -sf \"http://127.0.0.1:$CTRL_PORT/health\" >/dev/null 2>&1; then\n");
        sb.append("  echo \"[Ostinato] A fleet already answers on port $CTRL_PORT: opening the Command Center only.\"\n");
        sb.append("  open_center\n");
        sb.append("  wait\n");
        sb.append("  exit 0\n");
        sb.append("fi\n");
        sb.append("PASSWORD_FILE=\"$SCRIPT_DIR/../").append(PASSWORD_FILE).append("\"\n");
        sb.append("if [ -z \"${").append(PASSWORD_ENV).append(":-}\" ] && [ -f \"$PASSWORD_FILE\" ]; then\n");
        sb.append("  ").append(PASSWORD_ENV).append("=\"$(head -n 1 \"$PASSWORD_FILE\" | tr -d '\\r')\"\n");
        sb.append("fi\n");
        sb.append("if [ -z \"${").append(PASSWORD_ENV).append(":-}\" ]; then\n");
        sb.append("  echo \"[Ostinato] No RCON password: set ").append(PASSWORD_ENV)
                .append(" or put it in $PASSWORD_FILE. The academy needs RCON to kit and place the fighters.\"\n");
        sb.append("fi\n");
        sb.append("export ").append(PASSWORD_ENV).append("=\"${").append(PASSWORD_ENV).append(":-}\"\n");
        sb.append("export HEAP_MAX=").append(s.heapGb()).append("g\n");
        sb.append("export OSTINATO_JVM_PROPS='").append(s.jvmProps()).append("'\n");
        sb.append("cd \"$REPO_ROOT/ostinato\"\n");
        // through bash: the script may be checked out without its execute bit
        sb.append("bash \"$REPO_ROOT/scripts/start-headless-multi.sh\" ").append(s.fleetArgs()).append(" &\n");
        sb.append("FLEET_PID=$!\n");
        sb.append("for _i in $(seq 1 180); do curl -sf \"http://127.0.0.1:$CTRL_PORT/health\" >/dev/null 2>&1 && break; sleep 1; done\n");
        if (s.benchmarkFirst()) {
            sb.append("curl -sf -X POST -H 'Content-Type: application/json' --data '").append(s.benchmarkJson())
                    .append("' \"http://127.0.0.1:$CTRL_PORT/benchmark/start\" >/dev/null \\\n");
            sb.append("  && echo \"[Ostinato] Machine benchmark started: its answer shows in the Command Center's academy view.\" \\\n");
            sb.append("  || echo \"[Ostinato] Could not start the machine benchmark (is the fleet up?).\"\n");
        }
        sb.append("open_center\n");
        sb.append("wait \"$FLEET_PID\"\n");
        return sb.toString();
    }

    static String renderWindowsBat(Settings s) {
        String nl = "\r\n";
        StringBuilder sb = new StringBuilder();
        sb.append("@echo off").append(nl);
        sb.append("setlocal").append(nl);
        sb.append("REM Generated by Ostinato Command Center - ").append(s.name()).append(nl);
        sb.append("REM ").append(describe(s)).append('.').append(nl);
        sb.append("REM No password is stored here: the RCON password is read at run time from ").append(PASSWORD_ENV).append(nl);
        sb.append("REM or, when that is not set, from the first line of ..\\").append(PASSWORD_FILE).append(" next to this launcher's folder.").append(nl);
        sb.append("set \"REPO_ROOT=").append(s.repoRoot()).append('"').append(nl);
        sb.append("set \"CTRL_PORT=").append(s.controlPort()).append('"').append(nl);
        sb.append("powershell -NoProfile -Command \"try { Invoke-RestMethod -Uri ('http://127.0.0.1:' + $env:CTRL_PORT + '/health') -TimeoutSec 2 | Out-Null; exit 0 } catch { exit 1 }\"").append(nl);
        sb.append("if not errorlevel 1 (").append(nl);
        sb.append("  echo [Ostinato] A fleet already answers on port %CTRL_PORT%: opening the Command Center only.").append(nl);
        sb.append("  goto open_center").append(nl);
        sb.append(")").append(nl);
        sb.append("set \"PASSWORD_FILE=%~dp0..\\").append(PASSWORD_FILE).append('"').append(nl);
        sb.append("if \"%").append(PASSWORD_ENV).append("%\"==\"\" if exist \"%PASSWORD_FILE%\" set /p ").append(PASSWORD_ENV).append("=<\"%PASSWORD_FILE%\"").append(nl);
        sb.append("if \"%").append(PASSWORD_ENV).append("%\"==\"\" echo [Ostinato] No RCON password: set ").append(PASSWORD_ENV)
                .append(" or put it in %PASSWORD_FILE%. The academy needs RCON to kit and place the fighters.").append(nl);
        sb.append("set \"HEAP_MAX=").append(s.heapGb()).append("g\"").append(nl);
        sb.append("set \"OSTINATO_JVM_PROPS=").append(s.jvmProps()).append('"').append(nl);
        sb.append("pushd \"%REPO_ROOT%\\ostinato\"").append(nl);
        sb.append("start \"Ostinato Training Fleet\" cmd /c \"call \"%REPO_ROOT%\\scripts\\start-headless-multi.bat\" ").append(s.fleetArgs()).append('"').append(nl);
        sb.append("powershell -NoProfile -Command \"for($i=0;$i -lt 180;$i++){ try { Invoke-RestMethod -Uri ('http://127.0.0.1:' + $env:CTRL_PORT + '/health') -TimeoutSec 2 | Out-Null; exit 0 } catch {}; Start-Sleep -Seconds 1 }; exit 1\"").append(nl);
        if (s.benchmarkFirst()) {
            sb.append("set \"BENCH_JSON=").append(s.benchmarkJson()).append('"').append(nl);
            sb.append("powershell -NoProfile -Command \"try { Invoke-RestMethod -Method Post -Uri ('http://127.0.0.1:' + $env:CTRL_PORT + '/benchmark/start') -ContentType 'application/json' -Body $env:BENCH_JSON | Out-Null; Write-Host '[Ostinato] Machine benchmark started: its answer shows in the Command Center academy view.' } catch { Write-Host '[Ostinato] Could not start the machine benchmark.' }\"").append(nl);
        }
        sb.append("popd").append(nl);
        sb.append(":open_center").append(nl);
        if (s.openCenter()) {
            sb.append("pushd \"%REPO_ROOT%\\ostinato\"").append(nl);
            sb.append("start \"Ostinato Command Center\" cmd /c \"gradlew.bat --no-daemon -p center-app run --args=\"--control-port %CTRL_PORT% --layout academy\"\"").append(nl);
            sb.append("popd").append(nl);
        } else {
            sb.append("echo [Ostinato] Fleet control: http://127.0.0.1:%CTRL_PORT% (open the Command Center with --layout academy --control-port %CTRL_PORT%)").append(nl);
        }
        sb.append("endlocal").append(nl);
        return sb.toString();
    }
}
