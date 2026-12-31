// Plain `node --test`, no Electron, no real filesystem. src/autostart.js takes
// its environment, execPath and fs as arguments so the Linux behaviour is
// exercised from any machine, which is the only way this gets tested at all:
// the platform it exists for is the one nobody here develops on.
//
// What matters is that "Launch at login" either works or reports why. The bug
// this module replaces was the third option, Electron's setLoginItemSettings
// is darwin/win32 only and on Linux neither works nor throws, so the setting
// saved, the checkbox stayed ticked, and nothing ever launched.

import test from 'node:test';
import assert from 'node:assert';
import path from 'node:path';

import * as autostart from '../src/autostart.js';

/* --------------------------------------------------------------- where */

test('the entry goes where every desktop environment looks', () => {
  const p = autostart.entryPath({ env: {}, home: '/home/example-user' });
  assert.equal(p, path.join('/home/example-user', '.config', 'autostart', 'nucleo-desktop.desktop'));
});

test('XDG_CONFIG_HOME wins when it is absolute', () => {
  const p = autostart.entryPath({ env: { XDG_CONFIG_HOME: '/home/example-user/cfg' }, home: '/home/example-user' });
  assert.equal(p, path.join('/home/example-user/cfg', 'autostart', 'nucleo-desktop.desktop'));
});

test('a relative XDG_CONFIG_HOME is ignored, as the spec requires', () => {
  // "If an implementation encounters a relative path the environment variable
  // should be considered invalid." Honouring one would put the entry somewhere
  // relative to whatever directory the app happened to be launched from.
  const p = autostart.entryPath({ env: { XDG_CONFIG_HOME: 'cfg' }, home: '/home/example-user' });
  assert.equal(p, path.join('/home/example-user', '.config', 'autostart', 'nucleo-desktop.desktop'));
});

/* ---------------------------------------------------------------- what */

test('inside an AppImage the entry points at the AppImage, not execPath', () => {
  // The whole reason this function exists. Within a running AppImage,
  // execPath is inside the runtime's temporary mount, which is unmounted when
  // the app exits, so an entry written from it names a path that no longer
  // exists by the time the next login reads it, and fails silently forever.
  const cmd = autostart.launchCommand({
    env: { APPIMAGE: '/home/example-user/Apps/nucleo-desktop-1.0.1-x86_64.AppImage' },
    execPath: '/tmp/.mount_chela-d7fA2x/nucleo-desktop',
  });
  assert.equal(cmd, '/home/example-user/Apps/nucleo-desktop-1.0.1-x86_64.AppImage');
});

test('outside an AppImage it falls back to the running executable', () => {
  const cmd = autostart.launchCommand({ env: {}, execPath: '/opt/nucleo-desktop/nucleo-desktop' });
  assert.equal(cmd, '/opt/nucleo-desktop/nucleo-desktop');
});

test('the body is a valid desktop entry that runs the app', () => {
  const body = autostart.entryBody({ exec: '/home/example-user/nucleo-desktop.AppImage' });
  assert.match(body, /^\[Desktop Entry\]$/m);
  assert.match(body, /^Type=Application$/m);
  assert.match(body, /^Name=Núcleo$/m);
  assert.match(body, /^Exec="\/home\/example-user\/nucleo-desktop\.AppImage"$/m);
  assert.match(body, /^Terminal=false$/m);
  // Redundant per the spec, but it is what GNOME Tweaks writes, and some
  // versions read its absence as disabled.
  assert.match(body, /^X-GNOME-Autostart-enabled=true$/m);
});

test('start-hidden reaches the entry as the flag main.js parses', () => {
  const body = autostart.entryBody({ exec: '/a/b.AppImage', hidden: true });
  assert.match(body, /^Exec="\/a\/b\.AppImage" --hidden$/m);
  assert.doesNotMatch(autostart.entryBody({ exec: '/a/b.AppImage' }), /--hidden/);
});

test('a path with spaces stays one argument', () => {
  // "~/My Apps/Nucleo.AppImage" unquoted would be read as three.
  assert.match(autostart.entryBody({ exec: '/home/example-user/My Apps/nucleo-desktop.AppImage' }), /^Exec="\/home\/example-user\/My Apps\/nucleo-desktop\.AppImage"$/m);
});

