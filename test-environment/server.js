/**
 * Moonlight Virtual Environment — Local Test Server
 * Zero-dependency Node.js HTTP server for running and testing the Moonlight app in a browser.
 */
const http = require('http');
const fs = require('fs');
const path = require('path');
const url = require('url');
const { spawn } = require('child_process');

const PORT = parseInt(process.env.PORT || '8080', 10);
const ROOT_DIR = path.resolve(__dirname, '..');
const ASSETS_DIR = path.resolve(ROOT_DIR, 'app/src/main/assets');
const TEST_ENV_DIR = path.resolve(ROOT_DIR, 'test-environment');
const TESTS_DIR = path.resolve(ROOT_DIR, 'tests');

const MIME_TYPES = {
  '.html': 'text/html; charset=utf-8',
  '.js':   'application/javascript; charset=utf-8',
  '.css':  'text/css; charset=utf-8',
  '.json': 'application/json; charset=utf-8',
  '.png':  'image/png',
  '.jpg':  'image/jpeg',
  '.jpeg': 'image/jpeg',
  '.svg':  'image/svg+xml',
  '.mp3':  'audio/mpeg',
  '.txt':  'text/plain; charset=utf-8'
};

// Resolve `rel` against `root` and verify the result cannot escape `root`
// via `..` segments, absolute paths, or symlink-style tricks. Returns null
// if the resolved path would land outside root.
function safeJoin(root, rel) {
  const resolvedRoot = path.resolve(root);
  const target = path.join(resolvedRoot, rel);
  const resolvedTarget = path.resolve(target);
  if (
    resolvedTarget !== resolvedRoot &&
    !resolvedTarget.startsWith(resolvedRoot + path.sep)
  ) {
    return null;
  }
  return resolvedTarget;
}

function isPathInside(root, candidate) {
  if (typeof candidate !== 'string' || candidate.includes('\0')) return false;
  const resolvedRoot = path.resolve(root);
  const resolvedTarget = path.resolve(candidate);
  return resolvedTarget === resolvedRoot || resolvedTarget.startsWith(resolvedRoot + path.sep);
}

function serveFile(res, filePath, transform, allowedRoot) {
  const root = allowedRoot ? path.resolve(allowedRoot) : ROOT_DIR;
  if (filePath === null || !isPathInside(root, filePath)) {
    res.writeHead(403, { 'Content-Type': 'text/plain; charset=utf-8' });
    res.end('403 Forbidden');
    return;
  }
  const resolvedPath = path.resolve(filePath);
  if (!resolvedPath.startsWith(root + path.sep) && resolvedPath !== root) {
    res.writeHead(403, { 'Content-Type': 'text/plain; charset=utf-8' });
    res.end('403 Forbidden');
    return;
  }
  fs.readFile(resolvedPath, (err, data) => {
    if (err) {
      res.writeHead(404, { 'Content-Type': 'text/plain; charset=utf-8' });
      res.end('404 Not Found');
      return;
    }
    const ext = path.extname(resolvedPath).toLowerCase();
    const mime = MIME_TYPES[ext] || 'application/octet-stream';
    let output = data;
    if (transform && typeof transform === 'function') {
      output = transform(data.toString('utf8'));
    }
    res.writeHead(200, {
      'Content-Type': mime,
      'Cache-Control': 'no-cache, no-store, must-revalidate',
      'Access-Control-Allow-Origin': '*'
    });
    res.end(output);
  });
}

