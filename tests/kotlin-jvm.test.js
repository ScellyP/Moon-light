// Run with: node tests/kotlin-jvm.test.js
// The pure-Kotlin parts of the app, run on a plain JVM (no Android needed):
//   Id3Title.kt (title tags), PodcastFeed.kt, YtMusicAuth.kt, YtMusicBrowse.kt (parsers),
//   Mp3Trim.kt (cutting a song without re-encoding), TrimUndo.kt (undo last trim), ThumbnailMath.kt (cover fitting maths),
//   Chapters.kt (chapter parsing and the chapter links) - this one needs org.json: set JSON_JAR to a org.json jar
//   (Android has it built in, a plain JVM does not); without it that check is skipped.
// Needs `kotlinc` (on PATH, or in $KOTLINC) and a JDK; when they are missing everything is skipped and the run passes.
// With ffmpeg installed, Mp3Trim and Id3Title are also tried on a real MP3.
const assert = require('assert');
const fs = require('fs');
const os = require('os');
const path = require('path');
const { execFileSync, spawnSync } = require('child_process');

const win = process.platform === 'win32';
const kotlinc = process.env.KOTLINC || (win ? 'kotlinc.bat' : 'kotlinc');
const probe = win && kotlinc.endsWith('.bat')
  ? spawnSync('cmd.exe', ['/c', kotlinc, '-version'], { encoding: 'utf8' })
  : spawnSync(kotlinc, ['-version'], { encoding: 'utf8' });
const java = spawnSync('java', ['-version'], { encoding: 'utf8' });
if (probe.error || probe.status !== 0 || java.error) {
  console.log('(kotlinc or java not available: Kotlin JVM checks skipped)');
  process.exit(0);
}

const root = path.join(__dirname, '..');
const src = (f) => path.join(root, 'app/src/main/java/com/scell/moonlight', f);
const test = (f) => path.join(__dirname, 'jvm', f);
const jsonJar = process.env.JSON_JAR && fs.existsSync(process.env.JSON_JAR) ? process.env.JSON_JAR : null;
const tmp = fs.mkdtempSync(path.join(os.tmpdir(), 'kt-jvm-'));

// Each group is compiled on its own: a failure points at one file, and the json-dependent one can be skipped.
const groups = [
  { name: 'parsers and tags', sources: [src('Id3Title.kt'), src('SongNames.kt'), src('PodcastFeed.kt'), src('YtMusicAuth.kt'), src('YtMusicBrowse.kt'),
      test('Id3TitleTest.kt'), test('PodcastFeedTest.kt'), test('YtMusicAuthTest.kt'), test('YtMusicBrowseTest.kt')],
    mains: ['Id3TitleTestKt', 'PodcastFeedTestKt', 'YtMusicAuthTestKt', 'YtMusicBrowseTestKt'] },
  { name: 'song cutting', sources: [src('Mp3Trim.kt'), test('Mp3TrimTest.kt')], mains: ['Mp3TrimTestKt'] },
  { name: 'undo trim', sources: [src('TrimUndo.kt'), test('TrimUndoTest.kt')], mains: ['TrimUndoTestKt'] },
  { name: 'cover fitting maths', sources: [path.join(root, 'app/src/main/java/com/scell/moonlight/player/ThumbnailMath.kt'), test('ThumbnailMathTest.kt')], mains: ['ThumbnailMathTestKt'] },
  { name: 'lan sync schedule', sources: [src('sync/LanSyncSchedule.kt'), test('LanSyncScheduleTest.kt')], mains: ['LanSyncScheduleTestKt'] },
  { name: 'moon phase', sources: [src('player/MoonPhase.kt'), test('MoonPhaseTest.kt')], mains: ['MoonPhaseTestKt'] },
  { name: 'chapters', needsJson: true, sources: [src('Chapters.kt'), test('ChaptersTest.kt')], mains: ['ChaptersTestKt'] },
];

// A real MP3 for the checks that can use one.
const env = Object.assign({}, process.env);
const real = path.join(tmp, 'real.mp3');
const ff = spawnSync('ffmpeg', ['-nostdin', '-v', 'error', '-y', '-f', 'lavfi', '-i', 'sine=frequency=440:duration=5',
  '-c:a', 'libmp3lame', '-id3v2_version', '3', '-write_id3v1', '1', '-metadata', 'title=Original', real]);
if (!ff.error && ff.status === 0) env.REAL_MP3 = real;

let ran = 0;
for (const g of groups) {
  if (g.needsJson && !jsonJar) { console.log(`(${g.name}: JSON_JAR not set, skipped)`); continue; }
  const jar = path.join(tmp, g.name.replace(/\W+/g, '-') + '.jar');
  const args = [...g.sources, '-include-runtime', '-d', jar];
  if (g.needsJson) args.push('-cp', jsonJar);
  const compile = win && kotlinc.endsWith('.bat')
    ? spawnSync('cmd.exe', ['/c', kotlinc, ...args], { encoding: 'utf8' })
    : spawnSync(kotlinc, args, { encoding: 'utf8' });
  assert.strictEqual(compile.status, 0, `${g.name}: compile failed\n` + (compile.stderr || '').split('\n').filter((l) => /error/.test(l)).join('\n'));
  for (const main of g.mains) {
    const cp = g.needsJson ? jar + path.delimiter + jsonJar : jar;
    const out = execFileSync('java', ['-Dfile.encoding=UTF-8', '-cp', cp, 'com.scell.moonlight.' + main], { encoding: 'utf8', env });
    process.stdout.write(out);
    assert.ok(/all checks passed/.test(out), `${main} failed`);
    ran++;
  }
}
console.log(`ok - ${ran} Kotlin JVM test programs passed`);
fs.rmSync(tmp, { recursive: true, force: true });
