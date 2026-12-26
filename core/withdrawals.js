// Catching up on withdrawn notifications: the Gateway withdrew a notification (it was
// read, answered or viewed elsewhere) and the push that would have cleared it here
// never arrived, because a background push can be dropped. So a shell asks the
// Gateway what it withdrew since it last asked (attention.withdrawals.since), on
// foreground, on visibility and when any push arrives, and removes what is still on
// screen.
//
// The page holds the one authenticated socket, so the request goes from the page:
// SCRIPT (core/spec/attention.json, withdrawals.script) is installed at document
// start, sends the request on the page's socket once its connect was answered, and
// posts each answer to the shell. Everything after that is here, as plain functions
// over plain values, so every platform reads one rule: which delivered notifications
// a page removes (withdrawn), what one answer does (readReply, step), and a whole
// catch-up per gateway origin (createCatchUp). The desktop runs this module; the
// iPhone and Android ports prove the same cases (core/fixtures/withdrawals.json).

import spec from './spec/attention.json' with { type: 'json' };

const W = spec.withdrawals;

/** The Gateway method, the handler the script posts to, and the global it answers on. */
export const METHOD = W.method;
export const MESSAGE_NAME = W.messageName;
export const FALLBACK_HANDLER = W.fallbackHandler;
export const GLOBAL = W.global;

/** The most calls one catch-up makes, so a Gateway that never says complete is not asked forever. */
export const MAX_ROUNDS = W.maxRounds;

/** The error codes that leave an origin to be asked again on the next trigger. */
export const RETRY_CODES = Object.freeze([...W.retryCodes]);

/** The page script, as the spec holds it. */
export const SCRIPT = W.script;

/** The statement a shell evaluates in the page to ask from `cursor` ('' is from the start). */
export function sinceStatement(cursor) {
  return 'window.' + GLOBAL + ' && window.' + GLOBAL + '.since(' + JSON.stringify(typeof cursor === 'string' ? cursor : '') + ')';
}

const nonEmpty = (value) => typeof value === 'string' && value.length > 0;

/** One withdrawal as the rules read it, or null: a string thread, and only the non-empty string tags. */
function readWithdrawal(raw) {
  if (!raw || typeof raw !== 'object' || typeof raw.thread !== 'string') return null;
  const tags = Array.isArray(raw.tags) ? raw.tags.filter(nonEmpty) : [];
  if (!raw.thread && tags.length === 0) return null;
  return { thread: raw.thread, tags };
}

/**
 * What the script posted, read defensively because it comes from a page this app does
 * not own: a page of withdrawals, an error, or null for anything else (a page missing
 * its cursor, its completeness or its list is refused whole, so a half-read page
 * never moves the cursor).
 */
export function readReply(body) {
  if (!body || typeof body !== 'object') return null;
  const asked = typeof body.asked === 'string' ? body.asked : '';
  if (body.type === 'page') {
    const p = body.payload;
    if (!p || typeof p !== 'object' || !Array.isArray(p.withdrawals)) return null;
    if (typeof p.cursor !== 'string' || typeof p.complete !== 'boolean') return null;
    return { kind: 'page', asked, withdrawals: p.withdrawals.map(readWithdrawal).filter(Boolean), cursor: p.cursor, complete: p.complete };
  }
  if (body.type === 'error') {
    const code = typeof body.code === 'string' ? body.code : null;
    return { kind: 'error', asked, code, retry: code !== null && RETRY_CODES.includes(code) };
  }
  return null;
}

/**
 * The delivered notifications `withdrawals` remove, in the order they are delivered:
 * one goes when its thread is a withdrawn thread or its tag is one of a withdrawal's
 * tags. An empty thread or tag matches nothing.
 */
export function withdrawn(delivered, withdrawals) {
  const threads = new Set();
  const tags = new Set();
  for (const w of withdrawals) {
    if (nonEmpty(w.thread)) threads.add(w.thread);
    for (const t of w.tags) if (nonEmpty(t)) tags.add(t);
  }
  return delivered
    .filter((d) => (nonEmpty(d.thread) && threads.has(d.thread)) || (nonEmpty(d.tag) && tags.has(d.tag)))
    .map((d) => d.id);
}

/**
 * What one answer does, on the `round`th call of a catch-up (0 for the first):
 * the cursor to store, the cursor to ask from next (only while the page is not
 * complete, its cursor moved and the catch-up has rounds left), and whether this
 * origin is asked no more until the app is next started.
 */
export function step(reply, round, maxRounds = MAX_ROUNDS) {
  if (!reply) return { store: null, again: null, stop: false };
  if (reply.kind === 'error') return { store: null, again: null, stop: !reply.retry };
  const moved = reply.cursor !== '' && reply.cursor !== reply.asked;
  const again = !reply.complete && moved && round + 1 < maxRounds ? reply.cursor : null;
  return { store: reply.cursor, again, stop: false };
}

/**
 * One catch-up controller for a shell, per gateway origin.
 *
 *   store      { get(origin) -> string|null, set(origin, cursor) }, the last cursor per origin
 *   delivered  () -> [{ id, thread, tag }], what is on screen now
 *   remove     (ids) -> void
 *   ask        (origin, cursor) -> void, evaluates sinceStatement(cursor) in that origin's page
 *
 * begin(origin) starts a catch-up from the stored cursor, unless the origin was
 * stopped; receive(origin, body) applies one answer and asks again while there is more.
 */
export function createCatchUp({ store, delivered, remove, ask, maxRounds = MAX_ROUNDS }) {
  const stopped = new Set();
  const rounds = new Map();

  function begin(origin) {
    if (!nonEmpty(origin) || stopped.has(origin)) return false;
    rounds.set(origin, 0);
    ask(origin, store.get(origin) ?? '');
    return true;
  }

  function receive(origin, body) {
    if (!nonEmpty(origin) || stopped.has(origin)) return { removed: [], store: null, again: null, stop: false };
    const reply = readReply(body);
    const round = rounds.get(origin) ?? 0;
    const next = step(reply, round, maxRounds);
    const removed = reply && reply.kind === 'page' ? withdrawn(delivered(), reply.withdrawals) : [];
    if (removed.length > 0) remove(removed);
    if (next.store !== null) store.set(origin, next.store);
    if (next.stop) stopped.add(origin);
    if (next.again !== null) {
      rounds.set(origin, round + 1);
      ask(origin, next.again);
    }
    return { removed, ...next };
  }

  return { begin, receive, stopped: (origin) => stopped.has(origin) };
}
