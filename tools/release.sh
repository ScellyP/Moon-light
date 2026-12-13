#!/usr/bin/env bash
# Makes a release in one step (Linux, macOS, Git Bash, Termux):
#   tools/release.sh 2.00.13 "What changed, in one line"        [--no-push]
# Sets the version in app/build.gradle and the README badge, adds the note to the top of What's New, runs
# tests/release-check.js (when Node is installed), commits as "Release vX.Y.Z - note" and pushes.
set -euo pipefail

V="${1:?version, e.g. 2.00.13}"
NOTE="${2:?one-line note}"
PUSH=1; [ "${3:-}" = "--no-push" ] && PUSH=0
[[ "$V" =~ ^[0-9]+\.[0-9]+\.[0-9]+$ ]] || { echo "Version must look like 2.00.13" >&2; exit 1; }
case "$NOTE" in *$'\n'*) echo "The note must be one line" >&2; exit 1;; esac

cd "$(git rev-parse --show-toplevel)"
for f in app/build.gradle README.md app/src/main/assets/whats-new.txt; do [ -f "$f" ] || { echo "Missing $f" >&2; exit 1; }; done
[ -z "$(git diff --name-only --diff-filter=U)" ] || { echo "Finish the merge first." >&2; exit 1; }
[ -z "$(git tag --list "v$V")" ] || { echo "The tag v$V already exists. Pick a higher version." >&2; exit 1; }
grep -q '^## Highlights$' app/src/main/assets/whats-new.txt || { echo 'No "## Highlights" heading in whats-new.txt' >&2; exit 1; }

sed -i.bak "s/def appVersion = \"v[0-9.]*\"/def appVersion = \"v$V\"/" app/build.gradle
sed -i.bak "s#badge/version-v[0-9.]*-blueviolet#badge/version-v$V-blueviolet#" README.md
awk -v n="- $NOTE" '{print} /^## Highlights\r?$/ && !d {print n; d=1}' app/src/main/assets/whats-new.txt > app/src/main/assets/whats-new.txt.new
mv -f app/src/main/assets/whats-new.txt.new app/src/main/assets/whats-new.txt
rm -f app/build.gradle.bak README.md.bak

if command -v node >/dev/null 2>&1; then
  node tests/release-check.js --expect "$V" --new || { echo "Release check failed. Nothing committed (undo: git checkout -- app/build.gradle README.md app/src/main/assets/whats-new.txt)" >&2; exit 1; }
else
  echo "(Node is not installed: release check skipped)"
fi

git add -A
git commit -m "Release v$V - $NOTE"
if [ "$PUSH" = 1 ]; then
  git push
  echo "Pushed. Watch the build in the repository's Actions tab; the release appears under Releases when it is green."
else
  echo "Committed. Not pushed (--no-push)."
fi
