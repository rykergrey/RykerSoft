'use strict';
const fs = require('node:fs/promises');
const path = require('node:path');
const crypto = require('node:crypto');
const { spawn } = require('node:child_process');
const feed = 'https://raw.githubusercontent.com/rykergrey/RykerSoft/main/registry.json';

function selectRelease(catalog, packageName, current, platform) {
  const item = catalog.apps.find(row => row.packageName === packageName);
  if (!item) throw Error('This app is missing from the release catalog.');
  const key = platform === 'win32' ? 'exe' : 'linux';
  const url = item[key + 'Url'];
  const hash = item[key + 'Sha256'];
  const asset = /^https:\/\/github\.com\/rykergrey\/RykerSoft-APKs\/releases\/download\/[\w.-]+\/([\w.-]+)$/.exec(url);
  if (!asset || !asset[1].endsWith(key === 'exe' ? '.exe' : '.AppImage')) throw Error('No compatible download.');
  const version = /-v?(\d+\.\d+\.\d+)-/.exec(asset[1])?.[1];
  if (!version || !/^\d+\.\d+\.\d+$/.test(current)) throw Error('Cannot compare release versions.');
  const parts = current.split('.').map(Number);
  const difference = version.split('.').map((v, i) => Number(v) - parts[i]).find(n => n !== 0);
  if (!(difference > 0)) return null;
  if (!/^[a-f0-9]{64}$/i.test(hash)) throw Error('The update has no verified checksum.');
  return { url, version, hash: hash.toLowerCase(), notes: version === item.latestVersionName
    ? (item.changelog || '').replaceAll(' | ', '\n') : '' };
}

