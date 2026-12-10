# Uploads this project to your GitHub repository (first time and every update after).
#
#   .\push-to-github.ps1        (or -Repo <another repository URL>; -SkipBuild to upload source only)
#
# Every upload first builds the mod and puts the jar in mod/battle-nexus.jar, so the repository's mod
# folder is always the latest version. If the build fails, nothing is uploaded.
#
# Needs Git for Windows (winget install --id Git.Git -e). The first push opens a GitHub sign-in window;
# Git remembers it afterwards. .gitignore keeps builds, test worlds and zips out of the repository.
param(
    [string] $Repo = "https://github.com/rickdapretzelstick-cmd/Battle-Nexus",
    [string] $Message = "Update Battle Nexus",
    [switch] $SkipBuild
)
$ErrorActionPreference = 'Stop'
Set-Location $PSScriptRoot

$git = (Get-Command git -ErrorAction SilentlyContinue).Source
if (-not $git -and (Test-Path "$env:ProgramFiles\Git\cmd\git.exe")) { $git = "$env:ProgramFiles\Git\cmd\git.exe" }
if (-not $git) { throw "Git isn't installed. Run: winget install --id Git.Git -e   then open a new PowerShell window and run this again." }

if (-not $SkipBuild) {
    Write-Host "Building the mod..."
    & .\gradlew.bat --console=plain -q :fabric:build
    if ($LASTEXITCODE -ne 0) { throw "The mod didn't build (see above); nothing was uploaded." }
    $version = ((Get-Content gradle.properties) -match '^mod_version=' | Select-Object -First 1) -replace '^mod_version=', ''
    $jar = Get-ChildItem fabric\build\libs\*.jar | Where-Object { $_.Name -notmatch '-(sources|dev)\.jar$' } |
        Sort-Object LastWriteTime -Descending | Select-Object -First 1
    if (-not $jar) { throw "No mod jar in fabric\build\libs after building." }
    New-Item -ItemType Directory -Force mod | Out-Null
    Copy-Item $jar.FullName mod\battle-nexus.jar -Force
    $when = (Get-Date).ToString('yyyy-MM-dd HH:mm')
    $readme = @"
# Battle Nexus mod (latest build)

**[battle-nexus.jar](battle-nexus.jar)**: version $version, built $when. This file is replaced on every update.

Put it in your ``mods`` folder. Needs Minecraft 1.21.1 with Fabric Loader 0.20+, Fabric API, Cobblemon 1.8.4+
(and Fabric Language Kotlin, which Cobblemon needs). Mega Showdown is optional.

In game press **N**, then the **Find Match** tab. Ladder: https://rickdapretzelstick-cmd.github.io/Battle-Nexus/
"@
    [IO.File]::WriteAllText((Join-Path $PSScriptRoot 'mod\README.md'), $readme.Replace("`r`n", "`n"), (New-Object Text.UTF8Encoding($false)))
}

$url = $Repo.TrimEnd('/')
if (-not $url.EndsWith('.git')) { $url = "$url.git" }

if (-not (Test-Path .git)) {
    & $git init -q -b main
    & $git remote add origin $url
} else {
    & $git remote set-url origin $url
}
# This folder is nested deeply; let Git handle paths over Windows' old 260-character limit (this repository only).
& $git config core.longpaths true
if (-not (& $git config user.name)) { & $git config user.name "Battle Nexus developer" }
if (-not (& $git config user.email)) { & $git config user.email "battle-nexus@users.noreply.github.com" }

& $git add -A
if ($LASTEXITCODE -ne 0) { throw "git add failed (see above)." }
& $git update-index --chmod=+x gradlew
& $git diff --cached --quiet
if ($LASTEXITCODE -ne 0) {
    & $git commit -q -m $Message
    if ($LASTEXITCODE -ne 0) { throw "git commit failed (see above)." }
}
& $git push -u origin main
if ($LASTEXITCODE -ne 0) { throw "Push failed (see above). If the repository already has commits (a README made on GitHub), run: git pull --rebase origin main   then this script again." }
Write-Host "Uploaded to $Repo"