const server = http.createServer((req, res) => {
  const parsedUrl = url.parse(req.url, true);
  let pathname;
  try {
    pathname = decodeURIComponent(parsedUrl.pathname || '/');
  } catch (e) {
    res.writeHead(400, { 'Content-Type': 'text/plain; charset=utf-8' });
    res.end('400 Bad Request');
    return;
  }

  // API: Run tests
  if (pathname === '/api/run-tests') {
    handleRunTests(res);
    return;
  }

  // API: Get app version and status
  if (pathname === '/api/status') {
    let version = 'unknown';
    try {
      const vFile = fs.readFileSync(path.join(ASSETS_DIR, 'version.js'), 'utf8');
      const m = vFile.match(/APP_VERSION\s*=\s*['"]([^'"]+)['"]/);
      if (m) version = m[1];
    } catch (e) {}
    res.writeHead(200, { 'Content-Type': 'application/json' });
    res.end(JSON.stringify({ ok: true, version: version, timestamp: new Date().toISOString() }));
    return;
  }

  // Root -> Test Harness Dashboard
  if (pathname === '/' || pathname === '/index.html') {
    serveFile(res, path.join(TEST_ENV_DIR, 'index.html'), null, TEST_ENV_DIR);
    return;
  }

  // Direct app view (/app/ or /app/index.html) -> inject virtual environment bridge into HTML
  if (pathname === '/app/' || pathname === '/app/index.html') {
    serveFile(res, path.join(ASSETS_DIR, 'index.html'), (html) => {
      const injection = '\n<script src="/test-environment/sample-library.js"></script>' +
                        '\n<script src="/test-environment/mock-android-bridge.js"></script>\n';
      return html.replace(/<head>/i, '<head>' + injection);
    }, ASSETS_DIR);
    return;
  }

  // App asset files (/app/*)
  if (pathname.startsWith('/app/')) {
    const rel = pathname.slice('/app/'.length);
    const target = safeJoin(ASSETS_DIR, rel);
    serveFile(res, target, null, ASSETS_DIR);
    return;
  }

  // Test environment files (/test-environment/*)
  if (pathname.startsWith('/test-environment/')) {
    const rel = pathname.slice('/test-environment/'.length);
    const target = safeJoin(TEST_ENV_DIR, rel);
    serveFile(res, target, null, TEST_ENV_DIR);
    return;
  }

  // Fallback: check test-environment then assets (inline containment check for CodeQL)
  const relPath = pathname.replace(/^\/+/, '');
  const resolvedTest = path.resolve(TEST_ENV_DIR, relPath);
  if (resolvedTest.startsWith(TEST_ENV_DIR + path.sep) && !relPath.includes('\0')) {
    if (fs.existsSync(resolvedTest) && fs.statSync(resolvedTest).isFile()) {
      serveFile(res, resolvedTest, null, TEST_ENV_DIR);
      return;
    }
  }

  const resolvedApp = path.resolve(ASSETS_DIR, relPath);
  if (resolvedApp.startsWith(ASSETS_DIR + path.sep) && !relPath.includes('\0')) {
    if (fs.existsSync(resolvedApp) && fs.statSync(resolvedApp).isFile()) {
      serveFile(res, resolvedApp, null, ASSETS_DIR);
      return;
    }
  }

  res.writeHead(404, { 'Content-Type': 'text/plain' });
  res.end('404 Not Found');
});

function handleRunTests(res) {
  const testFiles = [
    'song-download.test.js',
    'playlist-records.test.js',
    'index-html.test.js',
    'playlist-editor.test.js',
    'song-memory.test.js',
    'settings-menu.test.js',
    'playlist-sheet.test.js',
    'playlist-picker.test.js',
    'spotify-home.test.js',
    'spotify-tabs.test.js',
    'player-app.test.js',
    'theme-extraction.test.js',
    'moon-sky.test.js',
    'song-backup.test.js',
    'playlist-share.test.js'
  ];

  let results = [];
  let pending = testFiles.length;

  testFiles.forEach(file => {
    const fullPath = path.join(TESTS_DIR, file);
    if (!fs.existsSync(fullPath)) {
      results.push({ file: file, ok: false, output: 'File not found' });
      if (--pending === 0) respond();
      return;
    }

    const child = spawn(process.execPath, [fullPath], { cwd: ROOT_DIR });
    let stdout = '';
    let stderr = '';
    child.stdout.on('data', d => { stdout += d.toString(); });
    child.stderr.on('data', d => { stderr += d.toString(); });
    child.on('close', code => {
      results.push({
        file: file,
        ok: code === 0,
        output: stdout.trim() || stderr.trim()
      });
      if (--pending === 0) respond();
    });
  });

  function respond() {
    res.writeHead(200, { 'Content-Type': 'application/json' });
    res.end(JSON.stringify({ ok: results.every(r => r.ok), results: results }));
  }
}

function start(port) {
  server.listen(port, () => {
    console.log('\n======================================================');
    console.log(' Moonlight PC Test Environment Server Running!');
    console.log(' Web Dashboard: http://localhost:' + port);
    console.log(' Direct App:    http://localhost:' + port + '/app/');
    console.log('======================================================\n');
  });

  server.on('error', (err) => {
    if (err.code === 'EADDRINUSE') {
      console.log('Port ' + port + ' is busy, trying ' + (port + 1) + '...');
      start(port + 1);
    } else {
      console.error('Server error:', err);
    }
  });
}

start(PORT);
