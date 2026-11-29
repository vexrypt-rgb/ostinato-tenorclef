# Launches the dev Fabric 26.3 client running the live blueprint wave 2 fixture (BlueprintStateLiveTest).
# Follows the launch etiquette: secondary monitor when there is one, no mouse grab, muted, never activated.
#   scripts\blueprinttest-launch.ps1 [-tag run1] [-extra "-Dostinato.blueprinttest.only=main"]
# Results append to fabric\run\client\bpstate-result.txt; the Gradle log goes to proof\blueprinttest-<tag>.log.
# Every run needs a fresh world name (-Dostinato.blueprinttest.world=...); the default below uses the tag.
param([string]$tag = "run", [string]$extra = "")
$repo = Split-Path -Parent $PSScriptRoot
if (Get-Process java,javaw -EA 0 | ? MainWindowTitle -match Minecraft) { "CLIENT RUNNING"; exit 1 }
Add-Type -AssemblyName System.Windows.Forms
$scr = [System.Windows.Forms.Screen]::AllScreens | ? { -not $_.Primary } | select -First 1
$pos = if ($scr) { "$($scr.WorkingArea.X + 40),$($scr.WorkingArea.Y + 40)" } else { "40,40" }
$o = "$repo\fabric\run\client\options.txt"
if (Test-Path $o) {
    $set = @{maxFps="30";enableVsync="false";pauseOnLostFocus="false";onboardAccessibility="false"}
    $t = Get-Content $o | % { $k = ($_ -split ":",2)[0]; if ($k -like "soundCategory_*") { "${k}:0.0" } elseif ($set.ContainsKey($k)) { "${k}:" + $set[$k] } else { $_ } }
    Set-Content $o $t
}
New-Item -ItemType Directory -Force "$repo\proof" | Out-Null
$world = "bpstate_$tag"
$props = "-Dostinato.noMouseGrab=true -Dostinato.windowPos=$pos -Dostinato.testHarness=true -Dostinato.blueprinttest=run -Dostinato.blueprinttest.world=$world -Dostinato.blueprinttest.exit=true $extra"
$si = New-CimInstance -ClassName Win32_ProcessStartup -ClientOnly -Property @{ ShowWindow = [uint16]0 }
$jdk = if ($env:OSTINATO_JDK25) { $env:OSTINATO_JDK25 } else { "C:\Program Files\Eclipse Adoptium\jdk-25.0.4.101-hotspot" }
$cmd = "cmd.exe /c `"set JAVA_HOME=$jdk&& set JAVA_TOOL_OPTIONS=$props&& gradlew.bat -Dorg.gradle.jvmargs=-Xmx1G :fabric:runClient -PclientXmx=1536M --offline --console=plain > proof\blueprinttest-$tag.log 2>&1`""
$r = Invoke-CimMethod -ClassName Win32_Process -MethodName Create -Arguments @{ CommandLine = $cmd; CurrentDirectory = $repo; ProcessStartupInformation = $si }
"rv=$($r.ReturnValue) pid=$($r.ProcessId) pos=$pos world=$world"
