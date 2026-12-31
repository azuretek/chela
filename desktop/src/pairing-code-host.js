// The desktop's side of pairing with a code (core/spec/pairing-code.json).
//
// Two pure pieces main.js wires to its own config and connect: `planPairing`
// reads a pasted code with the shared reader and says which gateway it pairs
// (one already at that address, or a new one), and `createPairingHandoff` holds
// the code's bootstrap token for that gateway's NEXT load only. The token is in
// memory alone: it is never written to the config or the secret store, never
// logged, and gone once one load has taken it or its expiry has passed.

import { readPairingCode, refusalMessage, copy } from '../../core/pairing-code.js';

/** The same gateway address, judged by origin and path, so a code for a gateway already in the list picks it. */
export function sameGatewayAddress(a, b) {
  try {
    const left = new URL(a);
    const right = new URL(b);
    const path = (u) => u.pathname.replace(/\/+$/, '');
    return left.origin === right.origin && path(left) === path(right);
  } catch {
    return false;
  }
}

/**
 * What a pasted code pairs.
 *
 * @returns {{error: string} | {gatewayId: (string|null), add: (null|{label: string, url: string}), host: string, token: string, expiresAtMs: (number|null)}}
 */
export function planPairing(gateways, text, nowMs) {
  const read = readPairingCode(text, nowMs);
  if (!read.ok) return { error: refusalMessage(read.reason) };
  const host = new URL(read.gatewayUrl).host;
  const existing = (gateways || []).find((g) => sameGatewayAddress(g.url, read.gatewayUrl));
  return {
    gatewayId: existing ? existing.id : null,
    add: existing ? null : { label: host, url: read.gatewayUrl },
    host,
    token: read.bootstrapToken,
    expiresAtMs: read.expiresAtMs,
  };
}

/** One bootstrap token per gateway, taken by its next load and never twice. */
export function createPairingHandoff() {
  const pending = new Map();
  return {
    put(gatewayId, token, expiresAtMs) {
      pending.set(gatewayId, { token, expiresAtMs });
    },
    take(gatewayId, nowMs) {
      const held = pending.get(gatewayId);
      pending.delete(gatewayId);
      if (!held) return null;
      if (held.expiresAtMs !== null && held.expiresAtMs <= nowMs) return null;
      return held.token;
    },
    has(gatewayId) {
      return pending.has(gatewayId);
    },
  };
}

export const pairingCodeCopy = copy;
