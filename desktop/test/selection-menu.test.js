// The selection menu, at the desktop's half: nothing to hold back.
//
// The phones draw a system menu the moment text is selected (iOS's edit menu, Android's
// floating toolbar), and core/spec/selection-menu.json is how they keep it from being
// drawn over the Control UI's own selection toolbar. Electron draws no menu on a
// selection at all: the only menu the desktop shows over the page is the one
// attachContextMenu builds on an explicit right-click, and that one keeps Paste for an
// editable field. So the desktop installs nothing, and these tests hold the two facts
// that make that true in the source, the way app-frame-inset.test.js holds its wires.

import test from 'node:test';
import assert from 'node:assert';
import { readFileSync, readdirSync } from 'node:fs';
import path from 'node:path';
import { fileURLToPath } from 'node:url';

const HERE = path.dirname(fileURLToPath(import.meta.url));
const SRC = path.join(HERE, '..', 'src');
const SPEC = JSON.parse(readFileSync(path.join(HERE, '..', '..', 'core', 'spec', 'selection-menu.json'), 'utf8'));

function stripComments(src) {
  return src
    .replace(/\/\*[\s\S]*?\*\//g, '')
    .replace(/(^|[^:])\/\/.*$/gm, '$1');
}

function sources() {
  return readdirSync(SRC)
    .filter((name) => /\.(c?js|mjs)$/.test(name))
    .map((name) => [name, stripComments(readFileSync(path.join(SRC, name), 'utf8'))]);
}

test('★ a selection opens no system menu on the desktop; only a right-click does, and an editable field keeps Paste', () => {
  const main = stripComments(readFileSync(path.join(SRC, 'main.js'), 'utf8'));
  const attach = main.match(/function attachContextMenu\(wc\) \{[\s\S]*?\n\}/);
  assert.ok(attach, 'main.js still builds its page menu in attachContextMenu');
  assert.match(attach[0], /wc\.on\('context-menu'/, 'the page menu opens on the context-menu event, an explicit right-click');
  assert.match(attach[0], /if \(isEditable \|\| selectionText\)/, 'it offers the edit roles for an editable field');
  assert.match(attach[0], /role: 'paste'/, 'and Paste is one of them');

  for (const [name, src] of sources()) {
    assert.doesNotMatch(src, /selectionchange|'select-text'|selection-menu/, name + ' opens nothing on a selection');
  }
  // The cases the phones answer: every one that keeps the system menu is an editable field
  // or a selection the page draws no toolbar for, and the desktop draws no menu for either
  // until the right-click above, so there is no second menu to hold back.
  assert.ok(SPEC.cases.some((c) => c.report && c.report.toolbar && !c.report.editable && c.systemMenu === false));
});
