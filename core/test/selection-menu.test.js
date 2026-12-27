import test from 'node:test';
import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import vm from 'node:vm';
import {
  SELECTION_MENU_CASES,
  SELECTION_MENU_MESSAGE,
  SELECTION_TOOLBAR_MARKER,
  selectionMenuSource,
  systemMenuAllowed,
} from '../selection-menu.js';

const SPEC = JSON.parse(readFileSync(new URL('../spec/selection-menu.json', import.meta.url), 'utf8'));

test('every case in core/spec/selection-menu.json is answered the way the spec says', () => {
  assert.ok(SELECTION_MENU_CASES.length >= 5);
  for (const c of SELECTION_MENU_CASES) {
    assert.equal(systemMenuAllowed(c.report), c.systemMenu, c.name);
  }
});

function element(tag, attributes = {}, contentEditable = false) {
  return {
    nodeType: 1,
    tagName: tag.toUpperCase(),
    isContentEditable: contentEditable,
    getAttribute: (name) => attributes[name] ?? null,
    contains(other) { return other === this || (this.children ?? []).includes(other); },
  };
}

function page(runs = 1) {
  const listeners = {};
  const posted = [];
  let observer;
  const state = { active: null, anchor: null, toolbar: false };
  const document = {
    body: element('body'),
    get activeElement() { return state.active; },
    getSelection: () => ({ rangeCount: state.anchor ? 1 : 0, anchorNode: state.anchor }),
    querySelector: (selector) => (selector === SELECTION_TOOLBAR_MARKER && state.toolbar ? {} : null),
    addEventListener: (type, fn) => { (listeners[type] ??= []).push(fn); },
  };
  const window = {
    webkit: { messageHandlers: { [SELECTION_MENU_MESSAGE]: { postMessage: (body) => posted.push(JSON.parse(JSON.stringify(body))) } } },
  };
  const context = {
    window,
    document,
    setTimeout: (fn) => fn(),
    MutationObserver: class { constructor(fn) { observer = fn; } observe() {} },
  };
  vm.createContext(context);
  for (let i = 0; i < runs; i += 1) vm.runInContext(selectionMenuSource(), context);
  return {
    state,
    posted,
    fire: (type) => (listeners[type] ?? []).forEach((fn) => fn({})),
    mutate: () => observer([]),
  };
}

test('the script reports a chat passage under the page toolbar as not editable, with the toolbar up', () => {
  const p = page();
  assert.deepEqual(p.posted, [{ editable: false, toolbar: false }], 'one report at install');
  const text = { nodeType: 3, parentElement: element('p') };
  p.state.anchor = text;
  p.fire('selectionchange');
  assert.equal(p.posted.length, 1, 'an unchanged report is not posted again');
  p.state.toolbar = true;
  p.mutate();
  assert.deepEqual(p.posted.at(-1), { editable: false, toolbar: true });
  assert.equal(systemMenuAllowed(p.posted.at(-1)), false);
  p.state.toolbar = false;
  p.mutate();
  assert.deepEqual(p.posted.at(-1), { editable: false, toolbar: false });
});

test('the script reports the composer and every text field as editable', () => {
  const p = page();
  const composer = element('div', {}, true);
  p.state.anchor = { nodeType: 3, parentElement: composer };
  p.fire('selectionchange');
  assert.deepEqual(p.posted.at(-1), { editable: true, toolbar: false }, 'a contenteditable composer');

  const p2 = page();
  const field = element('textarea');
  const holder = element('div');
  holder.children = [field];
  p2.state.active = field;
  p2.state.anchor = holder;
  p2.fire('focusin');
  assert.deepEqual(p2.posted.at(-1), { editable: true, toolbar: false }, 'a focused textarea');

  const p3 = page();
  p3.state.active = element('input', { type: 'email' });
  p3.fire('focusin');
  assert.deepEqual(p3.posted.at(-1), { editable: true, toolbar: false }, 'a focused text input with no selection');
});

test('a selection in a reply while a field keeps focus is not editable', () => {
  const p = page();
  p.state.active = element('textarea');
  p.state.anchor = { nodeType: 3, parentElement: element('p'), contains: () => false };
  p.fire('selectionchange');
  assert.deepEqual(p.posted.at(-1), { editable: false, toolbar: false });
});

test('a checkbox or a button with focus is not an editable field', () => {
  const p = page();
  p.state.active = element('input', { type: 'checkbox' });
  p.fire('focusin');
  assert.deepEqual(p.posted.at(-1), { editable: false, toolbar: false });
});

test('the script is installed once however often it runs, and names the spec marker and message', () => {
  const source = selectionMenuSource();
  assert.ok(source.includes(JSON.stringify(SPEC.toolbarMarker).replaceAll('"', "'")));
  assert.ok(source.includes("'" + SPEC.messageName + "'"));
  const p = page(2);
  assert.equal(p.posted.length, 1, 'a second run installs nothing more');
  p.state.toolbar = true;
  p.mutate();
  assert.equal(p.posted.length, 2, 'one listener set, one report per change');
});
