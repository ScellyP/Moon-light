// Run with: node tests/release-check.js [--expect 2.00.12] [--new]
//
// Checks that the release files agree before a build is made (the release scripts and the build workflow both run it):
//   - app/build.gradle has `def appVersion = "vMAJOR.MID.MINOR"`
//   - the README badge shows the same version
//   - app/src/main/assets/whats-new.txt has a "## Highlights" list with at least one bullet
//   - no merge-conflict markers are left in the sources, the README or the workflows
//   - no tab characters in the workflow files (YAML does not allow them)
//   - --expect X.Y.Z : the version in build.gradle is exactly that one
//   - --new          : the version is higher than every vX.Y.Z git tag (so devices will be offered it)
// No dependencies: plain Node.
const fs = require('fs');
const path = require('path');
const { spawnSync } = require('child_process');

const ROOT = path.join(__dirname, '..');
const args = process.argv.slice(2);
const expectAt = args.indexOf('--expect');
const expected = expectAt >= 0 ? args[expectAt + 1] : null;
const mustBeNew = args.includes('--new');

const problems = [];
const fail = (m) => problems.push(m);
const read = (rel) => fs.readFileSync(path.join(ROOT, rel), 'utf8');
const key = (v) => v.split('.').map(Number);
const newer = (a, b) => { const x = key(a), y = key(b); for (let i = 0; i < 3; i++) if (x[i] !== y[i]) return x[i] > y[i]; return false; };

// 1. version in build.gradle
let version = null;
const gradle = read('app/build.gradle');
const g = /def appVersion = "v(\d+\.\d+\.\d+)"/.exec(gradle);
if (!g) fail('app/build.gradle: no `def appVersion = "vX.Y.Z"` line');
else version = g[1];

// 2. README badge
if (version) {
  const b = /badge\/version-v(\d+\.\d+\.\d+)-/.exec(read('README.md'));
  if (!b) fail('README.md: no version badge');
  else if (b[1] !== version) fail(`README.md badge says v${b[1]} but app/build.gradle says v${version}`);
}

// 3. What's New
const wnFile = 'app/src/main/assets/whats-new.txt';
if (!fs.existsSync(path.join(ROOT, wnFile))) fail(wnFile + ' is missing');
else {
  const wn = read(wnFile);
  const at = wn.search(/^## Highlights\s*$/m);
  if (at < 0) fail(wnFile + ': no "## Highlights" heading');
  else if (!/^\s*-\s+\S/m.test(wn.slice(at))) fail(wnFile + ': the Highlights list has no bullet');
}

// 4. conflict markers and tabs
const SKIP = new Set(['.git', 'build', 'node_modules', '.gradle', 'fixtures', 'docs']);
const TEXT = /\.(kt|java|gradle|xml|yml|yaml|md|txt|js|json|sh|ps1)$/i;
function walk(dir, out) {
  for (const e of fs.readdirSync(dir, { withFileTypes: true })) {
    if (SKIP.has(e.name)) continue;
    const p = path.join(dir, e.name);
    if (e.isDirectory()) walk(p, out); else if (TEXT.test(e.name)) out.push(p);
  }
  return out;
}
const files = [];
for (const d of ['app/src', '.github', 'tools', 'tests']) if (fs.existsSync(path.join(ROOT, d))) walk(path.join(ROOT, d), files);
files.push(path.join(ROOT, 'README.md'));
for (const f of files) {
  const rel = path.relative(ROOT, f).replace(/\\/g, '/');
  if (rel === 'tests/release-check.js') continue;
  const text = fs.readFileSync(f, 'utf8');
  if (/^(<<<<<<< |>>>>>>> )/m.test(text) || /^=======\r?$/m.test(text)) fail(rel + ': merge-conflict markers are still in the file');
  if (rel.startsWith('.github/') && /\t/.test(text)) fail(rel + ': tab character in a workflow file');
}

// 5. --expect / --new
if (version && expected && expected !== version) fail(`expected v${expected} but app/build.gradle says v${version}`);
if (version && mustBeNew) {
  const t = spawnSync('git', ['tag', '--list', 'v*'], { cwd: ROOT, encoding: 'utf8' });
  if (!t.error && t.status === 0) {
    const tags = t.stdout.split(/\r?\n/).map((s) => /^v(\d+\.\d+\.\d+)$/.exec(s.trim())).filter(Boolean).map((m) => m[1]);
    const top = tags.sort((a, b) => (newer(a, b) ? 1 : -1)).pop();
    if (top && !newer(version, top)) fail(`v${version} is not newer than the latest release tag v${top}: devices would not be offered it`);
  }
}

if (problems.length) {
  console.log('Release check FAILED:');
  for (const p of problems) console.log('  - ' + p);
  process.exit(1);
}
console.log(`ok - release files agree (v${version})`);
