# Runs the Stage 5 load-test scenarios against a server that is already running with big
# rooms, and collects one CSV row per scenario:
#
#   $env:LAGLESS_ROOM_CAPACITY=256; java -cp "server/build/install/server/lib/*" dev.lagless.server.Main
#   .\gradlew.bat :server:installDist :loadtest:installDist
#   .\loadtest\run-scenarios.ps1            # writes loadtest\results.csv
#
# Each scenario: 5 s warm-up, then 15 s measured. The bots run on the same machine, so the
# server's CPU figure (its own process) is the one to quote.
param([string]$Url = "ws://localhost:8080/ws", [int]$Seconds = 15)

$cp = "loadtest/build/install/loadtest/lib/*"
$scenarios = @(
    "--bots 32 --rooms 1 --no-ack",          # bandwidth: full snapshots
    "--bots 32 --rooms 1",                   # bandwidth: delta snapshots
    "--bots 32 --rooms 1 --shoot",
    "--bots 64 --rooms 1 --shoot",           # one room, growing
    "--bots 128 --rooms 1 --shoot",
    "--bots 256 --rooms 1 --shoot",
    "--bots 128 --rooms 4 --shoot",          # many rooms of 32
    "--bots 256 --rooms 8 --shoot",
    "--bots 512 --rooms 16 --shoot"
)
$header = "bots,rooms,shoot,ack,inBytesPerBot,outBytesPerBot,snapshotsPerBot,avgSnapshotBytes,fullPct,ackP50ms,ackP99ms,tickAvgMs,tickMaxMs,tickRateMin,serverCpuPct,disconnects"
$rows = @($header)
foreach ($s in $scenarios) {
    Write-Host "== $s"
    $out = & java -cp $cp dev.lagless.loadtest.LoadTest --url $Url --seconds $Seconds ($s -split " ")
    $out | Where-Object { $_ -notlike "RESULT,*" } | Write-Host
    $rows += ($out | Where-Object { $_ -like "RESULT,*" }) -replace "^RESULT,", ""
    Start-Sleep -Seconds 2   # let the server notice the disconnects
}
$rows | Set-Content -Encoding utf8 loadtest/results.csv
Write-Host "Wrote loadtest/results.csv"
