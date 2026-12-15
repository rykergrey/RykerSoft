#!/usr/bin/env node
// Run on the proposed registry before publishing. Uses local files only.
const { readFileSync } = require('node:fs');
const [file, packageName, ...targets] = process.argv.slice(2);
if (!file || !packageName || !targets.length)
  throw Error('Usage: node check-update-feed.cjs registry.json com.example.app android windows linux');
const catalog = JSON.parse(readFileSync(file, 'utf8'));
const entries = catalog.apps.filter(item => item.packageName === packageName);
if (entries.length !== 1) throw Error('Expected one exact package match');
const app = entries[0];
for (const target of targets) {
  const key = {android:'apk', windows:'exe', linux:'linux'}[target];
  if (!key) throw Error('Unknown platform ' + target);
  const url = new URL(app[key + 'Url']);
  if (url.origin !== 'https://github.com' || url.username || url.password || url.search || url.hash ||
      !/^\/rykergrey\/RykerSoft-APKs\/releases\/download\/[\w.-]+\/[\w.-]+$/.test(url.pathname))
    throw Error('Unexpected release URL for ' + target);
  if (!/^[a-f0-9]{64}$/i.test(app[key + 'Sha256'])) throw Error('Missing SHA-256 for ' + target);
  if (key === 'apk' && (!url.pathname.endsWith('.apk') || !Number.isSafeInteger(app.latestVersionCode) ||
      app.latestVersionCode <= 0)) throw Error('Invalid Android release');
  const version = key === 'apk' ? app.latestVersionName : url.pathname.split('/').pop().match(/\d+\.\d+\.\d+/)?.[0];
  if (!version) throw Error('Missing platform version for ' + target);
  console.log(packageName, target, version, 'metadata OK');
}
