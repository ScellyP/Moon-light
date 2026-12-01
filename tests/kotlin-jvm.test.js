// Run with: node tests/kotlin-jvm.test.js
// The pure-Kotlin parts of the "Download songs" tab, run on a plain JVM (no Android needed):
//   - Id3Title.kt (renaming a song rewrites its title tag: tests/jvm/Id3TitleTest.kt)
//   - SongNames.kt (the same name-cleaning rules as song-download.js: compared answer by answer)
//   - PodcastFeed.kt (YouTube feed, channel link and page parsing for Podcasts: tests/jvm/PodcastFeedTest.kt)
//   - YtMusicAuth.kt (YouTube Music cookie parsing & SAPISIDHASH auth headers: tests/jvm/YtMusicAuthTest.kt)
// Needs `kotlinc` (on PATH, or in $KOTLINC) and a JDK; when they are missing the checks are skipped,
// the way the old Python parity check was when python3 was missing.
const assert = require('assert');
const fs = require('fs');
const os = require('os');
const path = require('path');
const { execFileSync, spawnSync } = require('child_process');
const SD = require('../app/src/main/assets/song-download.js');

const defaultKotlinc = process.platform === 'win32'
  ? (fs.existsSync('C:\\Program Files\\JetBrains\\IntelliJ IDEA 2026.2.3\\plugins\\Kotlin\\kotlinc\\bin\\kotlinc.bat')
      ? 'C:\\Program Files\\JetBrains\\IntelliJ IDEA 2026.2.3\\plugins\\Kotlin\\kotlinc\\bin\\kotlinc.bat'
      : 'kotlinc.bat')
  : 'kotlinc';
const kotlinc = process.env.KOTLINC || defaultKotlinc;

const probe = process.platform === 'win32' && kotlinc.endsWith('.bat')
  ? spawnSync('cmd.exe', ['/c', kotlinc, '-version'], { encoding: 'utf8' })
  : spawnSync(kotlinc, ['-version'], { encoding: 'utf8' });
const java = spawnSync('java', ['-version'], { encoding: 'utf8' });
if (probe.error || probe.status !== 0 || java.error) {
  console.log('(kotlinc or java not available: Kotlin JVM checks skipped)');
  process.exit(0);
}

const root = path.join(__dirname, '..');
const src = (f) => path.join(root, 'app/src/main/java/com/scell/moonlight', f);
const tmp = fs.mkdtempSync(path.join(os.tmpdir(), 'kt-jvm-'));
const jar = path.join(tmp, 'checks.jar');

const kotlincArgs = [
  src('Id3Title.kt'), src('SongNames.kt'), src('PodcastFeed.kt'), src('YtMusicAuth.kt'), src('YtMusicBrowse.kt'),
  path.join(__dirname, 'jvm/Id3TitleTest.kt'), path.join(__dirname, 'jvm/PodcastFeedTest.kt'),
  path.join(__dirname, 'jvm/SongNamesDump.kt'), path.join(__dirname, 'jvm/YtMusicAuthTest.kt'),
  path.join(__dirname, 'jvm/YtMusicBrowseTest.kt'),
  '-include-runtime', '-d', jar
];

if (process.platform === 'win32' && kotlinc.endsWith('.bat')) {
  execFileSync('cmd.exe', ['/c', kotlinc, ...kotlincArgs], { stdio: ['ignore', 'ignore', 'ignore'] });
} else {
  execFileSync(kotlinc, kotlincArgs, { stdio: ['ignore', 'ignore', 'ignore'] });
}

const run = (mainClass, args) => execFileSync('java', ['-Dfile.encoding=UTF-8', '-cp', jar, mainClass, ...args], { encoding: 'utf8' });

// 1. ID3 title rewriting (also on a real ffmpeg-made file when ffmpeg is installed)
const env = Object.assign({}, process.env);
const real = path.join(tmp, 'real.mp3');
const ff = spawnSync('ffmpeg', ['-nostdin', '-v', 'error', '-y', '-f', 'lavfi', '-i', 'sine=frequency=440:duration=1',
  '-c:a', 'libmp3lame', '-id3v2_version', '3', '-write_id3v1', '1', '-metadata', 'title=Original', real]);
if (!ff.error && ff.status === 0) env.REAL_MP3 = real;
const out = execFileSync('java', ['-Dfile.encoding=UTF-8', '-cp', jar, 'com.scell.moonlight.Id3TitleTestKt'], { encoding: 'utf8', env });
process.stdout.write(out);
assert.ok(/all checks passed/.test(out), 'Id3TitleTest failed');

// 2. SongNames.kt gives the same answers as song-download.js
const hex = (s) => Buffer.from(s, 'utf8').toString('hex');
const folders = ['Lo-fi Focus', "  Rock  &   Roll's (Best), v2.0  ", '../../etc', '..', '.hidden.', 'a/b\\c:d*e',
  '音楽 mix', 'tab\there', 'x'.repeat(100), ' . ', 'Mix...', '(a).b', "it's, ok", '', '😀 party'];
const songs = ['Back In Black', 'AC/DC: "Hells Bells" <live> | 1980?', '  ..Mix..  ', '音楽 – Ünïcode ♪ 100%',
  'a\tb\nc', '\\/:*?', 'x'.repeat(200), '😀'.repeat(200), '-dash name', 'Song (feat. A & B) [Remix]', "Don't Stop", '', 'a\u0000b\u007fc'];
const lines = folders.map((s) => 'folder ' + hex(s)).concat(songs.map((s) => 'song ' + hex(s)));
const inputFile = path.join(tmp, 'names.txt');
fs.writeFileSync(inputFile, lines.join('\n') + '\n');
const got = run('com.scell.moonlight.SongNamesDumpKt', [inputFile]).trim().split('\n')
  .map((h) => Buffer.from(h, 'hex').toString('utf8'));
const want = folders.map(SD.cleanFolderName).concat(songs.map(SD.cleanSongName));
assert.deepStrictEqual(got, want);
console.log('ok - SongNames.kt gives the same answer as song-download.js for ' + lines.length + ' names');

// 3. PodcastFeed.kt: feed urls, channel ids, the Atom feed
const podOut = run('com.scell.moonlight.PodcastFeedTestKt', []);
process.stdout.write(podOut);
assert.ok(/all checks passed/.test(podOut), 'PodcastFeedTest failed');

// 4. YtMusicAuth.kt: cookie parsing, header building, SAPISIDHASH calculation
const authOut = run('com.scell.moonlight.YtMusicAuthTestKt', []);
process.stdout.write(authOut);
assert.ok(/all checks passed/.test(authOut), 'YtMusicAuthTest failed');

// 5. YtMusicBrowse.kt: artist search, sections, tracks, and continuation parsing
const browseOut = run('com.scell.moonlight.YtMusicBrowseTestKt', []);
process.stdout.write(browseOut);
assert.ok(/all checks passed/.test(browseOut), 'YtMusicBrowseTest failed');

fs.rmSync(tmp, { recursive: true, force: true });
