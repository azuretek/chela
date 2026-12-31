// Read a pairing code: the gateway's own setup code, scanned from a QR code or
// pasted, into the Control UI address a client loads and the one-time bootstrap
// token it hands that page.
//
// core/spec/pairing-code.json owns the format, the refusals and the copy; this
// module is the desktop's reader and the reference the iOS and Android ports are
// proven against (core/fixtures/pairing-code.json). Pure, no platform in it: the
// caller supplies the clock, so an expiry can be tested without waiting for one.
//
// An answer never carries the input back, and a refusal names a reason rather
// than quoting what was refused, so a refusal can be shown or logged without the
// credential it was about.

import spec from './spec/pairing-code.json' with { type: 'json' };

const CODE = new RegExp(spec.codePattern);
const TOKEN = new RegExp(spec.tokenPattern);

/** The copy the shared settings page shows around a pairing code. */
export const copy = spec.copy;
export const reasons = spec.reasons;

function refuse(reason) {
  return { ok: false, reason };
}

/** base64url text to its UTF-8 string, or null when it is not base64url. */
function fromBase64Url(text) {
  if (!CODE.test(text) || text.length % 4 === 1) return null;
  const standard = text.replace(/-/g, '+').replace(/_/g, '/');
  const padded = standard + '='.repeat((4 - (standard.length % 4)) % 4);
  try {
    const binary = atob(padded);
    const bytes = Uint8Array.from(binary, (ch) => ch.charCodeAt(0));
    return new TextDecoder('utf-8', { fatal: true }).decode(bytes);
  } catch {
    return null;
  }
}

/**
 * The Control UI address for a gateway WebSocket address, or null when the
 * address is not one a client may load: ws or wss only, a host, no user name or
 * password. The scheme is the only thing that changes.
 */
export function controlUiUrl(wsUrl) {
  if (typeof wsUrl !== 'string') return null;
  let parsed;
  try {
    parsed = new URL(wsUrl);
  } catch {
    return null;
  }
  const scheme = spec.schemes[parsed.protocol.replace(/:$/, '')];
  if (!scheme || !parsed.hostname || parsed.username || parsed.password) return null;
  const port = parsed.port ? `:${parsed.port}` : '';
  const path = parsed.pathname === '/' ? '/' : parsed.pathname;
  return `${scheme}://${parsed.hostname}${port}${path}`;
}

/**
 * Read a pairing code or link.
 *
 * @param {string} input   what was scanned or pasted
 * @param {number} nowMs   the time to judge an expiry against
 * @returns {{ok: true, gatewayUrl: string, bootstrapToken: string, expiresAtMs: (number|null)} | {ok: false, reason: string}}
 */
export function readPairingCode(input, nowMs) {
  const trimmed = typeof input === 'string' ? input.trim() : '';
  if (!trimmed) return refuse(reasons.empty);
  if (trimmed.length > spec.maxLength) return refuse(reasons.invalid);
  const prefix = spec.linkPrefix;
  const code = trimmed.toLowerCase().startsWith(prefix) ? trimmed.slice(prefix.length) : trimmed;
  const text = fromBase64Url(code);
  if (text === null) return refuse(reasons.invalid);
  let payload;
  try {
    payload = JSON.parse(text);
  } catch {
    return refuse(reasons.invalid);
  }
  if (!payload || typeof payload !== 'object' || Array.isArray(payload)) return refuse(reasons.invalid);
  const gatewayUrl = controlUiUrl(payload.url);
  const token = payload.bootstrapToken;
  if (!gatewayUrl || typeof token !== 'string' || !TOKEN.test(token)) return refuse(reasons.invalid);
  let expiresAtMs = null;
  if (payload.expiresAtMs !== undefined) {
    if (typeof payload.expiresAtMs !== 'number' || !Number.isSafeInteger(payload.expiresAtMs)) {
      return refuse(reasons.invalid);
    }
    expiresAtMs = payload.expiresAtMs;
    if (expiresAtMs <= nowMs) return refuse(reasons.expired);
  }
  return { ok: true, gatewayUrl, bootstrapToken: token, expiresAtMs };
}

/** The message for a refusal, from the spec's copy. */
export function refusalMessage(reason) {
  return spec.copy.errors[reason] || spec.copy.errors.invalid;
}
