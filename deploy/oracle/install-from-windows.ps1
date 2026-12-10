# Uploads the backend and setup.sh to your Oracle server and runs the setup.
#
#   .\install-from-windows.ps1 -Ip 203.0.113.7 -Key C:\Users\you\Downloads\ssh-key-2026-12-09.key
#
# -Ip   the server's Public IP address (Oracle console -> Instances -> your instance)
# -Key  the private key file you downloaded when creating the instance
# Re-run it any time to update the server to the backend zip in this folder.
param(
    [Parameter(Mandatory = $true)][string]$Ip,
    [Parameter(Mandatory = $true)][string]$Key,
    [string]$User = "ubuntu"
)
$ErrorActionPreference = "Stop"
$here = Split-Path -Parent $MyInvocation.MyCommand.Path
$zip = Get-ChildItem -Path $here -Filter "backend-*.zip" | Sort-Object Name | Select-Object -Last 1
if (-not $zip) { throw "backend-*.zip not found next to this script." }
if (-not (Test-Path $Key)) { throw "Key file not found: $Key" }

# ssh refuses a private key that other Windows users can read.
icacls $Key /inheritance:r /grant:r "$($env:USERNAME):R" | Out-Null

$target = "$User@$Ip"
$opts = @("-i", $Key, "-o", "StrictHostKeyChecking=accept-new")
Write-Host "Uploading $($zip.Name) and setup.sh to $target ..."
& scp @opts $zip.FullName (Join-Path $here "setup.sh") "${target}:~/"
if ($LASTEXITCODE -ne 0) { throw "Upload failed. Check the IP, the key file, and that the instance is running." }

Write-Host "Running the setup on the server (takes 2-4 minutes the first time) ..."
& ssh @opts $target "sed -i 's/\r$//' ~/setup.sh && sudo bash ~/setup.sh"
if ($LASTEXITCODE -ne 0) { throw "The setup reported an error (see above)." }
