/*
 * Starts (or attaches to) the print-nats Java sidecar and hands {port, token} to the UI.
 * Shared by the Electron shell (Windows 10/11) and the NW.js 0.14.7 shell (Windows XP, Node 5) — so this file is
 * deliberately ES5-style: var/function, callbacks, no async/await, no destructuring, no default parameters.
 *
 *   launch({ javaPath, jarPath, dataDir, token?, onLog?, onReady?, exitWithParent?, cleanStale? },
 *          function (err, sidecar) { sidecar.port; sidecar.token; sidecar.stop(); })
 *   attach(dataDir, function (err, sidecar) { ... })   // sidecar already running as a Windows service
 */
'use strict';

var childProcess = require('child_process');
var crypto = require('crypto');
var fs = require('fs');
var http = require('http');
var path = require('path');

var READY_TIMEOUT_MS = 60000;
var MAX_RESTART_DELAY_MS = 30000;

function randomToken() {
  return crypto.randomBytes(24).toString('hex');
}

/** POST /v1/connected with the token — true when the sidecar answers 200. */
function ping(port, token, cb) {
  var req = http.request({
    host: '127.0.0.1', port: port, path: '/v1/connected', method: 'POST',
    headers: { Authorization: 'Bearer ' + token, 'Content-Type': 'application/json' },
  }, function (res) {
    res.resume();
    cb(res.statusCode === 200);
  });
  req.on('error', function () { cb(false); });
  req.setTimeout(3000, function () { req.abort(); });
  req.end('{}');
}

/**
 * Spawn `java -jar print-nats-desktop.jar`, wait for "READY port=N", restart it if it dies (backoff 1 s → 30 s).
 * The callback fires once: on the first READY, on failure to spawn, or when no READY came within READY_TIMEOUT_MS.
 * After a timeout the sidecar keeps being watched — a READY that comes later (or after a restart, on a new port)
 * goes to opts.onReady(sidecar), so the shell can still turn printing on instead of losing it for the session.
 *
 * opts.exitWithParent: the sidecar exits when this process dies (its stdin closes) — no orphan Java / nats-server
 * left behind when the shell is killed or crashes.
 * opts.cleanStale: first end a sidecar / nats-server an earlier session left running on this data dir (Windows).
 */
function launch(opts, cb) {
  var token = opts.token || randomToken();
  var args = ['-jar', opts.jarPath, '--port', String(opts.port || 0), '--token', token];
  if (opts.dataDir) args.push('--data-dir', opts.dataDir);
  if (opts.exitWithParent) args.push('--exit-with-parent', 'true');
  var child = null;
  var stopped = false;
  var delay = 1000;
  var reported = false;
  var stderrTail = '';
  var sidecar = {
    port: 0,
    token: token,
    stop: function () {
      stopped = true;
      if (child) killTree(child);
    },
  };

  function log(line) {
    if (opts.onLog) opts.onLog(line);
  }

  function start() {
    var buffered = '';
    child = childProcess.spawn(opts.javaPath, args, {
      stdio: [opts.exitWithParent ? 'pipe' : 'ignore', 'pipe', 'pipe'],
      windowsHide: true,
    });
    var timer = setTimeout(function () {
      if (!reported) {
        reported = true;
        var why = stderrTail.trim() ? '\n' + stderrTail.trim().split(/\r?\n/).slice(-3).join('\n') : '';
        cb(new Error('print-nats sidecar did not report READY within ' + READY_TIMEOUT_MS / 1000 + ' s' + why));
      }
    }, READY_TIMEOUT_MS);
    child.stdout.on('data', function (chunk) {
      buffered += chunk.toString();
      var m = /READY port=(\d+)/.exec(buffered);
      if (m) {
        clearTimeout(timer);
        sidecar.port = parseInt(m[1], 10);
        delay = 1000;
        buffered = '';
        if (!reported) {
          reported = true;
          cb(null, sidecar);
        } else if (opts.onReady) {
          log('print-nats sidecar READY on port ' + sidecar.port + ' (late, or after a restart)');
          opts.onReady(sidecar);
        }
      } else if (buffered.length > 8192) {
        buffered = buffered.slice(-256);
      }
    });
    child.stderr.on('data', function (chunk) {
      var text = chunk.toString();
      stderrTail = (stderrTail + text).slice(-2048);
      log(text);
    });
    child.on('error', function (e) {
      clearTimeout(timer);
      log('print-nats sidecar could not start: ' + e.message);
      if (!reported) {
        reported = true;
        cb(e);
      }
    });
    child.on('exit', function (code) {
      clearTimeout(timer);
      if (stopped) return;
      sidecar.port = 0;
      log('print-nats sidecar exited (' + code + '), restarting in ' + delay + ' ms');
      setTimeout(start, delay);
      delay = Math.min(delay * 2, MAX_RESTART_DELAY_MS);
    });
  }

  if (opts.cleanStale && opts.dataDir) {
    killStale(opts.dataDir, log, function () {
      if (!stopped) start();
    });
  } else {
    start();
  }
  return sidecar;
}