async function download(release, file, progress) {
  const signal = AbortSignal.timeout(600000);
  let url = release.url;
  let response;
  for (let i = 0; i < 5; i++) {
    response = await fetch(url, { redirect: 'manual', signal });
    if (response.status === 200) break;
    const next = response.headers.get('location');
    if (!next || response.status < 300 || response.status >= 400 ||
        !/^https:\/\/(?:release-assets|objects)\.githubusercontent\.com\//.test(next)) throw Error('Download unavailable.');
    url = next;
  }
  if (response.status !== 200) throw Error('Too many redirects.');
  const digest = crypto.createHash('sha256');
  const size = Number(response.headers.get('content-length'));
  const out = await fs.open(file, 'wx', 0o600);
  let count = 0;
  try {
    for await (const chunk of response.body) {
      count += chunk.length;
      if (count > 1024 ** 3) throw Error('Unexpected download size.');
      digest.update(chunk);
      await out.writeFile(chunk);
      progress(size ? count / size : 2);
    }
    if (digest.digest('hex') !== release.hash) throw Error('Checksum mismatch. Installation stopped.');
    await out.sync();
  } finally { await out.close(); }
}

// Portable launchers lock the outer EXE until the Electron process has exited.
// All paths are passed as data. The helper checks the file again before replacement.
const replacePortable = `
$ErrorActionPreference = 'Stop'
$dest = $env:RYKER_DEST
$next = $env:RYKER_NEXT
$backup = $next + '.previous'
Wait-Process -Id $env:RYKER_PID -Timeout 120 -ErrorAction SilentlyContinue
if (Get-Process -Id $env:RYKER_PID -ErrorAction SilentlyContinue) { exit 1 }
for ($i=0; $i -lt 60; $i++) {
  try {
    if ((Get-FileHash -LiteralPath $next -Algorithm SHA256).Hash -ne $env:RYKER_HASH) { exit 1 }
    [IO.File]::Replace($next, $dest, $backup)
    break
  } catch { Start-Sleep -Milliseconds 500 }
}
if ([IO.File]::Exists($next)) { exit 1 }
try { Start-Process -FilePath $dest }
catch { [IO.File]::Replace($backup, $dest, $null); Start-Process -FilePath $dest }
`;

async function replace(file, target, hash, windows, quit) {
  if (windows) {
    const exe = path.join(process.env.SystemRoot, 'System32', 'WindowsPowerShell', 'v1.0', 'powershell.exe');
    const child = spawn(exe, ['-NoProfile', '-NonInteractive', '-Command', replacePortable], {
      detached: true, stdio: 'ignore', env: { ...process.env, RYKER_PID: String(process.pid),
        RYKER_DEST: target, RYKER_NEXT: file, RYKER_HASH: hash }
    });
    await new Promise((resolve, reject) => child.once('spawn', resolve).once('error', reject));
    child.unref();
    quit();
    return;
  }
  await fs.chmod(file, 0o755);
  // Keep exactly one previous executable. Never follow a symlink at the backup path.
  const backup = file + '.previous';
  await fs.link(target, backup);
  try {
    await fs.rename(backup, target + '.previous');
    await fs.rename(file, target);
  } finally { await fs.rm(backup, { force: true }); }
  quit();
}

function attach(win, packageName) {
  const { app, dialog } = require('electron');
  const windows = process.platform === 'win32';
  const target = windows ? process.env.PORTABLE_EXECUTABLE_FILE : process.env.APPIMAGE;
  const disabled = path.join(app.getPath('userData'), 'disable-startup-updates');
  const automatic = () => !require('node:fs').existsSync(disabled);
  let busy = false;
  let manualPending = false;
  async function check(manual) {
    if (win.isDestroyed() || (!manual && !automatic())) return;
    if (busy) { if (manual) manualPending = true; return; }
    busy = true;
    let file;
    const version = app.getVersion();
    try {
      if (!app.isPackaged || !target || !path.isAbsolute(target) ||
          !['linux', 'win32'].includes(process.platform)) {
        if (manual) await dialog.showMessageBox(win, { message: 'Installed ' + version,
          detail: 'Use the Windows portable build or Linux AppImage for in-app updates. For managed packages use your package manager.' });
        return;
      }
      let release, detail;
      try {
        const r = await fetch(feed, { redirect: 'error', signal: AbortSignal.timeout(20000) });
        if (!r.ok) throw Error();
        release = selectRelease(await r.json(), packageName, version, process.platform);
        detail = release ? 'Available ' + release.version + '\n\n' + release.notes : 'You’re up to date.';
      } catch { detail = 'Couldn’t verify the release catalog. Check your connection and try again.'; }
      manual = manual || manualPending;
      manualPending = false;
      if ((!manual && !release) || win.isDestroyed()) return;
      const choice = await dialog.showMessageBox(win, {
        title: 'App updates', message: 'Installed ' + version, detail,
        checkboxLabel: 'Check automatically at startup', checkboxChecked: automatic(),
        buttons: release ? ['Download update', 'Later'] : ['Close'], cancelId: release ? 1 : 0
      });
      if (choice.checkboxChecked) await fs.rm(disabled, { force: true });
      else await fs.writeFile(disabled, 'off');
      if (!release || choice.response !== 0) return;
      if (!(await fs.lstat(target)).isFile()) throw Error('Open the original portable app to update it.');
      file = target + '.' + crypto.randomUUID() + '.new';
      win.setProgressBar(2);
      await download(release, file, value => { if (!win.isDestroyed()) win.setProgressBar(value); });
      if (win.isDestroyed()) return;
      win.setProgressBar(-1);
      const ready = await dialog.showMessageBox(win, { message: 'Version ' + release.version + ' verified',
        detail: 'Save your work before restarting.', buttons: ['Install and restart', 'Cancel'], cancelId: 1 });
      if (ready.response !== 0 || win.isDestroyed()) return;
      await replace(file, target, release.hash, windows, () => {
        file = undefined;
        if (!windows) app.relaunch({ execPath: target, args: [] });
        app.quit();
      });
    } catch (error) {
      if (!win.isDestroyed()) await dialog.showMessageBox(win, { type: 'error',
        message: 'Couldn’t complete the update', detail: error.message });
    } finally {
      if (file) await fs.rm(file, { force: true }).catch(() => {});
      if (!win.isDestroyed()) win.setProgressBar(-1);
      busy = false;
      manualPending = false;
    }
  }
  win.webContents.on('ipc-message', (event, channel) => {
    if (channel === 'ryker-open-updates' && event.senderFrame === win.webContents.mainFrame) void check(true);
  });
  setTimeout(() => void check(false), 4500).unref();
}
module.exports = { attach, selectRelease, download, replace };
