param([int]$Port = 18765, [int]$ApiPort = 8765, [switch]$NoBrowser)
$ErrorActionPreference = 'Stop'
$serviceDir = $PSScriptRoot
$pythonExe = Join-Path $serviceDir '.venv\Scripts\python.exe'
$runtimeDir = Join-Path $serviceDir '.console'
$statePath = Join-Path $runtimeDir 'console.json'
if (!(Test-Path -LiteralPath $pythonExe)) {
    throw 'Python environment is missing. In model-service, create .venv and install requirements-lock.txt first.'
}
function Read-ConsoleState {
    if (!(Test-Path -LiteralPath $statePath)) { return $null }
    try {
        $saved = Get-Content -LiteralPath $statePath -Raw -Encoding UTF8 | ConvertFrom-Json
        if ($saved.url -ne "http://127.0.0.1:$Port") { return $null }
        $request = [System.Net.HttpWebRequest]::Create($saved.url + '/health')
        $request.Proxy = $null
        $request.Timeout = 1000
        $request.ReadWriteTimeout = 1000
        $response = $request.GetResponse()
        $reader = New-Object System.IO.StreamReader($response.GetResponseStream())
        try { $health = $reader.ReadToEnd() | ConvertFrom-Json }
        finally { $reader.Dispose(); $response.Dispose() }
        if ($health.application -eq 'xiaohang-console' -and $health.instance -eq $saved.instance) { return $saved }
    } catch { return $null }
    return $null
}
$active = Read-ConsoleState
if (!$active) {
    New-Item -ItemType Directory -Path $runtimeDir -Force | Out-Null
    $started = Start-Process -FilePath $pythonExe -ArgumentList @('-m', 'xiaohang_console', '--port', $Port, '--api-port', $ApiPort) -WorkingDirectory $serviceDir -WindowStyle Hidden -RedirectStandardOutput (Join-Path $runtimeDir 'console.stdout.log') -RedirectStandardError (Join-Path $runtimeDir 'console.stderr.log') -PassThru
    for ($attempt = 0; $attempt -lt 40; $attempt++) {
        Start-Sleep -Milliseconds 250
        $active = Read-ConsoleState
        if ($active) { break }
        if ($started.HasExited) { break }
    }
    if (!$active) { throw "Console could not start. See $runtimeDir\console.stderr.log" }
}
if (!$NoBrowser) { Start-Process ($active.url + '/#token=' + [Uri]::EscapeDataString($active.token)) }
Write-Output ('Console ready: ' + $active.url + ' (use this launcher to open an authenticated session)')