/** Stop the sidecar and what it started (the LAN nats-server) — on Windows child.kill() ends only the Java process. */
function killTree(child) {
  if (process.platform === 'win32' && child.pid) {
    try {
      childProcess.execFileSync('taskkill', ['/PID', String(child.pid), '/T', '/F'], {
        stdio: 'ignore',
        windowsHide: true,
        timeout: 5000,
      });
      return;
    } catch (e) {
      // already gone, or no taskkill — fall back below
    }
  }
  try {
    child.kill();
  } catch (e) {
    // already gone
  }
}

/**
 * Windows: end a sidecar (Java) and LAN nats-server left running by an earlier session of this shell — killed,
 * crashed, or Windows restarted mid-run. They hold this data dir's files and port 4222, and the new sidecar then
 * crash-loops and never reports READY. Matched by this data dir on their command line, so another app's Java, the
 * PrintNats Windows service (its own data dir) or another Windows user's copy are never touched. Best effort: always
 * calls back (no PowerShell, e.g. Windows XP → nothing is done).
 */
function killStale(dataDir, log, done) {
  if (process.platform !== 'win32') return done();
  var script =
    '$d = $env:PN_DATA_DIR.ToLower(); ' +
    "Get-CimInstance Win32_Process -Filter \"Name='javaw.exe' OR Name='java.exe' OR Name='nats-server.exe'\" | " +
    'Where-Object { $_.ProcessId -ne $PID -and $_.CommandLine -and $_.CommandLine.ToLower().Contains($d) } | ' +
    "ForEach-Object { Stop-Process -Id $_.ProcessId -Force -ErrorAction SilentlyContinue; $_.Name + ' ' + $_.ProcessId }";
  var env = {};
  for (var k in process.env) env[k] = process.env[k];
  env.PN_DATA_DIR = dataDir;
  childProcess.execFile(
    'powershell.exe',
    ['-NoProfile', '-NonInteractive', '-ExecutionPolicy', 'Bypass', '-Command', script],
    { env: env, windowsHide: true, timeout: 15000 },
    function (err, stdout) {
      var killed = String(stdout || '').trim();
      if (killed) {
        log('ended a print service left running by an earlier session: ' + killed.replace(/\r?\n/g, ', '));
        setTimeout(done, 800); // let Windows release the files and the port
      } else {
        if (err) log('stale print service check skipped: ' + err.message);
        done();
      }
    }
  );
}

/** Service mode: read <dataDir>/endpoint.json written by the sidecar and check it answers. */
function attach(dataDir, cb) {
  fs.readFile(path.join(dataDir, 'endpoint.json'), 'utf8', function (err, text) {
    if (err) return cb(err);
    var ep;
    try {
      ep = JSON.parse(text);
    } catch (e) {
      return cb(e);
    }
    ping(ep.port, ep.token, function (ok) {
      if (!ok) return cb(new Error('print-nats service not answering on port ' + ep.port));
      cb(null, { port: ep.port, token: ep.token, stop: function () {} });
    });
  });
}

/** Prefer an already-running Windows service; otherwise launch our own sidecar. */
function attachOrLaunch(opts, cb) {
  if (!opts.serviceDataDir) return launch(opts, cb);
  attach(opts.serviceDataDir, function (err, sidecar) {
    if (!err) return cb(null, sidecar);
    launch(opts, cb);
  });
}

module.exports = { launch: launch, attach: attach, attachOrLaunch: attachOrLaunch, ping: ping, randomToken: randomToken };
