#!/usr/bin/env bash
# CI: Ostinato 26.4 in the real client on a virtual screen, joined to a local 26.4 server (offline mode). It runs
# two Ostinato commands through the command inbox, then quits. Fails when the client never joins, crashes, or a
# mixin fails. Run from the repository root after scripts/use-version.sh 26.4, with Gradle 9.9 on the path.
# Output in ci-client/.
set -uo pipefail
ROOT="$(pwd)"
OUT="$ROOT/ci-client"
mkdir -p "$OUT" "$OUT/server"
cd "$OUT/server"
URL=$(curl -s https://piston-meta.mojang.com/mc/game/version_manifest_v2.json | python3 -c 'import sys,json; m=json.load(sys.stdin); print([v["url"] for v in m["versions"] if v["id"]=="26.4"][0])')
curl -s -o server.jar "$(curl -s "$URL" | python3 -c 'import sys,json; print(json.load(sys.stdin)["downloads"]["server"]["url"])')"
echo "eula=true" > eula.txt
printf 'online-mode=false\ndifficulty=peaceful\nview-distance=4\nsimulation-distance=4\nspawn-protection=0\nlevel-seed=20261220\nwhite-list=false\nenforce-whitelist=false\n' > server.properties
# The server reads console commands from a pipe, so the check can ask where the player is and what it holds.
rm -f "$OUT/server.in"; mkfifo "$OUT/server.in"
sleep 100000 > "$OUT/server.in" &
HOLD=$!
java -Xmx2G -jar server.jar --nogui < "$OUT/server.in" > "$OUT/server.log" 2>&1 &
SERVER=$!
say() { echo "$1" > "$OUT/server.in"; }
pos() { say "data get entity OstinatoCI Pos"; sleep 1; grep -o "OstinatoCI has the following entity data: .*" "$OUT/server.log" | tail -1 | sed 's/.*data: //'; }
logs() { say "clear OstinatoCI #minecraft:logs 0"; sleep 1; grep -oE "Found [0-9]+ matching item|No items were found on player OstinatoCI" "$OUT/server.log" | tail -1; }
for i in $(seq 1 60); do sleep 5; grep -q "Done (" "$OUT/server.log" && break; done
grep -q "Done (" "$OUT/server.log" || { echo "the server didn't start"; tail -20 "$OUT/server.log"; kill $SERVER; exit 1; }

export DISPLAY=:99 LIBGL_ALWAYS_SOFTWARE=1
Xvfb :99 -screen 0 1280x720x24 +extension GLX +extension RENDER -nolisten tcp >/dev/null 2>&1 &
XVFB=$!
export __GLX_VENDOR_LIBRARY_NAME=mesa
sleep 2
glxinfo -B 2>&1 | head -12
cd "$ROOT/ostinato"
# This check wants every failing mixin in one run, so here (not in the source) a failed mixin is logged and the game
# goes on; the job still fails on any of them below.
python3 - <<'PY'
import json
p = "src/launch/resources/mixins.baritone.json"
c = json.load(open(p))
c["required"] = False
c.setdefault("injectors", {})["defaultRequire"] = 0
json.dump(c, open(p, "w"), indent=2)
PY
./gradlew --no-daemon --max-workers=2 :fabric:build -x test > "$OUT/build.log" 2>&1 || echo "(the Ostinato build reported a failure; looking for the unoptimized jar anyway)"
JAR=$(ls -t dist/baritone-unoptimized-fabric-*.jar fabric/build/libs/baritone-unoptimized-fabric-*.jar 2>/dev/null | head -1)
[ -n "$JAR" ] || { echo "no Ostinato jar"; tail -30 "$OUT/build.log"; exit 1; }
JAR=$(realpath "$JAR"); echo "Ostinato jar: $JAR"
# The jar is added to a plain Fabric dev client (Loom), the way the Novus Conflux overnight run adds it:
# -Dfabric.addMods. Unimined's own dev client finds no GLX visual on this runner.
HOST="$OUT/host"
mkdir -p "$HOST/run"
cat > "$HOST/settings.gradle" <<'G'
pluginManagement { repositories { maven { url 'https://maven.fabricmc.net/' }; gradlePluginPortal() } }
rootProject.name = 'ostinato-host'
G
cat > "$HOST/build.gradle" <<G
plugins { id 'net.fabricmc.fabric-loom' version '1.20.1' }
repositories { mavenCentral() }
dependencies {
    minecraft "com.mojang:minecraft:26.4"
    implementation "net.fabricmc:fabric-loader:0.20.1"
}
java { toolchain.languageVersion = JavaLanguageVersion.of(25) }
loom {
    runs {
        client {
            programArgs '--username', 'OstinatoCI', '--quickPlayMultiplayer', '127.0.0.1:25565'
            vmArgs '-Dfabric.addMods=$JAR', '-Dostinato.commandInbox=true', '-Dostinato.ciTrace=true'
        }
    }
}
G
# A first launch opens the accessibility screen first; a player clicks past it once.
printf 'onboardAccessibility:false\ntutorialStep:none\nskipMultiplayerWarning:true\njoinedFirstServer:true\nsoundCategory_master:0.0\n' > "$HOST/run/options.txt"
(cd "$HOST" && gradle --no-daemon runClient > "$OUT/gradle.log" 2>&1) &
GAME=$!
shot() { import -window root "$OUT/$1.png" 2>/dev/null || true; }
joined=0
for i in $(seq 1 120); do
  sleep 10
  kill -0 $GAME 2>/dev/null || break
  [ $i -eq 12 ] && for p in $(pgrep -f KnotClient); do echo "== client process env"; tr '\0' '\n' < /proc/$p/environ | grep -E "^(DISPLAY|LIBGL|__GLX|XDG|SDL)"; done
  if grep -q "OstinatoCI joined the game" "$OUT/server.log"; then joined=1; break; fi
done
LOG=$(find "$OUT/host/run" -path '*logs/latest.log' 2>/dev/null | head -1)
GAMEDIR=$( [ -n "$LOG" ] && dirname "$(dirname "$LOG")" )
if [ $joined -eq 1 ] && [ -n "$GAMEDIR" ]; then
  sleep 30; shot joined
  P0=$(pos); echo "== position at start: $P0"
  echo "goto ~12 ~ ~" >> "$GAMEDIR/command-inbox.txt"; sleep 60; shot goto
  P1=$(pos); echo "== position after goto: $P1"
  echo "mine oak_log" >> "$GAMEDIR/command-inbox.txt"
  for i in $(seq 1 18); do sleep 10; L=$(logs); echo "== mine, $((i*10))s: $(pos) | $L"; echo "$L" | grep -q "^Found" && break; done
  shot mine
  echo "stop" >> "$GAMEDIR/command-inbox.txt"; sleep 10
fi
kill $GAME 2>/dev/null; sleep 3; pkill -f KnotClient 2>/dev/null; pkill -f 'net.fabricmc' 2>/dev/null
say stop; sleep 5; kill $SERVER $HOLD 2>/dev/null; kill $XVFB 2>/dev/null
[ -n "$LOG" ] && cp "$LOG" "$OUT/client.log"
echo "== joined: $joined (game dir ${GAMEDIR:-unknown})"
echo "== command results"; cat "$GAMEDIR/command-outbox.txt" 2>/dev/null | head -20
echo "== server"; grep -E "joined|left|moved|lost connection" "$OUT/server.log" | head -10
echo "== mixins that failed"; grep -iE "Mixin apply.*failed|InvalidInjection|Critical injection|injection.*(fail|could not|no targets)|@[A-Z][a-z]+ .*(did not|failed)" "$OUT/client.log" 2>/dev/null | cut -c1-400 | sort -u | head -60
echo "== client problems"; grep -iE "mixin.*(fail|error)|Exception|/ERROR\]" "$OUT/client.log" 2>/dev/null | grep -viE "realms|user properties|narrator|flite|SoundSystem|OpenAL|Vulkan" | head -40
echo "== movement trace"; grep "OstinatoTrace" "$OUT/client.log" 2>/dev/null | cut -c1-700 | head -30; grep -c "OstinatoTrace" "$OUT/client.log" 2>/dev/null
echo "== last client lines"; tail -25 "$OUT/client.log" 2>/dev/null | cut -c1-220
fail=0
[ $joined -eq 1 ] || { echo "the client never joined"; fail=1; }
ls "$GAMEDIR"/crash-reports/*.txt >/dev/null 2>&1 && { echo "the client crashed"; fail=1; }
grep -qiE "Mixin apply.*failed|InvalidMixinException|MixinApplyError|InjectionError|InvalidInjection|Critical injection" "$OUT/client.log" 2>/dev/null && { echo "a mixin failed"; fail=1; }
# The player has to walk: goto moves it at least 3 blocks across, and mine puts a log in its inventory.
moved=$(python3 -c '
import re,sys
def xz(t):
    m=re.findall(r"(-?[0-9.]+)d", t or "")
    return (float(m[0]), float(m[2])) if len(m)>=3 else None
a,b=xz(sys.argv[1]),xz(sys.argv[2])
print(0 if not a or not b else int(((a[0]-b[0])**2+(a[1]-b[1])**2)**0.5))' "${P0:-}" "${P1:-}")
echo "== goto moved the player $moved blocks"
[ "${moved:-0}" -ge 3 ] || { echo "the player didn't walk on goto"; fail=1; }
grep -qE "Found [1-9][0-9]* matching item" "$OUT/server.log" || { echo "no log was mined"; fail=1; }
exit $fail
