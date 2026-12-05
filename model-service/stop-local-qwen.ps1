$ErrorActionPreference = 'Stop'
$workspaceDir = [IO.Path]::GetFullPath((Join-Path $PSScriptRoot '..\..'))
$stateFile = Join-Path $workspaceDir 'local-runtime\qwen3-review\process.json'
if (!(Test-Path -LiteralPath $stateFile)) {
    Write-Output 'No recorded local Qwen process.'
    return
}
$state = Get-Content -LiteralPath $stateFile -Raw | ConvertFrom-Json
$process = Get-Process -Id $state.pid -ErrorAction SilentlyContinue
if (!$process) {
    Write-Output 'Local Qwen process is already stopped.'
    return
}
if ($process.Path -ne $state.executable -or
    $process.StartTime.ToUniversalTime().ToString('o') -ne $state.started_utc) {
    throw 'Recorded process no longer matches; refusing to stop another process.'
}
Stop-Process -Id $process.Id
Write-Output 'Local Qwen stopped; GPU memory will be released.'
