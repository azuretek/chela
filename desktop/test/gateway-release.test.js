// The gateway release pin, held to its one owner.
//
// core/spec/gateway-release.json names the Núcleo release this client was last
// verified against, and the release train moves it: a Núcleo release that changes
// a file this client depends on sends a repository_dispatch, and
// .github/workflows/gateway-release.yml opens the pull request that bumps it
// through scripts/release/gateway-release.mjs. These tests hold the committed pin
// to its shape, the bump to its refusals (malformed, mismatched, backwards), the
// written file to changing nothing but the release, and the workflow to the event
// name the spec records.
//
// Run with: npm test

import test from 'node:test';
import assert from 'node:assert';
import fs from 'node:fs';
import os from 'node:os';
import path from 'node:path';
import { execFileSync } from 'node:child_process';
import { fileURLToPath } from 'node:url';

import {
  SPEC_FILE,
  compareTags,
  gatewayRepo,
  parseTag,
  planBump,
  prBody,
  renderSpec,
} from '../../scripts/release/gateway-release.mjs';

const HERE = path.dirname(fileURLToPath(import.meta.url));
const ROOT = path.join(HERE, '..', '..');
const SCRIPT = path.join(ROOT, 'scripts', 'release', 'gateway-release.mjs');
const WORKFLOW = path.join(ROOT, '.github', 'workflows', 'gateway-release.yml');
const SPEC_PATH = path.join(ROOT, 'core', 'spec/gateway-release.json');
const readSpec = () => JSON.parse(fs.readFileSync(SPEC_PATH, 'utf8'));

const PIN = { tag: 'v0.0.1-dev.201.19e144eec0', commit: '19e144eec036da00c52d6b49683bbd5ee98976bb' };
const NEXT = { tag: 'v0.0.1-dev.202.7345f9ce67', commit: '7345f9ce674999e8c6d48cee4ac701d91de3a6d4' };
const SPEC = { description: 'd', why: ['w'], event: 'nucleo-release', release: PIN };

test('the committed pin is a Núcleo release whose commit is the one its tag names', () => {
  assert.equal(path.resolve(SPEC_FILE), path.resolve(SPEC_PATH), 'the script reads the committed pin');
  const spec = readSpec();
  assert.ok(typeof spec.description === 'string' && spec.description.length > 0);
  assert.ok(Array.isArray(spec.why) && spec.why.length > 0);
  const parsed = parseTag(spec.release.tag);
  assert.ok(parsed, spec.release.tag + ' is not a Núcleo release tag');
  assert.match(spec.release.commit, /^[0-9a-f]{40}$/);
  if (parsed.short) assert.ok(spec.release.commit.startsWith(parsed.short), 'the commit is not the one the tag names');
  assert.deepStrictEqual(Object.keys(spec.release).sort(), ['commit', 'tag'], 'the release holds a tag and a commit and nothing else');
});

test('the gateway repository comes from naming.json, not from the pin', () => {
  assert.equal(gatewayRepo(), 'azuretek/nucleo');
  assert.ok(!('repo' in readSpec()), 'the pin must not carry a second copy of the gateway repository');
});

test('tags parse in both shapes Núcleo publishes, and nothing else does', () => {
  assert.deepStrictEqual(parseTag('v0.0.1-dev.201.19e144eec0'), { base: [0, 0, 1], build: 201, short: '19e144eec0' });
  assert.deepStrictEqual(parseTag('v1.2.3'), { base: [1, 2, 3], build: null, short: null });
  for (const bad of ['0.0.1', 'v0.0.1-dev.201', 'v0.0.1-dev.201.19E144EEC0', 'v0.0.1-dev.x.19e144eec0', '', null, 'v0.0.1-rc.1']) {
    assert.equal(parseTag(bad), null, JSON.stringify(bad) + ' must not parse');
  }
});

test('releases order by version, then a dev build before its full release, then by build number', () => {
  assert.ok(compareTags('v0.0.1-dev.201.19e144eec0', 'v0.0.1-dev.202.7345f9ce67') < 0);
  assert.ok(compareTags('v0.0.1-dev.999.aaaaaaaaaa', 'v0.0.1') < 0);
  assert.ok(compareTags('v0.0.1', 'v0.0.2-dev.1.aaaaaaaaaa') < 0);
  assert.ok(compareTags('v0.1.0', 'v0.0.9') > 0);
  assert.equal(compareTags('v0.0.1-dev.5.aaaaaaaaaa', 'v0.0.1-dev.5.bbbbbbbbbb'), 0);
});

