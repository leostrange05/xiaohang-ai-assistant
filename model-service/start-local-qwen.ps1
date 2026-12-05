param([int]$Port = 18081)
$ErrorActionPreference = 'Stop'
$workspaceDir = [IO.Path]::GetFullPath((Join-Path $PSScriptRoot '..\..'))
$runtimeDir = Join-Path $workspaceDir 'local-runtime\llama-b13004-vulkan'
$serverExe = Join-Path $runtimeDir 'llama-server.exe'
$modelPath = Join-Path $workspaceDir 'local-models\Qwen3-4B-Instruct-2507-GGUF\Qwen3-4B-Instruct-2507-Q4_K_M.gguf'
$stateDir = Join-Path $workspaceDir 'local-runtime\qwen3-review'
$stateFile = Join-Path $stateDir 'process.json'
if (!(Test-Path -LiteralPath $serverExe) -or !(Test-Path -LiteralPath $modelPath)) {
    throw 'Runtime or model file is missing. Complete the local model download first.'
}
New-Item -ItemType Directory -Path $stateDir -Force | Out-Null
if (Test-Path -LiteralPath $stateFile) {
    $previous = Get-Content -LiteralPath $stateFile -Raw | ConvertFrom-Json
    $existing = Get-Process -Id $previous.pid -ErrorAction SilentlyContinue
    if ($existing -and $existing.Path -eq $serverExe) {
        Write-Output "Local Qwen process is already running, PID $($existing.Id), port $($previous.port)."
        return
    }
}
$arguments = @(
    '-m', ('"' + $modelPath + '"'),
    '--alias', 'Qwen/Qwen3-4B-Instruct-2507',
    '--host', '127.0.0.1', '--port', $Port,
    '--device', 'Vulkan1', '--gpu-layers', 'all',
    '--ctx-size', '8192', '--parallel', '1', '--threads', '8',
    '--temp', '0.7', '--top-p', '0.8', '--top-k', '20', '--min-p', '0',
    '--seed', '42', '--metrics'
)
$process = Start-Process -FilePath $serverExe -ArgumentList $arguments -WorkingDirectory $runtimeDir `
    -WindowStyle Hidden -RedirectStandardOutput (Join-Path $stateDir 'stdout.log') `
    -RedirectStandardError (Join-Path $stateDir 'stderr.log') -PassThru
@{
    pid = $process.Id
    started_utc = $process.StartTime.ToUniversalTime().ToString('o')
    executable = $serverExe
    port = $Port
} | ConvertTo-Json | Set-Content -LiteralPath $stateFile -Encoding utf8
Write-Output "Starting local Qwen, PID $($process.Id). Loading progress: $stateDir\stderr.log"
Write-Output "Local chat page: http://127.0.0.1:$Port"
Write-Output "API base: http://127.0.0.1:$Port/v1"
