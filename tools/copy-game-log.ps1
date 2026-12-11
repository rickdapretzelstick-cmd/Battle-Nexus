# Copies the newest Minecraft latest.log (read-only) into this folder as game-log.txt, so it can be read for debugging.
$roots = @("$env:APPDATA\.minecraft", "$env:APPDATA\ModrinthApp\profiles", "$env:USERPROFILE\curseforge\minecraft\Instances",
           "$env:APPDATA\PrismLauncher\instances", "$env:APPDATA\com.modrinth.theseus\profiles", "$env:APPDATA\gdlauncher_next",
           "$env:APPDATA\.feather", "$env:USERPROFILE\.lunarclient", "$env:APPDATA\ATLauncher\instances")
# The running game says where its folder is.
foreach ($p in Get-CimInstance Win32_Process -Filter "name='javaw.exe' or name='java.exe'") {
    if ($p.CommandLine -match '--gameDir\s+"?([^"]+?)"?(\s+--|$)') { $roots += $Matches[1]; Write-Host "running game dir: $($Matches[1])" }
}
$logs = foreach ($r in $roots) { if (Test-Path $r) { Get-ChildItem $r -Recurse -Filter latest.log -Depth 4 -ErrorAction SilentlyContinue } }
$log = $logs | Sort-Object LastWriteTime -Descending | Select-Object -First 1
if (-not $log) { Write-Host "No latest.log found"; exit 1 }
$out = Join-Path $PSScriptRoot "..\game-log.txt"
Copy-Item $log.FullName $out -Force
Write-Host "Copied $($log.FullName) ($($log.LastWriteTime))"
$mods = Join-Path $log.Directory.Parent.FullName "mods"
if (Test-Path $mods) { Get-ChildItem $mods -Filter *.jar | ForEach-Object { Write-Host "mod: $($_.Name) $($_.Length) $($_.LastWriteTime)" } }
