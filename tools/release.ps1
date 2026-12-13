<#
  Makes a release in one step (Windows PowerShell or PowerShell 7).

    .\tools\release.ps1 -Version 2.00.13 -Note "What changed, in one line"

  It sets the version in app/build.gradle and the README badge, adds the note to the top of What's New, checks that all the
  release files agree (tests/release-check.js, when Node is installed), commits as "Release vX.Y.Z - note" and pushes.
  The commit message is what makes GitHub build and publish the release (see docs/RELEASING.md).

    -NoPush   do everything except `git push`
    -DryRun   only show what would change
#>
param(
  [Parameter(Mandatory = $true)][string]$Version,
  [Parameter(Mandatory = $true)][string]$Note,
  [switch]$NoPush,
  [switch]$DryRun
)
$ErrorActionPreference = 'Stop'

if ($Version -notmatch '^\d+\.\d+\.\d+$') { throw "Version must look like 2.00.13 (got '$Version')." }
if ($Note.Contains("`n") -or $Note.Trim().Length -eq 0) { throw 'The note must be one non-empty line.' }

$root = & git rev-parse --show-toplevel
if ($LASTEXITCODE -ne 0 -or -not $root) { throw 'Run this inside the Moonlight repository.' }
$root = "$root".Trim()
Set-Location $root

$gradle = Join-Path $root 'app\build.gradle'
$readme = Join-Path $root 'README.md'
$whats  = Join-Path $root 'app\src\main\assets\whats-new.txt'
foreach ($f in @($gradle, $readme, $whats)) { if (-not (Test-Path $f)) { throw "Missing $f" } }

$utf8 = New-Object System.Text.UTF8Encoding($false)
$unmerged = (& git diff --name-only --diff-filter=U)
if ($unmerged) { throw "Finish the merge first. Conflicted files:`n$unmerged" }

$g = [IO.File]::ReadAllText($gradle)
if ($g -notmatch 'def appVersion = "v([0-9.]+)"') { throw 'No appVersion line in app/build.gradle.' }
$old = $Matches[1]
Write-Host "Version: v$old -> v$Version"
$tags = (& git tag --list "v$Version")
if ($tags) { throw "The tag v$Version already exists. Pick a higher version." }

$g2 = $g -replace 'def appVersion = "v[0-9.]+"', "def appVersion = `"v$Version`""
$r  = [IO.File]::ReadAllText($readme)
$r2 = $r -replace 'badge/version-v[0-9.]+-blueviolet', "badge/version-v$Version-blueviolet"
$w  = [IO.File]::ReadAllText($whats)
$nl = if ($w.Contains("`r`n")) { "`r`n" } else { "`n" }
$rx = [regex]'(?m)^## Highlights\r?\n'
if (-not $rx.IsMatch($w)) { throw 'No "## Highlights" heading in whats-new.txt.' }
$safeNote = $Note.Replace('$', '$$')
$w2 = $rx.Replace($w, "## Highlights$nl- $safeNote$nl", 1)

if ($DryRun) { Write-Host "Dry run. Would add to What's New: - $Note"; return }

[IO.File]::WriteAllText($gradle, $g2, $utf8)
[IO.File]::WriteAllText($readme, $r2, $utf8)
[IO.File]::WriteAllText($whats, $w2, $utf8)

if (Get-Command node -ErrorAction SilentlyContinue) {
  & node (Join-Path $root 'tests\release-check.js') --expect $Version --new
  if ($LASTEXITCODE -ne 0) { throw 'The release check failed. Nothing was committed (undo with: git checkout -- app/build.gradle README.md app/src/main/assets/whats-new.txt).' }
} else {
  Write-Host '(Node is not installed: release check skipped)'
}

& git add -A
& git commit -m "Release v$Version - $Note"
if ($LASTEXITCODE -ne 0) { throw 'git commit failed.' }
if ($NoPush) { Write-Host 'Committed. Not pushed (-NoPush).'; return }
& git push
if ($LASTEXITCODE -ne 0) { throw 'git push failed.' }

$remote = (& git remote get-url origin).Trim() -replace '\.git$', ''
Write-Host "Pushed. Watch the build: $remote/actions"
Write-Host "The release appears here when it is green: $remote/releases"
