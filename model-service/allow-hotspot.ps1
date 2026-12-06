param(
    [Parameter(Mandatory=$true)][ValidateRange(1024,65535)][int]$Port,
    [Parameter(Mandatory=$true)][string]$Program
)
$ErrorActionPreference = 'Stop'
$programPath = (Resolve-Path -LiteralPath $Program).Path
if ([IO.Path]::GetFileName($programPath) -ne 'python.exe') { throw 'Expected the API Python executable.' }
$ruleName = 'Xiaohang-Desktop-API-' + $Port
$existing = Get-NetFirewallRule -Name $ruleName -ErrorAction SilentlyContinue
if ($existing) { $existing | Remove-NetFirewallRule }
New-NetFirewallRule -Name $ruleName -DisplayName ('Xiaohang Desktop API (' + $Port + ')') `
    -Direction Inbound -Action Allow -Protocol TCP -LocalPort $Port -RemoteAddress LocalSubnet `
    -Program $programPath -Profile Private,Public | Out-Null
Write-Output 'Local subnet API access enabled.'
