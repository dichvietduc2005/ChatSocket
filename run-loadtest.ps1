param(
    [ValidateSet("benchmark", "single")]
    [string]$Mode = "benchmark",

    [ValidateSet("virtual", "fixed")]
    [string]$Executor = "virtual",

    [int]$Clients = 1000,
    [int]$Messages = 10,
    [string]$TargetHost = "127.0.0.1",
    [int]$Port = 8889,
    [long]$HoldMs = 3500,
    [int]$ReadTimeoutMs = 3000
)

$ErrorActionPreference = "Stop"

Write-Host ">>> Building ChatSocket (Java 21)..." -ForegroundColor Cyan
mvn test-compile
if ($LASTEXITCODE -ne 0) {
    exit $LASTEXITCODE
}

if ($Mode -eq "benchmark") {
    Write-Host ">>> Running Full Before/After Benchmark (FixedThreadPool(100) vs VirtualThreads: 100/500/1000/2000)..." -ForegroundColor Green
    mvn exec:java "-Dexec.mainClass=com.chat.loadtest.BenchmarkComparisonRunner"
    exit $LASTEXITCODE
}

Write-Host ">>> Running Single LoadTest (executor=$Executor, clients=$Clients, host=$TargetHost, port=$Port)..." -ForegroundColor Green
$outFile = "logs\manual-$Executor-$Clients.json"
$execArgs = @(
    "--host", $TargetHost,
    "--port", "$Port",
    "--clients", "$Clients",
    "--messages", "$Messages",
    "--hold-ms", "$HoldMs",
    "--read-timeout-ms", "$ReadTimeoutMs",
    "--executor-label", $Executor,
    "--json-out", $outFile
) -join " "

mvn exec:java "-Dexec.mainClass=com.chat.loadtest.LoadTestRunner" "-Dexec.args=$execArgs"
exit $LASTEXITCODE