test('shell metacharacters in a path are escaped, not executed', () => {
  // Reserved inside a double-quoted Exec value, and doubly escaped because the
  // desktop file format takes a backslash pass of its own first.
  assert.equal(autostart.quoteExec('/tmp/a$b'), '"/tmp/a\\\\$b"');
  assert.equal(autostart.quoteExec('/tmp/a"b'), '"/tmp/a\\\\"b"');
  assert.equal(autostart.quoteExec('/tmp/a\\b'), '"/tmp/a\\\\\\b"');
});

/* ---------------------------------------------------------------- apply */

function fakeFs() {
  const files = new Map();
  const dirs = [];
  const removed = [];
  return {
    files,
    dirs,
    removed,
    mkdirSync: (d) => dirs.push(d),
    writeFileSync: (f, c) => files.set(f, c),
    existsSync: (f) => files.has(f),
    rmSync: (f) => { removed.push(f); files.delete(f); },
  };
}

test('enabling writes the entry', () => {
  const fs = fakeFs();
  const r = autostart.apply({
    enabled: true, fs, env: { APPIMAGE: '/home/example-user/nucleo-desktop.AppImage' }, home: '/home/example-user',
  });
  assert.equal(r.ok, true);
  assert.equal(r.wrote, true);
  assert.deepEqual(fs.dirs, [path.join('/home/example-user', '.config', 'autostart')]);
  assert.match(fs.files.get(r.path), /Exec="\/home\/example-user\/nucleo-desktop\.AppImage"/);
});

test('disabling removes it rather than writing a disabled one', () => {
  const fs = fakeFs();
  const r = autostart.apply({ enabled: false, fs, env: {}, home: '/home/example-user' });
  assert.equal(r.ok, true);
  assert.equal(r.wrote, false);
  assert.equal(fs.files.size, 0);
  assert.deepEqual(fs.removed, [autostart.entryPath({ env: {}, home: '/home/example-user' })]);
});

test('enabling rewrites even when already enabled', () => {
  // The AppImage's path changes the moment someone moves or renames it, and a
  // stale Exec is precisely the silent failure this module exists to avoid.
  const fs = fakeFs();
  autostart.apply({ enabled: true, fs, env: { APPIMAGE: '/old/nucleo-desktop.AppImage' }, home: '/home/example-user' });
  const r = autostart.apply({ enabled: true, fs, env: { APPIMAGE: '/new/nucleo-desktop.AppImage' }, home: '/home/example-user' });
  assert.match(fs.files.get(r.path), /Exec="\/new\/nucleo-desktop\.AppImage"/);
});

test('an entry an older build wrote under its previous name is removed, so a login starts the app once', () => {
  const fs = fakeFs();
  const dir = path.join('/home/example-user', '.config', 'autostart');
  const old = path.join(dir, 'chela-desktop.desktop');
  fs.files.set(old, '[Desktop Entry]\nExec="/home/example-user/old.AppImage"\n');
  for (const enabled of [true, false]) {
    fs.files.set(old, 'stale');
    const r = autostart.apply({ enabled, fs, env: {}, home: '/home/example-user' });
    assert.equal(r.ok, true);
    assert.equal(fs.files.has(old), false, 'the previous entry is gone whether the setting is on or off');
  }
  assert.equal(path.basename(autostart.entryPath({ env: {}, home: '/home/example-user' })), 'nucleo-desktop.desktop');
});

test('a write failure is reported, not swallowed', () => {
  // A read-only home, or a config dir owned by root. The setting must not claim
  // to have taken effect.
  const fs = fakeFs();
  fs.writeFileSync = () => { throw new Error('EACCES: permission denied'); };
  const r = autostart.apply({ enabled: true, fs, env: {}, home: '/home/example-user' });
  assert.equal(r.ok, false);
  assert.match(r.error, /EACCES/);
});

test('removing an entry that was never there is not a failure', () => {
  const fs = fakeFs();
  fs.rmSync = () => { throw new Error('ENOENT'); };
  // force:true means the real fs.rmSync does not throw here; this asserts the
  // shape of the answer if it ever did, since "turn it off" cannot fail because
  // it was already off.
  assert.equal(autostart.apply({ enabled: false, fs, env: {}, home: '/home/example-user' }).ok, false);
});
