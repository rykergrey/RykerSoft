# In-app updates are a product requirement

For every new Ryker app, including games and new ports, build the update path alongside Settings. Record it in the
project's AGENTS.md and release checklist so it travels with the source. Respect explicit scope and distribution
rules. Browser deployments and store-managed installs need their own refresh or store update path.

## User experience

- In Settings → About → App updates (or the app's equivalent), show the installed version, a manual check and a
  persistent switch for automatic startup checks, enabled by default. Keep startup checks asynchronous, quiet
  when current or offline, and easy to defer. Preserve manual checks when the switch is off.
- Show the new version, release notes, real progress or an indeterminate busy state, retry and a clear install
  action. Ask before installing. Protect drafts, recordings, preferences and projects across restart. Never
  uninstall to update. Respect the OS permission and installation prompts.
- Treat each platform separately. A dependency updater, a release link and the Hub's ability to install another
  app do not provide in-app installation. Report check-only or unsupported builds honestly.

## Delivery and verification

Use https://raw.githubusercontent.com/rykergrey/RykerSoft/main/registry.json for RykerSoft releases or retain
a working platform-specific signed feed. Match the exact package and the actual installed build. Check a strictly
higher Android versionCode or desktop platform version. A mobile-only release must never trigger a desktop upgrade.
Validate official HTTPS asset locations and SHA-256 before handing anything to an installer. Keep signing
identities stable. Verify Android package, build and signer, use private staging and Android's system installer.
For desktop, use a trusted installer or verified atomic replacement with rollback. Respect package managers and
read-only installs. Do not place secrets in clients or run arbitrary catalog commands.

Test current, newer, older, wrong package/platform, offline, corrupted downloads, permission denial, cancellation
and disabled automatic checks. Before shipping, exercise a signed upgrade preserving user data on each supported
platform and record untested cases. The first release needs an updater even before its catalog entry exists.
Follow the RykerSoft deployment skill for publishing. Implementing updates does not itself authorize publishing.

## Reusing the implementation

Copy the relevant source from `assets/updates/` into the app so releases build independently. Keep changes to
the shared implementation here and run its tests before distributing edits.

- Android uses AndroidX Core. Add the two permissions, private provider and paths from the example manifest.
  Call `AppUpdates.start(this)` from the launch activity after super.onCreate and `AppUpdates.open(activity)`
  from Settings. Capacitor apps register the included plugin before super.onCreate and call its open method
  with `registerPlugin<{ open(): Promise<void> }>('RykerUpdates').open()` only on Android. Rebuild the
  frontend and sync it into Android before making an APK. A native compile alone can contain stale web assets.
- Electron uses the main-process module. Bind it to the primary window only, pass a fixed catalog package name,
  and include the module and preload bridge in packaged builds. The renderer can open a native prompt only.
  Call `require('./ryker-updates.cjs').attach(mainWindow, 'com.example.app')` after window creation.
  The isolated preload should expose a zero-argument function using contextBridge that calls
  `ipcRenderer.send('ryker-open-updates')`. Keep installer paths and release URLs out of the renderer.
  Test the actual packaging format. Publish a distinct desktop version and checksum for each changed asset.
- Check every target's exact catalog package, asset filename, hash, version and signing identity before release.
  Older entries may lack hashes. Add verified hashes before attempting updates. Never bypass missing metadata.

## Repeatable checks

Run `node scripts/check-update-feed.cjs /path/to/registry.json com.example.app android windows linux` from
the skill directory, specifying only the platforms published for that package. This checks metadata for the
standard GitHub release layout. Verify actual downloads and installed builds separately. Run
`node --test assets/updates/ryker-updates.test.cjs` for Electron policy, integrity and replacement tests.
The portable Electron module expects a three-part version between hyphens in each asset filename, with an
optional v prefix, such as `example-v1.2.3-linux-x86_64.AppImage`. On Windows it targets the portable EXE.
For Setup installers, use the installer workflow from INFORMANT and publish its platform manifests.
