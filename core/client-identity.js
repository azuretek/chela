// The client's identity, published to the gateway page.
//
// ONE script, TWO clients, the same shape as the client-context hook and the app
// frame inset: the script lives in spec/client-identity.json so the bytes the
// desktop runs and the bytes the phone runs are one copy. The desktop installs it
// from its preload at document start (the bytes come from main over a synchronous
// channel, the mechanism the pairing observer uses); the iOS client bundles the
// spec and installs it through a WKUserScript at the same moment.
//
// Read the spec's `why` for why the page may read this and why the version and
// commit are read out of the build version rather than stamped separately.

import spec from './spec/client-identity.json' with { type: 'json' };
import { parse, format } from './version.js';

/** The read-only global the page finds the identity on. */
export const CLIENT_IDENTITY_GLOBAL = spec.global;

/** The identity's fields, in the order the published object carries them. */
export const CLIENT_IDENTITY_FIELDS = spec.fields;

const COMMIT = /^[0-9a-f]{7,40}$/i;
const COUNT = /^\d+$/;

/**
 * Split a build version into the version a person reads and the commit it names.
 *
 *   `0.0.1-dev.440.eccfd0ca61`        -> `0.0.1-dev.440`, `eccfd0ca61`
 *   `1.0.1-dev.5.abc1234567.dirty`    -> `1.0.1-dev.5`, `abc1234567`, dirty
 *   `1.0.1`                          -> `1.0.1`, no commit
 *
 * The count stays in the version: it is what tells one dev build from the next,
 * and the Control UI shows the gateway's version the same way. An unreadable
 * string is returned as the version unchanged with no commit, rather than
 * dressed up as something it is not.
 *
 * @param {string} buildVersion
 * @returns {{version: string, commit: string|null, dirty: boolean}}
 */
export function splitBuildVersion(buildVersion) {
  const raw = buildVersion == null ? '' : String(buildVersion).trim();
  const parsed = parse(raw);
  if (!parsed || !parsed.prerelease) return { version: raw, commit: null, dirty: false };
  const ids = parsed.prerelease.split('.');
  let dirty = false;
  if (ids.length > 1 && ids[ids.length - 1] === 'dirty') {
    dirty = true;
    ids.pop();
  }
  let commit = null;
  if (ids.length >= 3 && COUNT.test(ids[ids.length - 2]) && COMMIT.test(ids[ids.length - 1])) {
    commit = ids.pop().toLowerCase();
  }
  return { version: format({ ...parsed, prerelease: ids.join('.') }), commit, dirty };
}

/**
 * The identity a client publishes, with its fields in the spec's order.
 *
 * @param {{product: string, client: string, buildVersion: string}} facts
 */
export function identityOf({ product, client, buildVersion }) {
  const { version, commit, dirty } = splitBuildVersion(buildVersion);
  const values = { client: String(client), commit, dirty, product: String(product), version };
  const identity = {};
  for (const field of spec.fields) identity[field] = values[field];
  return identity;
}

/**
 * The app as a push registration names it: its id, product name and version.
 *
 * What a phone adds to the registration it hands the gateway page as `client`,
 * so the gateway's Devices list can say "Núcleo app 0.0.1-dev.450 on iPhone".
 * The version is the identity's, so the commit and the dirty marker stay out;
 * core/fixtures/push-registration.json pins the cases every port asserts.
 *
 * @param {{client: string, product: string, version: string}} identity  what identityOf() made
 * @returns {{id: string, product: string, version: string}}
 */
export function registrationClient(identity) {
  return { id: String(identity.client), product: String(identity.product), version: String(identity.version) };
}

/** The injected script, exactly as the spec holds it. One copy, two engines. */
export function identitySource() {
  return spec.script.join('\n');
}

/** The script plus the call that hands it this client's identity. */
export function installation(identity) {
  return identitySource() + '(' + JSON.stringify(identity) + ');';
}

/** The global the Control UI keeps equal to its live connection's hello. */
export const GATEWAY_IDENTITY_GLOBAL = spec.gatewayGlobal;

/** The expression a client evaluates on the gateway page; it answers a JSON string, or 'null'. */
export function gatewayReadSource() {
  return spec.gatewayRead.join('\n');
}

/**
 * The gateway's live identity out of the read's answer, or null.
 *
 * @param {unknown} answer  what evaluating gatewayReadSource() returned
 * @returns {{product: string|null, version: string|null, commit: string|null, openclawVersion: string|null}|null}
 */
export function parseGatewayIdentity(answer) {
  if (typeof answer !== 'string') return null;
  let raw;
  try { raw = JSON.parse(answer); } catch { return null; }
  if (!raw || typeof raw !== 'object') return null;
  const s = (v) => (typeof v === 'string' && v ? v : null);
  const identity = { product: s(raw.product), version: s(raw.version), commit: s(raw.commit), openclawVersion: s(raw.openclawVersion) };
  return identity.version || identity.openclawVersion ? identity : null;
}
