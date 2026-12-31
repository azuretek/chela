// Parity is a contract, and this file is what makes it fail loudly (issue 208).
//
// core/spec/platforms.json is the one inventory of what the three clients share:
// every spec in core/spec/ and every fixture in core/fixtures/ is a behaviour, and
// each behaviour names the test that holds it on the desktop, on iOS and on
// Android. A proof is equal (the same kind of test against the same file) or
// equivalent (the platform does it its own way, and says what it substitutes). A
// platform with no proof yet is a gap, listed by name and linked to the parity
// issue, and a gap is never quiet: the moment a test on that platform reads the
// behaviour's file, the gap has to become a proof.
//
// The same contract holds the conventions: every rule in a CONVENTIONS.md names
// what holds it, and every test it names exists under that name.

import test from 'node:test';
import assert from 'node:assert';
import { existsSync, readdirSync, readFileSync, statSync } from 'node:fs';
import { fileURLToPath } from 'node:url';
import path from 'node:path';

const HERE = path.dirname(fileURLToPath(import.meta.url));
const REPO = path.join(HERE, '..', '..');
const INVENTORY_FILE = 'core/spec/platforms.json';
const ISSUE = 'https://github.com/azuretek/nucleo-client/issues/208';
const PLATFORMS = ['desktop', 'ios', 'android'];
const LABELS = { desktop: 'desktop', ios: 'iOS', android: 'Android' };
const CONVENTIONS = ['CONVENTIONS.md', 'core/ui/CONVENTIONS.md', '.github/workflows/CONVENTIONS.md'];

const read = (rel) => readFileSync(path.join(REPO, rel), 'utf8');
const exists = (rel) => existsSync(path.join(REPO, rel));
// The inventory writes an Android path with <package> for the Kotlin package
// directory, named once in dotted form, so the file carries no second spelling of
// a repository-shaped path for the naming guard to read as a stale repo name.
function inventory() {
  const raw = JSON.parse(read(INVENTORY_FILE));
  const dir = raw.platforms.android.package.replace(/\./g, '/');
  return JSON.parse(JSON.stringify(raw).split('<package>').join(dir));
}
const escape = (s) => s.replace(/[.*+?^${}()|[\]\\]/g, '\\$&');
// A behaviour whose file lists its own rules (a top-level `rules` array, as
// core/fixtures/attention.json does) is proven rule by rule: its entries are named
// <file>#<rule id>, and every other entry is named after its file alone.
const fileOf = (id) => id.split('#')[0];

function walk(rel) {
  if (!exists(rel)) return [];
  const out = [];
  for (const name of readdirSync(path.join(REPO, rel))) {
    const child = rel + '/' + name;
    if (statSync(path.join(REPO, child)).isDirectory()) out.push(...walk(child));
    else if (/\.(js|mjs|swift|kt)$/.test(name)) out.push(child);
  }
  return out.sort();
}

// The shared files, by behaviour name: a spec, a fixture, or both.
function shared() {
  const names = new Map();
  for (const [dir, key] of [['core/spec', 'spec'], ['core/fixtures', 'fixture']]) {
    for (const name of readdirSync(path.join(REPO, dir)).filter((n) => n.endsWith('.json'))) {
      const rel = dir + '/' + name;
      if (rel === INVENTORY_FILE) continue;
      const id = name.replace(/\.json$/, '');
      names.set(id, { ...names.get(id), [key]: rel });
    }
  }
  return names;
}

