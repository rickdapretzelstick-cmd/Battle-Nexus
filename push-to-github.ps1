# Uploads this project to your GitHub repository (first time and every update after).
#
#   .\push-to-github.ps1        (or -Repo <another repository URL>)
#
# Needs Git for Windows (winget install --id Git.Git -e). The first push opens a GitHub sign-in window;
# Git remembers it afterwards. .gitignore keeps builds, test worlds and zips out of the repository.
param(
    [string] $Repo = "https://github.com/rickdapretzelstick-cmd/Battle-Nexus",
    [string] $Message = "Update Battle Nexus"
)
$ErrorActionPreference = 'Stop'
Set-Location $PSScriptRoot

$git = (Get-Command git -ErrorAction SilentlyContinue).Source
if (-not $git -and (Test-Path "$env:ProgramFiles\Git\cmd\git.exe")) { $git = "$env:ProgramFiles\Git\cmd\git.exe" }
if (-not $git) { throw "Git isn't installed. Run: winget install --id Git.Git -e   then open a new PowerShell window and run this again." }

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
