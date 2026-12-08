# Keeps a dev run from starving the rest of the machine: every java.exe that appears AFTER this script starts
# (the Gradle wrapper, its daemon, the Minecraft client) is dropped to below-normal priority and pinned to the
# last half of the logical processors. java.exe processes that were already running when this script started
# (your own IDE, your protected Gradle daemons) are never touched.
#
# Start it just before launching, like tools\move-mc-window.ps1:
#   powershell -ExecutionPolicy Bypass -File tools\limit-cpu.ps1 [-Fraction 0.5] [-Priority BelowNormal] [-TimeoutSec 3600]
# It exits on its own once every process it limited has ended (or after -TimeoutSec).
param(
    [double]$Fraction = 0.5,
    [ValidateSet('Idle', 'BelowNormal', 'Normal')][string]$Priority = 'BelowNormal',
    [int]$TimeoutSec = 3600,
    [int]$QuietExitSec = 120
)

$logical = [Environment]::ProcessorCount
$k = [Math]::Max(1, [Math]::Min($logical, [int][Math]::Floor($logical * $Fraction)))
# The highest-numbered logical processors, so cores 0.. stay free for the desktop.
$mask = ([int64]1 -shl $k) - 1
$mask = $mask -shl ($logical - $k)

$baseline = @{}
Get-Process -Name java -ErrorAction SilentlyContinue | ForEach-Object { $baseline[$_.Id] = $true }
$limited = @{}
$end = (Get-Date).AddSeconds($TimeoutSec)
$lastSeen = Get-Date
Write-Output ("limit-cpu: {0}/{1} logical processors (mask 0x{2:X}), priority {3}; leaving {4} pre-existing java process(es) alone" -f $k, $logical, $mask, $Priority, $baseline.Count)

while ((Get-Date) -lt $end) {
    $alive = 0
    foreach ($p in (Get-Process -Name java -ErrorAction SilentlyContinue)) {
        if ($baseline.ContainsKey($p.Id)) { continue }
        $alive++
        $lastSeen = Get-Date
        if (-not $limited.ContainsKey($p.Id)) {
            try {
                $p.PriorityClass = [System.Diagnostics.ProcessPriorityClass]::$Priority
                $p.ProcessorAffinity = [IntPtr]$mask
                $limited[$p.Id] = $true
                Write-Output ("limit-cpu: limited java pid {0}" -f $p.Id)
            } catch {
                Write-Output ("limit-cpu: could not limit pid {0}: {1}" -f $p.Id, $_.Exception.Message)
            }
        }
    }
    if ($limited.Count -gt 0 -and $alive -eq 0 -and ((Get-Date) - $lastSeen).TotalSeconds -gt $QuietExitSec) { break }
    if ($limited.Count -eq 0 -and ((Get-Date) - $lastSeen).TotalSeconds -gt ($QuietExitSec * 5)) { break }
    Start-Sleep -Milliseconds 700
}
Write-Output ("limit-cpu: done, limited {0} process(es)" -f $limited.Count)