// Source with its comments taken out, so a file that only MENTIONS a fixture in a
// doc comment is not read as loading it. A line comment starts at a line's start
// or after a space, which leaves the // in a URL alone.
function uncommented(text) {
  return text.replace(/\/\*[\s\S]*?\*\//g, '').replace(/(^|\s)\/\/.*$/gm, '$1');
}

// Whether source text reads a shared file. A spec and a fixture often share a
// name (feed.json is both), so the directory is part of the match: the path
// itself (spec/x.json, fixtures/x.json), a path joined from the directory, or the
// loader that reads only that directory (loadSpec, BundledSpec.load, a bundled
// resource and a spec() helper for a spec; Fixtures.load and a bare load() for a fixture), or the
// Swift directory accessor (Fixtures.spec(), Fixtures.fixtures()) and the name. A file that
// names feed.json as a spec does not thereby load the feed fixture.
function names(raw, rel) {
  const text = uncommented(raw);
  const base = escape(path.basename(rel, '.json'));
  const spec = rel.startsWith('core/spec/');
  const dir = spec ? 'spec' : 'fixtures';
  const loaders = spec ? '(?:loadSpec|BundledSpec\\.load|(?<![\\w.])spec)' : '(?:Fixtures\\.load|(?<![\\w.])load|(?<![\\w.])fixture)';
  return [
    new RegExp('(?<![\\w-])' + dir + '/' + base + '\\.json\\b'),
    new RegExp('[\'"]' + dir + '[\'"]\\s*,\\s*[\'"]' + base + '\\.json[\'"]'),
    new RegExp(loaders + '\\(\\s*[\'"]' + base + '(?:\\.json)?[\'"]'),
    ...(spec ? [new RegExp('forResource:\\s*"' + base + '"')] : []),
    new RegExp('\\b' + dir + '\\(\\)\\s*\\.appendingPathComponent\\(\\s*"' + base + '\\.json"'),
  ].some((re) => re.test(text));
}

// Whether a file declares a test by this name, in its own language.
function declares(file, name) {
  const text = read(file);
  if (file.endsWith('.swift')) return new RegExp('\\bfunc ' + escape(name) + '\\s*\\(').test(text);
  if (file.endsWith('.kt')) return new RegExp('\\bfun ' + escape(name) + '\\s*\\(').test(text);
  return ['\'', '"', '`'].some((q) => text.includes('test(' + q + name + q) || text.includes('test(' + q + name.replace(/'/g, '\\\'') + q));
}

function proofsOf(behaviour, platform) {
  return behaviour[platform] || [];
}

test('every shared spec and fixture is in the inventory, and every entry is on disk', () => {
  const doc = inventory();
  const disk = shared();
  assert.ok(disk.size >= 30, 'the scan sees the shared files: ' + disk.size);
  const listed = Object.keys(doc.behaviours);
  for (const id of disk.keys()) assert.ok(listed.some((key) => fileOf(key) === id), id + ' is a shared spec or fixture with no entry in ' + INVENTORY_FILE);
  for (const id of listed) assert.ok(disk.has(fileOf(id)), INVENTORY_FILE + ' lists ' + id + ', which is neither in core/spec nor in core/fixtures');
  for (const [id, b] of Object.entries(doc.behaviours)) {
    assert.equal(typeof b.what, 'string', id + ' says what the behaviour is');
    for (const key of Object.keys(b)) assert.ok(key === 'what' || PLATFORMS.includes(key), id + ' carries an unknown key ' + key);
  }
});

test('every behaviour is proven on desktop, iOS and Android, or is a gap the parity issue names', () => {
  const doc = inventory();
  const gaps = new Map(doc.gaps.map((g) => [g.behaviour + '/' + g.platform, g]));
  assert.equal(gaps.size, doc.gaps.length, 'a gap is listed twice');
  const missing = [];
  for (const [id, b] of Object.entries(doc.behaviours)) {
    for (const platform of PLATFORMS) {
      const proven = proofsOf(b, platform).length > 0;
      const gap = gaps.get(id + '/' + platform);
      assert.ok(!(proven && gap), id + ' on ' + platform + ' has a proof and is still listed as a gap: take it off the gap list');
      if (!proven && !gap) missing.push(id + ' on ' + platform);
    }
  }
  assert.deepEqual(missing, [], 'no proof and no gap, so this platform has drifted out of the contract');
  for (const g of doc.gaps) {
    assert.ok(doc.behaviours[g.behaviour], 'a gap names a behaviour the inventory does not hold: ' + g.behaviour);
    assert.ok(PLATFORMS.includes(g.platform), 'a gap names an unknown platform: ' + g.platform);
    assert.equal(g.issue, ISSUE, g.behaviour + ' on ' + g.platform + ' is a gap with no link to the parity issue');
    assert.ok(typeof g.why === 'string' && g.why.length > 20, g.behaviour + ' on ' + g.platform + ' does not say why it is a gap');
  }
});

test('every named proof exists: its file, its test, and the spec or fixture it claims to load', () => {
  const doc = inventory();
  let count = 0;
  const problems = [];
  const check = (ok, message) => { if (!ok) problems.push(message); return ok; };
  for (const [id, b] of Object.entries(doc.behaviours)) {
    for (const platform of PLATFORMS) {
      const roots = [...doc.platforms[platform].tests, ...(platform === 'desktop' ? ['core/test'] : [])];
      for (const proof of proofsOf(b, platform)) {
        count++;
        const where = id + ' on ' + platform + ' (' + proof.file + ')';
        check(roots.some((r) => proof.file.startsWith(r + '/')), where + ': a proof lives in that platform\'s own tests');
        if (!check(exists(proof.file), where + ': the named test file does not exist')) continue;
        check(declares(proof.file, proof.test), where + ': there is no test named ' + proof.test);
        check(Array.isArray(proof.loads) && proof.loads.length > 0, where + ': a proof names what it loads');
        const text = read(proof.file);
        for (const file of proof.loads) {
          check(exists(file), where + ': it claims to load ' + file + ', which is not on disk');
          if (proof.through) {
            const src = read(proof.through.file);
            const stem = proof.through.symbol || path.basename(proof.through.file).replace(/\.(js|swift|kt)$/, '');
            check(new RegExp('(?<![\\w-])' + escape(stem) + '\\b').test(text), where + ': it does not use ' + stem + ', which it claims to read ' + file + ' through');
            if (proof.through.symbol) check(new RegExp('\\b' + escape(proof.through.symbol) + '\\b').test(src), where + ': ' + proof.through.file + ' does not hold ' + proof.through.symbol);
            check(names(src, file), where + ': ' + proof.through.file + ' does not read ' + file);
          } else {
            check(names(text, file), where + ': the proof does not load ' + file + ', the file it claims');
          }
        }
        if (platform === 'desktop' && proof.file.startsWith('core/test/')) {
          check(proof.runs, where + ': a core test is the desktop\'s proof only for a module the desktop runs itself, so it names that module in runs');
          const importers = doc.platforms.desktop.coreModules.flatMap(walk).filter((f) => read(f).includes(proof.runs.replace(/^core\//, 'core/')));
          check(importers.length > 0, where + ': nothing under ' + doc.platforms.desktop.coreModules.join(', ') + ' imports ' + proof.runs);
          check(new RegExp(escape(path.basename(proof.runs, '.js')) + '\\.js').test(text), where + ': the proof does not exercise ' + proof.runs);
        }
      }
    }
  }
  assert.deepEqual(problems, [], 'a proof the inventory names is not there');
  assert.ok(count >= 60, 'the inventory names its proofs: ' + count);
});

test('an equivalent proof names what it substitutes, and an equal one loads the behaviour\'s own files', () => {
  const doc = inventory();
  const disk = shared();
  for (const [id, b] of Object.entries(doc.behaviours)) {
    const own = new Set(Object.values(disk.get(fileOf(id)) || {}));
    for (const platform of PLATFORMS) {
      for (const proof of proofsOf(b, platform)) {
        const where = id + ' on ' + platform + ' (' + proof.file + ' ' + proof.test + ')';
        assert.ok(['equal', 'equivalent'].includes(proof.kind), where + ': a proof is equal or equivalent, never unmarked');
        if (proof.kind === 'equal') {
          for (const file of proof.loads) assert.ok(own.has(file), where + ': an equal proof loads the behaviour\'s own spec or fixture, not ' + file);
          assert.equal(proof.substitutes, undefined, where + ': an equal proof substitutes nothing');
        } else {
          assert.ok(typeof proof.substitutes === 'string' && proof.substitutes.length > 10, where + ': an equivalent proof says what it substitutes');
        }
      }
    }
  }
});

test('a gap is closed the moment a test on its platform reads the behaviour\'s file, so the list cannot go stale', () => {
  const doc = inventory();
  const disk = shared();
  for (const g of doc.gaps) {
    const files = Object.values(disk.get(fileOf(g.behaviour)) || {});
    const known = new Set((g.partial || []).map((p) => p.file));
    for (const p of g.partial || []) {
      assert.ok(exists(p.file), g.behaviour + ' on ' + g.platform + ': the partial test ' + p.file + ' does not exist');
      assert.ok(typeof p.why === 'string' && p.why.length > 10, p.file + ' is excused from ' + g.behaviour + ' without a reason');
      assert.ok(files.some((f) => names(read(p.file), f)), p.file + ' is listed as reading ' + g.behaviour + ' and does not, so the excuse is stale');
    }
    for (const file of doc.platforms[g.platform].tests.flatMap(walk)) {
      if (known.has(file)) continue;
      const text = read(file);
      assert.ok(!files.some((f) => names(text, f)), file + ' reads ' + files.join(' or ') + ', so ' + g.behaviour + ' on ' + g.platform + ' may have a proof now: list it in ' + INVENTORY_FILE + ' and take the gap off, or list the file as partial with why');
    }
  }
});

test('a behaviour that lists its rules is proven rule by rule, and every rule it lists has an entry', () => {
  const doc = inventory();
  const disk = shared();
  let ruled = 0;
  for (const [id, files] of disk) {
    const rules = Object.values(files).flatMap((file) => {
      const value = JSON.parse(read(file)).rules;
      return Array.isArray(value) ? value : [];
    });
    const keys = Object.keys(doc.behaviours).filter((key) => fileOf(key) === id);
    if (rules.length === 0) {
      assert.deepEqual(keys, [id], id + ' lists no rules, so it has one entry named after its file');
      continue;
    }
    ruled++;
    const wanted = rules.map((r) => {
      assert.equal(typeof r.id, 'string', id + ': every rule has an id');
      assert.equal(typeof r.what, 'string', id + '#' + r.id + ' says what the rule is');
      return id + '#' + r.id;
    });
    assert.deepEqual(keys.slice().sort(), wanted.slice().sort(), id + ' lists rules ' + wanted.join(', ') + ' and the inventory names ' + keys.join(', ') + ': each rule is one entry, and a rule without one is unproven');
  }
  assert.ok(ruled > 0, 'the scan sees a behaviour that lists its rules');
});

// A Held by line: `path` "test title" for a node test, `path` `name` for a Swift
// or Kotlin test, a bare `path` for a harness script. A rule held the same way on
// every client says "all platforms:"; any other names each platform, and a
// platform with nothing to name says "gap (#208)", which the inventory lists.
// A Kotlin path writes <package> for the app's package directory, as the
// inventory does, and for the same reason: the spelled-out directory reads as a
// repository name to desktop/test/naming.test.js.
const CITE = /`([\w./<>-]+\.(?:test\.js|swift|kt|mjs|js))`(?:\s+(?:"([^"]+)"|`(\w+)`))?/g;

function rules(doc) {
  const text = read(doc);
  const out = [];
  let current = null;
  for (const line of text.split('\n')) {
    if (line.startsWith('## ')) {
      current = { doc, rule: line.slice(3).trim(), starred: line.startsWith('## ★'), held: [] };
      out.push(current);
    } else if (current && line.startsWith('Held by:')) {
      current.held.push(line);
    }
  }
  return out.filter((r) => r.starred);
}

test('every rule in the conventions names what holds it, and every test it names exists', () => {
  const inv = inventory();
  const all = CONVENTIONS.flatMap(rules);
  assert.ok(all.length >= 14, 'the guard reads the rules: ' + all.length);
  const written = [];
  let cited = 0;
  for (const r of all) {
    const where = r.doc + ' "' + r.rule + '"';
    assert.equal(r.held.length, 1, where + ' has ' + r.held.length + ' Held by lines; every rule has exactly one');
    const line = r.held[0];
    const packageDir = inv.platforms.android.package.replace(/\./g, '/');
    for (const [, cite, title, name] of line.matchAll(CITE)) {
      const file = cite.split('<package>').join(packageDir);
      cited++;
      assert.ok(exists(file), where + ' names ' + file + ', which does not exist');
      if (title || name) assert.ok(declares(file, title || name), where + ': ' + file + ' has no test named ' + (title || name));
    }
    if (/^Held by: all platforms: /.test(line)) {
      assert.ok([...line.matchAll(CITE)].length > 0, where + ' is held on all platforms by nothing it names');
      continue;
    }
    const at = PLATFORMS.map((p) => [p, line.indexOf(LABELS[p] + ': ')]);
    for (const [p, i] of at) assert.ok(i > 0, where + ' does not say what holds it on ' + LABELS[p]);
    const sorted = at.slice().sort((a, b) => a[1] - b[1]);
    sorted.forEach(([p, i], k) => {
      const segment = line.slice(i, k + 1 < sorted.length ? sorted[k + 1][1] : undefined);
      const gap = /gap \(#208\)/.test(segment);
      const tests = [...segment.matchAll(CITE)].length;
      assert.ok(gap !== (tests > 0), where + ' on ' + LABELS[p] + ' names ' + (gap ? 'a test and a gap' : 'neither a test nor a gap'));
      if (gap) written.push(r.doc + '|' + r.rule + '|' + p);
    });
  }
  assert.ok(cited >= 30, 'the conventions name the tests that hold them: ' + cited);
  const listed = inv.ruleGaps.map((g) => {
    assert.equal(g.issue, ISSUE, g.rule + ' on ' + g.platform + ' is a gap with no link to the parity issue');
    return g.doc + '|' + g.rule + '|' + g.platform;
  });
  assert.deepEqual(written.sort(), listed.sort(), 'the gaps the conventions write and the rule gaps ' + INVENTORY_FILE + ' lists disagree');
});

test('the conventions state the equal-or-equivalent rule and point at the inventory', () => {
  const doc = read('CONVENTIONS.md');
  assert.match(doc, /^## ★ Parity:/m, 'CONVENTIONS.md states the parity rule');
  assert.ok(doc.includes(INVENTORY_FILE), 'the rule points at the inventory');
  assert.match(doc, /equivalent/, 'the rule says what an equivalent proof is');
});

// The merge gate runs the core tests in its js job, which is gated on which trees
// changed. A pull request that only removes an iOS or Android test, or only edits a
// conventions page, has to run this guard too, or removing a proof is green.
test('the merge gate runs this guard whenever a file it reads changes', () => {
  const ci = read('.github/workflows/ci.yml');
  const filter = /matches '([^']+)'; then parity=true; fi/.exec(ci);
  assert.ok(filter, 'ci.yml computes a parity output for the files this guard reads');
  const js = /matches '([^']+)'; then js=true; fi/.exec(ci);
  assert.ok(js, 'ci.yml computes the js output');
  const runs = (file) => new RegExp(filter[1]).test(file) || new RegExp(js[1]).test(file);
  const inv = inventory();
  assert.ok(runs(INVENTORY_FILE) && runs('core/test/platforms.test.js'), 'a change to the inventory or the guard runs the guard');
  for (const root of PLATFORMS.flatMap((p) => inv.platforms[p].tests)) assert.ok(runs(root + '/x'), 'a change under ' + root + ' does not run the guard');
  for (const doc of CONVENTIONS) assert.ok(runs(doc), 'a change to ' + doc + ' does not run the guard');
  assert.match(ci, /if: needs\.changes\.outputs\.js == 'true' \|\| needs\.changes\.outputs\.parity == 'true'/, 'the js job runs on a parity change');
  assert.match(ci, /parity: \$\{\{ steps\.filter\.outputs\.parity \}\}/, 'the changes job exports the parity output');
});
