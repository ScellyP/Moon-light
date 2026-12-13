// Prints the notes for a GitHub Release: the first bullets of "## Highlights" in app/src/main/assets/whats-new.txt.
//   node tools/release-notes.js [maxBullets=8] [commitSha]
// The build workflow uses it for the Release text, so the Releases page shows the same news as the app's What's New.
const fs = require('fs');
const path = require('path');

const max = Math.max(1, parseInt(process.argv[2], 10) || 8);
const sha = process.argv[3] || '';
const file = path.join(__dirname, '..', 'app/src/main/assets/whats-new.txt');
const gradle = fs.readFileSync(path.join(__dirname, '..', 'app/build.gradle'), 'utf8');
const version = (/def appVersion = "(v\d+\.\d+\.\d+)"/.exec(gradle) || [, ''])[1];

const lines = fs.readFileSync(file, 'utf8').split(/\r?\n/).filter((l) => !l.startsWith('//'));
const start = lines.findIndex((l) => /^##\s+Highlights\s*$/.test(l));
const bullets = [];
if (start >= 0) {
  for (let i = start + 1; i < lines.length; i++) {
    if (/^#{1,6}\s/.test(lines[i])) break;
    const m = /^\s*[-*•]\s+(.*\S)\s*$/.exec(lines[i]);
    if (m) bullets.push('- ' + m[1]);
  }
}
const out = [];
out.push(`## Moonlight ${version}`.trim(), '');
out.push(...(bullets.length ? bullets.slice(0, max) : ['Maintenance release.']));
if (bullets.length > max) out.push('', `…and ${bullets.length - max} more in the app's What's New.`);
if (sha) out.push('', `Built from commit ${sha}.`);
process.stdout.write(out.join('\n') + '\n');