test('a newer release moves the pin, the same one opens nothing, and the rest are refused with the reason', () => {
  assert.deepStrictEqual(planBump(SPEC, NEXT), { changed: true, previous: PIN, release: NEXT });
  assert.deepStrictEqual(planBump(SPEC, PIN), { changed: false, previous: PIN, release: PIN });
  assert.throws(() => planBump(SPEC, { tag: 'v0.0.1-dev.200.8f0cab314c', commit: '8f0cab314c' + '0'.repeat(30) }), /older than the pin/);
  assert.throws(() => planBump(SPEC, { tag: NEXT.tag, commit: 'a'.repeat(40) }), /names commit 7345f9ce67/);
  assert.throws(() => planBump(SPEC, { tag: PIN.tag, commit: '19e144eec0' + 'f'.repeat(30) }), /already names it/);
  assert.throws(() => planBump(SPEC, { tag: 'latest', commit: NEXT.commit }), /not a Núcleo release tag/);
  assert.throws(() => planBump(SPEC, { tag: NEXT.tag, commit: NEXT.commit.toUpperCase() }), /40 lower-case hex/);
});

test('writing the bump changes the release and leaves every other byte of the spec as it was', () => {
  const dir = fs.mkdtempSync(path.join(os.tmpdir(), 'gateway-release-'));
  const file = path.join(dir, 'gateway-release.json');
  const before = fs.readFileSync(SPEC_FILE, 'utf8').replace(/\r\n?/g, '\n');
  fs.writeFileSync(file, before);
  const spec = JSON.parse(before);
  const next = { tag: 'v99.0.0', commit: 'b'.repeat(40) };
  const out = execFileSync(process.execPath, [SCRIPT, '--tag', next.tag, '--commit', next.commit, '--write', '--spec', file], { encoding: 'utf8', env: { ...process.env, GITHUB_OUTPUT: '' } });
  assert.match(out, /^changed=true$/m);
  assert.match(out, new RegExp('^previous=' + spec.release.tag.replace(/\./g, '\\.') + '$', 'm'));
  const after = fs.readFileSync(file, 'utf8');
  assert.equal(after, renderSpec(spec, next));
  assert.deepStrictEqual({ ...JSON.parse(after), release: spec.release }, spec, 'only the release moved');
  assert.equal(before, renderSpec(spec, spec.release), 'the committed file is in the shape the bump writes, so a bump diff is the release lines alone');
  fs.rmSync(dir, { recursive: true, force: true });
});

test('a refused bump exits non-zero and leaves the file alone', () => {
  const dir = fs.mkdtempSync(path.join(os.tmpdir(), 'gateway-release-'));
  const file = path.join(dir, 'gateway-release.json');
  fs.writeFileSync(file, renderSpec(SPEC, PIN));
  assert.throws(
    () => execFileSync(process.execPath, [SCRIPT, '--tag', 'v0.0.0', '--commit', 'c'.repeat(40), '--write', '--spec', file], { encoding: 'utf8', stdio: 'pipe', env: { ...process.env, GITHUB_OUTPUT: '' } }),
    (err) => err.status === 1 && /older than the pin/.test(String(err.stderr)),
  );
  assert.equal(fs.readFileSync(file, 'utf8'), renderSpec(SPEC, PIN));
  fs.rmSync(dir, { recursive: true, force: true });
});

test('the pull request body links the release and names the contract files it changed', () => {
  const body = prBody({ repo: 'azuretek/nucleo', previous: PIN, release: NEXT, touched: ['ui/index.html', 7, 'src/gateway/auth.ts'] });
  assert.ok(body.includes('https://github.com/azuretek/nucleo/releases/tag/' + NEXT.tag));
  assert.ok(body.includes('- ui/index.html\n- src/gateway/auth.ts\n'));
  assert.ok(!body.includes('- 7'), 'a non-string entry in the dispatch is dropped');
  assert.ok(!/\u2014/.test(body));
});

test('the workflow listens for the event the spec records and opens its pull request with the app token', () => {
  const yml = fs.readFileSync(WORKFLOW, 'utf8').replace(/\r\n?/g, '\n');
  const types = /repository_dispatch:\n\s+types: \[([^\]]*)\]/.exec(yml);
  assert.ok(types, 'the workflow has no repository_dispatch trigger');
  assert.deepStrictEqual(types[1].split(',').map((s) => s.trim()), [readSpec().event]);
  assert.match(yml, /scripts\/release\/gateway-release\.mjs/);
  assert.match(yml, /actions\/create-github-app-token@/);
  // A dispatched value reaches a shell only through an env entry, never
  // interpolated into a script, where a crafted tag would be shell source.
  const lines = yml.split('\n');
  const offending = lines.filter((line) => /client_payload|\binputs\./.test(line) && !/^\s+[A-Z][A-Z0-9_]*: \$\{\{[^}]*\}\}\s*$/.test(line) && !/^\s*#/.test(line));
  assert.deepStrictEqual(offending, [], 'every line that reads the dispatch must be an env entry');
});
