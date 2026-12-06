param(
    [Parameter(Mandatory=$true)][string]$RuleScript,
    [Parameter(Mandatory=$true)][string]$Program,
    [Parameter(Mandatory=$true)][ValidateRange(1024,65535)][int]$Port
)
$ErrorActionPreference = 'Stop'
try {
    $scriptPath = (Resolve-Path -LiteralPath $RuleScript).Path
    $programPath = (Resolve-Path -LiteralPath $Program).Path
    if ($scriptPath.Contains('"') -or $programPath.Contains('"')) { throw 'Invalid path.' }
    $arguments = '-NoProfile -ExecutionPolicy Bypass -File "' + $scriptPath + '" -Port ' + $Port + ' -Program "' + $programPath + '"'
    $child = Start-Process -FilePath 'powershell.exe' -ArgumentList $arguments -Verb RunAs -WindowStyle Hidden -Wait -PassThru
    exit $child.ExitCode
} catch {
    exit 1
}
