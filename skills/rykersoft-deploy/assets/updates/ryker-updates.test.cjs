const test = require('node:test');
const assert = require('node:assert/strict');
const fs = require('node:fs/promises');
const { createHash } = require('node:crypto');
const { join } = require('node:path');
const { tmpdir } = require('node:os');
const { selectRelease, download, replace } = require('./ryker-updates.cjs');

const hash = createHash('sha256').update('new').digest('hex');
const root = 'https://github.com/rykergrey/RykerSoft-APKs/releases/download/example-v1.10.0/';
const item = { packageName: 'example', latestVersionName: '2.0.0', changelog: 'Android only',
  exeUrl: root + 'example-v1.10.0-win-x64.exe', exeSha256: hash,
  linuxUrl: root + 'example-v1.10.0-linux-x86_64.AppImage', linuxSha256: hash };
const select = (v, row = item, os = 'win32') => selectRelease({ apps: [row] }, 'example', v, os);

test('compares the selected platform, never mobile-only metadata', () => {
  assert.equal(select('1.10.0'), null);
  assert.equal(select('1.11.0'), null);
  assert.equal(select('1.9.9').notes, '');
  assert.equal(select('1.9.9', item, 'linux').url, item.linuxUrl);
  assert.equal(select('1.9.9', { ...item, latestVersionName: '1.10.0' }).notes, 'Android only');
});
test('rejects mismatched package, host, format and missing checksum', () => {
  for (const patch of [{packageName:'other'}, {exeUrl:item.linuxUrl}, {exeSha256:''},
    {exeUrl:item.exeUrl.replace('github.com', 'github.com.example.org')}]) {
    assert.throws(() => select('1.0.0', { ...item, ...patch }));
  }
});
test('download fails closed for corruption and untrusted redirects', async t => {
  const dir = await fs.mkdtemp(join(tmpdir(), 'updates-'));
  t.after(() => fs.rm(dir, {recursive:true, force:true}));
  const mock = t.mock.method(global, 'fetch', async () => new Response('bad'));
  await assert.rejects(download(select('1.0.0'), join(dir, 'bad'), () => {}), /Checksum/);
  mock.mock.mockImplementation(async () => Response.redirect('https://example.org/artifact'));
  await assert.rejects(download(select('1.0.0'), join(dir, 'redirect'), () => {}), /unavailable/);
  mock.mock.mockImplementation(async () => {throw Error('offline');});
  await assert.rejects(download(select('1.0.0'), join(dir, 'offline'), () => {}), /offline/);
});
test('two sequential Linux updates retain the previous executable and user data', async t => {
  const dir = await fs.mkdtemp(join(tmpdir(), 'updates-'));
  t.after(() => fs.rm(dir, {recursive:true, force:true}));
  const target = join(dir, 'Example App.AppImage');
  await fs.writeFile(target,'old');
  await fs.writeFile(join(dir, 'data'),'preserved');
  t.mock.method(global,'fetch', async () => new Response('new'));
  let restarts = 0;
  for (const before of ['old','new']) {
    const file = join(dir,'next');
    await download(select('1.0.0'), file, () => {});
    await replace(file, target, hash, false, () => restarts++);
    assert.equal(await fs.readFile(target + '.previous','utf8'), before);
    assert.equal(await fs.readFile(target,'utf8'),'new');
    assert.equal((await fs.stat(target)).mode & 0o777, 0o755);
  }
  assert.equal(restarts,2);
  assert.equal(await fs.readFile(join(dir,'data'),'utf8'),'preserved');
});

test('manual checks stay available with automatic checks off and cancel preserves the executable', async t => {
  const { EventEmitter } = require('node:events');
  const Module = require('node:module');
  const { attach } = require('./ryker-updates.cjs');
  const dir = await fs.mkdtemp(join(tmpdir(), 'updates-'));
  const target = join(dir, 'Example.AppImage');
  const previous = process.env.APPIMAGE;
  process.env.APPIMAGE = target;
  t.after(async () => {
    if (previous === undefined) delete process.env.APPIMAGE;
    else process.env.APPIMAGE = previous;
    await fs.rm(dir, {recursive:true, force:true});
  });
  await fs.writeFile(target, 'original');
  await fs.writeFile(join(dir, 'disable-startup-updates'), 'off');
  const prompts = [];
  const browser = new EventEmitter();
  browser.mainFrame = {};
  const win = {webContents:browser, isDestroyed:()=>false, setProgressBar:()=>{}};
  let spawnCount = 0;
  const fake = {
    app:{getPath:()=>dir, getVersion:()=> '1.0.0', isPackaged:true, quit:()=>spawnCount++},
    dialog:{ showMessageBox: async (_win, options) => {
      prompts.push(options);
      return {response: prompts.length === 1 ? 0 : 1, checkboxChecked:false};
    }}
  };
  const original = Module._load;
  t.mock.method(Module, '_load', function(name, ...rest) {
    return name === 'electron' ? fake : original.call(this, name, ...rest);
  });
  const requests = t.mock.method(global,'fetch',async url =>
      url === item.linuxUrl ? new Response('new') : Response.json({apps:[item]}));
  let startup;
  const timer = t.mock.method(global,'setTimeout', fn => { startup = fn; return {unref(){}}; });
  attach(win, 'example');
  timer.mock.restore();
  startup();
  browser.emit('ipc-message', {senderFrame:{}}, 'ryker-open-updates');
  assert.equal(requests.mock.callCount(), 0);
  browser.emit('ipc-message', {senderFrame: browser.mainFrame}, 'ryker-open-updates');
  for (let i=0; i<100 && (prompts.length<2 || (await fs.readdir(dir)).length>2); i++)
    await new Promise(resolve=>setTimeout(resolve, 5));
  assert.equal(requests.mock.callCount(), 2);
  assert.equal(prompts[1].buttons[0], 'Install and restart');
  assert.equal(spawnCount, 0);
  assert.equal(await fs.readFile(target, 'utf8'), 'original');
  assert.equal((await fs.readdir(dir)).length, 2);
});
