// The Núcleo gateway release this client was last verified against: read the
// pin, check a proposed move, and write it.
//
// core/spec/gateway-release.json is the one owner of the pin, and this file is
// the logic over it. .github/workflows/gateway-release.yml runs it when Núcleo's
// release job reports that a release changed a file this client depends on, and
// opens the pull request that moves the pin. That pull request runs the whole
// client gate, and its merge ships a dev build because core/ ships
// (scripts/release/changes.mjs).
//
//   node scripts/release/gateway-release.mjs --tag <tag> --commit <sha> [--touched <json>] [--write] [--spec <file>]
//
// Refuses a malformed tag, a commit the tag does not name, and a release older
// than the pin, since a late dispatch must not move the pin backwards. A release
// equal to the pin is not an error: it reports changed=false and the workflow
// opens nothing. Writes GitHub Actions outputs (changed, tag, commit, previous)
// to $GITHUB_OUTPUT when it is set, and the pull request body to --body when
// given.

import fs from 'node:fs';
import path from 'node:path';
import { fileURLToPath, pathToFileURL } from 'node:url';

const HERE = path.dirname(fileURLToPath(import.meta.url));
export const ROOT = path.join(HERE, '..', '..');
export const SPEC_FILE = path.join(ROOT, 'core', 'spec', 'gateway-release.json');
export const NAMING_FILE = path.join(ROOT, 'core', 'spec', 'naming.json');

// v<major>.<minor>.<patch>, optionally -dev.<build>.<10 hex>: the two shapes
// Núcleo's release job publishes.
const TAG = /^v(\d+)\.(\d+)\.(\d+)(?:-dev\.(\d+)\.([0-9a-f]{10}))?$/;
const COMMIT = /^[0-9a-f]{40}$/;

/** The parts of a Núcleo release tag, or null when it is not one. */
export function parseTag(tag) {
  const m = TAG.exec(String(tag ?? ''));
  if (!m) return null;
  return {
    base: [Number(m[1]), Number(m[2]), Number(m[3])],
    build: m[4] === undefined ? null : Number(m[4]),
    short: m[5] ?? null,
  };
}

/**
 * Orders two release tags: negative when a is older. A dev build comes before
 * the full release of the same version, and dev builds of one version are
 * ordered by their build number.
 */
export function compareTags(a, b) {
  const x = parseTag(a);
  const y = parseTag(b);
  if (!x || !y) throw new Error('not a Núcleo release tag: ' + (!x ? a : b));
  for (let i = 0; i < 3; i++) {
    if (x.base[i] !== y.base[i]) return x.base[i] - y.base[i];
  }
  if (x.build === y.build) return 0;
  if (x.build === null) return 1;
  if (y.build === null) return -1;
  return x.build - y.build;
}

/**
 * What moving the pin to {tag, commit} does. Returns {changed, previous,
 * release}; throws with the reason when the move is refused.
 */
export function planBump(spec, { tag, commit }) {
  const parsed = parseTag(tag);
  if (!parsed) throw new Error('refusing ' + JSON.stringify(tag) + ': not a Núcleo release tag (v<version> or v<version>-dev.<build>.<sha>)');
  if (!COMMIT.test(String(commit ?? ''))) throw new Error('refusing ' + tag + ': the commit must be 40 lower-case hex characters, got ' + JSON.stringify(commit));
  if (parsed.short && !commit.startsWith(parsed.short)) {
    throw new Error('refusing ' + tag + ': it names commit ' + parsed.short + ' but the dispatch says ' + commit);
  }
  const previous = spec.release;
  const order = compareTags(tag, previous.tag);
  if (order < 0) {
    throw new Error('refusing ' + tag + ': it is older than the pin, ' + previous.tag + ', and the pin only moves forward');
  }
  if (order === 0) {
    if (commit !== previous.commit) {
      throw new Error('refusing ' + tag + ': the pin already names it at ' + previous.commit + ', and the dispatch says ' + commit);
    }
    return { changed: false, previous, release: previous };
  }
  return { changed: true, previous, release: { tag, commit } };
}

/** The spec with only its release moved, as the text the file holds. */
export function renderSpec(spec, release) {
  return JSON.stringify({ ...spec, release: { tag: release.tag, commit: release.commit } }, null, 2) + '\n';
}

/** The gateway repository, owner/name, from naming.json. */
export function gatewayRepo(naming = JSON.parse(fs.readFileSync(NAMING_FILE, 'utf8'))) {
  return naming.server.repo.owner + '/' + naming.server.repo.name;
}

/** The pull request body for a bump. */
export function prBody({ repo, previous, release, touched }) {
  const lines = [
    'Moves core/spec/gateway-release.json from ' + previous.tag + ' to [' + release.tag + '](https://github.com/' + repo + '/releases/tag/' + release.tag + '), commit ' + release.commit + '.',
    '',
    'That release changed files this client depends on, so this pull request runs the whole client gate against it, and merging it ships a dev build.',
  ];
  const files = Array.isArray(touched) ? touched.filter((p) => typeof p === 'string') : [];
  if (files.length) {
    lines.push('', 'Client contract files it changed since the release before it:', '');
    for (const f of files) lines.push('- ' + f);
  }
  lines.push('', 'Opened by .github/workflows/gateway-release.yml from Núcleo\'s release job.');
  return lines.join('\n') + '\n';
}

function args(argv) {
  const out = {};
  for (let i = 0; i < argv.length; i++) {
    const a = argv[i];
    if (a === '--write') out.write = true;
    else if (a.startsWith('--')) out[a.slice(2)] = argv[++i];
  }
  return out;
}

function main(argv) {
  const opts = args(argv);
  const file = opts.spec || SPEC_FILE;
  const spec = JSON.parse(fs.readFileSync(file, 'utf8'));
  const plan = planBump(spec, { tag: opts.tag, commit: opts.commit });
  let touched = [];
  if (opts.touched) {
    try { touched = JSON.parse(opts.touched); } catch { touched = []; }
  }
  if (plan.changed && opts.write) fs.writeFileSync(file, renderSpec(spec, plan.release));
  if (opts.body) fs.writeFileSync(opts.body, prBody({ repo: gatewayRepo(), previous: plan.previous, release: plan.release, touched }));
  const outputs = {
    changed: String(plan.changed),
    tag: plan.release.tag,
    commit: plan.release.commit,
    previous: plan.previous.tag,
  };
  const text = Object.entries(outputs).map(([k, v]) => k + '=' + v).join('\n') + '\n';
  if (process.env.GITHUB_OUTPUT) fs.appendFileSync(process.env.GITHUB_OUTPUT, text);
  process.stdout.write(text);
  if (!plan.changed) console.log('the pin already names ' + plan.release.tag + '; nothing to open');
}

if (process.argv[1] && import.meta.url === pathToFileURL(path.resolve(process.argv[1])).href) {
  try {
    main(process.argv.slice(2));
  } catch (err) {
    console.error(err.message);
    process.exit(1);
  }
}
