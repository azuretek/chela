// A notification comes from Núcleo, not from Electron or a browser (#193).
//
// On Windows the sender name and icon of a toast are not in the toast: Windows
// looks up the app's AppUserModelID and takes both from the Start menu shortcut
// that carries the same id. So three values have to be one value, and each one
// lives in a different plane:
//
//   1. the id the running app declares     src/main.js, app.setAppUserModelId(...)
//   2. electron-builder's appId            electron-builder.yml
//   3. the id stamped on the shortcut      electron-builder's NSIS template, from appId
//
// If any one of them drifts, Windows shows toasts under a generic name and icon
// (or drops them), and nothing on any other platform or in any other test says so.
// The owner of the value is core/spec/naming.json (clients.desktop.bundleId):
// main imports it, and this file asserts the two planes that cannot.
//
// Run with: cd desktop && npm test

import test from 'node:test';
import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import { createRequire } from 'node:module';
import path from 'node:path';
import { fileURLToPath } from 'node:url';

import * as naming from '../../core/naming.js';

const HERE = path.dirname(fileURLToPath(import.meta.url));
const DESKTOP = path.join(HERE, '..');
const MAIN = readFileSync(path.join(DESKTOP, 'src', 'main.js'), 'utf8');
const BUILDER = readFileSync(path.join(DESKTOP, 'electron-builder.yml'), 'utf8');
const code = (s) => s.replace(/\/\*[\s\S]*?\*\//g, '').replace(/^\s*\/\/.*$/gm, '');
const yaml = (re) => { const m = BUILDER.match(re); return m ? m[1].trim() : null; };

test('★ the AppUserModelID the app declares at runtime is electron-builder appId', () => {
  const calls = [...code(MAIN).matchAll(/app\.setAppUserModelId\(([^)]*)\)/g)].map((m) => m[1].trim());
  assert.deepEqual(calls, ['desktopClient.bundleId'], 'one call, reading the id from its owner rather than a literal');
  assert.match(MAIN, /import \{[^}]*\bdesktop as desktopClient\b[^}]*\} from '\.\.\/\.\.\/core\/naming\.js';/);
  assert.equal(yaml(/^appId: (.+)$/m), naming.desktop.bundleId, 'electron-builder.yml appId');
  assert.ok(!MAIN.includes(`'${naming.desktop.bundleId}'`), 'no second copy of the id in main.js');
});

test('the id is declared before the app shows a window or a notification', () => {
  const body = code(MAIN);
  const ready = body.indexOf('app.whenReady().then(');
  const declare = body.indexOf('app.setAppUserModelId(');
  const firstWindow = body.indexOf('createMainWindow()', ready);
  assert.ok(ready > 0, 'the ready handler exists');
  assert.ok(declare > ready, 'the id is declared inside the ready handler');
  assert.ok(firstWindow > declare, 'and before the first window is created there');
});

test('the installer creates the Start menu shortcut Windows reads the sender from', () => {
  assert.equal(yaml(/^ {2}createStartMenuShortcut: (.+)$/m), 'true');
  assert.equal(yaml(/^ {2}shortcutName: (.+)$/m), naming.product, 'the sender name a toast shows');
  assert.match(BUILDER, /^win:\n(?: {2}.*\n|\s*#.*\n|\n)*? {2}icon: build\/icon\.ico$/m, 'the shortcut icon is the app icon');
  assert.match(BUILDER, /^ {4}- target: nsis$/m, 'the Windows target is the NSIS installer this test reads the template of');
});

test('★ electron-builder stamps that shortcut with appId as its AppUserModelID', () => {
  // The third plane: the installed electron-builder template, which is where the
  // shortcut's id actually comes from. Read from the version the lockfile pins, so
  // an upgrade that stopped stamping it (or stamped something else) fails here
  // rather than on a reader's machine.
  const fromDesktop = createRequire(path.join(DESKTOP, 'package.json'));
  const builderPkg = fromDesktop.resolve('electron-builder/package.json');
  const libRoot = path.dirname(createRequire(builderPkg).resolve('app-builder-lib/package.json'));
  const installer = readFileSync(path.join(libRoot, 'templates', 'nsis', 'include', 'installer.nsh'), 'utf8');
  const target = readFileSync(path.join(libRoot, 'out', 'targets', 'nsis', 'NsisTarget.js'), 'utf8');
  assert.match(installer, /CreateShortCut "\$newStartMenuLink"/, 'the template creates the Start menu shortcut');
  assert.match(installer, /WinShell::SetLnkAUMI "\$newStartMenuLink" "\$\{APP_ID\}"/, 'and stamps it with APP_ID');
  assert.match(target, /APP_ID: appInfo\.id\b/, 'APP_ID is the app id');
  // The app id is the platform block's appId when it has one, else the top-level
  // one. So the top-level appId is the shortcut's id only while no platform block
  // overrides it, and that is asserted too.
  const appInfo = readFileSync(path.join(libRoot, 'out', 'appInfo.js'), 'utf8');
  assert.match(appInfo, /get id\(\) \{[\s\S]{0,300}\[this\.platformSpecificOptions, this\.info\.config\][\s\S]{0,200}options\.appId/, 'the app id is the platform block appId, else the top-level appId');
  assert.deepEqual(BUILDER.match(/^\s+appId:.*$/gm) || [], [], 'no platform block overrides appId');
});
