// Catching up on withdrawn notifications: the Gateway withdrew a notification (it was
// read, answered or viewed elsewhere) and the push that would have cleared it here
// never arrived, because a background push can be dropped. So a shell asks the
// Gateway what it withdrew since it last asked (attention.withdrawals.since), on
// foreground, when its page's socket connects, when the page becomes visible and when
// any push arrives, and removes what is still on screen and was sent no later than
// the withdrawal, so a newer alert in the same thread stays.
//
// The page holds the one authenticated socket, so the request goes from the page:
// SCRIPT (core/spec/attention.json, withdrawals.script) is installed at document
// start, sends the request on the page's socket once its connect was answered, and
// posts each answer to the shell. Everything after that is here, as plain functions
// over plain values, so every platform reads one rule: which delivered notifications
// a page removes (withdrawn), what one answer does (readReply, step), and a whole
// catch-up per gateway origin (createCatchUp), one call in flight at a time. The desktop runs this module; the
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

/** How long a call may stay in flight before a trigger counts it lost and asks again. */
export const FLIGHT_MS = W.flightMs;

/** The error codes that leave an origin to be asked again on the next trigger. */
export const RETRY_CODES = Object.freeze([...W.retryCodes]);

/** The page script, as the spec holds it. */
export const SCRIPT = W.script;

const text = (value) => (typeof value === 'string' ? value : '');

/**
 * The statement a shell evaluates in the page to ask from `cursor` ('' is from the
 * start), naming `who` the cursor was issued for: the script reads from the start
 * instead when its socket is signed in as someone else.
 */
export function sinceStatement(cursor, who) {
  return 'window.' + GLOBAL + ' && window.' + GLOBAL + '.since(' + JSON.stringify(text(cursor)) + ', ' + JSON.stringify(text(who)) + ')';
}

const nonEmpty = (value) => typeof value === 'string' && value.length > 0;

/** A Gateway time: a finite number of milliseconds, or null. */
const time = (value) => (typeof value === 'number' && Number.isFinite(value) ? value : null);

/**
 * One withdrawal as the rules read it, or null: a string thread, only the non-empty
 * string tags, and the Gateway's time of the withdrawal (null when it sent none).
 */
function readWithdrawal(raw) {
  if (!raw || typeof raw !== 'object' || typeof raw.thread !== 'string') return null;
  const tags = Array.isArray(raw.tags) ? raw.tags.filter(nonEmpty) : [];
  if (!raw.thread && tags.length === 0) return null;
  return { thread: raw.thread, tags, at: time(raw.at) };
}

/**
 * What the script posted, read defensively because it comes from a page this app does
 * not own: a page of withdrawals, an error, or null for anything else (a page missing
 * its cursor, its completeness or its list is refused whole, so a half-read page
 * never moves the cursor).
 */
export function readReply(body) {
  if (!body || typeof body !== 'object') return null;
  const asked = text(body.asked);
  const who = text(body.who);
  if (body.type === 'page') {
    const p = body.payload;
    if (!p || typeof p !== 'object' || !Array.isArray(p.withdrawals)) return null;
    if (typeof p.cursor !== 'string' || typeof p.complete !== 'boolean') return null;
    return { kind: 'page', asked, who, withdrawals: p.withdrawals.map(readWithdrawal).filter(Boolean), cursor: p.cursor, complete: p.complete };
  }
  if (body.type === 'error') {
    const code = typeof body.code === 'string' ? body.code : null;
    return { kind: 'error', asked, who, code, retry: code !== null && RETRY_CODES.includes(code) };
  }
  // The page's own triggers: its socket's connect was answered, or it became visible.
  if (body.type === 'connected' || body.type === 'visible') return { kind: 'trigger', trigger: body.type };
  return null;
}

/**
 * Whether a notification sent at `shown` was sent no later than a withdrawal at
 * `at`, both Gateway times: one without a time was shown before the Gateway sent
 * them, so counts as earlier, and a withdrawal without one bounds nothing. The
 * device's own clock is never read, so its skew cannot remove a newer alert.
 */
export function notLater(shown, at) {
  const s = time(shown);
  const w = time(at);
  return s === null || w === null || s <= w;
}

/**
 * The delivered notifications `withdrawals` remove, in the order they are delivered:
 * one goes when a withdrawal names its thread or its tag and it was sent no later than
 * that withdrawal (notLater). An empty thread or tag matches nothing.
 */
export function withdrawn(delivered, withdrawals) {
  return delivered
    .filter((d) => withdrawals.some((w) => {
      const thread = nonEmpty(d.thread) && nonEmpty(w.thread) && d.thread === w.thread;
      const tag = nonEmpty(d.tag) && w.tags.some((t) => nonEmpty(t) && t === d.tag);
      return (thread || tag) && notLater(d.at, w.at);
    }))
    .map((d) => d.id);
}

/**
 * What one answer does, on the `round`th call of a catch-up (0 for the first):
 * the cursor to store, the cursor to ask from next (only while the page is not
 * complete, its cursor moved and the catch-up has rounds left), and whether this
 * origin is asked no more until the app is next started.
 */
export function step(reply, round, maxRounds = MAX_ROUNDS) {
  if (!reply || reply.kind === 'trigger') return { store: null, again: null, stop: false };
  if (reply.kind === 'error') return { store: null, again: null, stop: !reply.retry };
  const moved = reply.cursor !== '' && reply.cursor !== reply.asked;
  const again = !reply.complete && moved && round + 1 < maxRounds ? reply.cursor : null;
  return { store: reply.cursor, again, stop: false };
}

/**
 * One catch-up controller for a shell, per gateway origin.
 *
 *   store      { get(origin) -> { cursor, who }|null, set(origin, { cursor, who }), clear(origin) },
 *              the last cursor per origin and the signed-in who it was issued for
 *   delivered  () -> [{ id, thread, tag, at }], what is on screen now, with the Gateway time each was sent
 *   remove     (ids) -> void
 *   ask        (origin, cursor, who) -> void, evaluates sinceStatement(cursor, who) in that origin's page
 *   now        () -> ms, the clock a call's time in flight is measured on
 *
 * begin(origin) starts a catch-up from the stored cursor, unless the origin was
 * stopped or a call is already in flight, in which case one rerun is queued for when
 * it ends (a call in flight longer than flightMs is counted lost). receive(origin,
 * body) applies one answer, stores its cursor once the page is applied, and asks again
 * while there is more; a page's connected or visible trigger begins one. An answer for
 * a different who than the stored cursor's replaces that cursor, or clears it.
 */
export function createCatchUp({ store, delivered, remove, ask, maxRounds = MAX_ROUNDS, flightMs = FLIGHT_MS, now = Date.now }) {
  const stopped = new Set();
  const flights = new Map();
  const none = { removed: [], store: null, again: null, stop: false };

  function start(origin) {
    const mark = store.get(origin);
    flights.set(origin, { round: 0, since: now(), queued: false });
    ask(origin, mark ? mark.cursor : '', mark ? mark.who : '');
  }

  function begin(origin) {
    if (!nonEmpty(origin) || stopped.has(origin)) return false;
    const flight = flights.get(origin);
    if (flight && now() - flight.since < flightMs) {
      flight.queued = true;
      return false;
    }
    start(origin);
    return true;
  }

  function receive(origin, body) {
    if (!nonEmpty(origin) || stopped.has(origin)) return none;
    const reply = readReply(body);
    if (!reply) return none;
    if (reply.kind === 'trigger') {
      // A socket that just connected has nothing in flight: whatever was is lost or re-sent.
      if (reply.trigger === 'connected') flights.delete(origin);
      begin(origin);
      return none;
    }
    const flight = flights.get(origin);
    const round = flight ? flight.round : 0;
    const next = step(reply, round, maxRounds);
    const removed = reply.kind === 'page' ? withdrawn(delivered(), reply.withdrawals) : [];
    if (removed.length > 0) remove(removed);
    if (next.store !== null) {
      store.set(origin, { cursor: next.store, who: reply.who });
    } else {
      const mark = store.get(origin);
      if (mark && mark.who !== reply.who) store.clear(origin);
    }
    if (next.stop) {
      stopped.add(origin);
      flights.delete(origin);
    } else if (next.again !== null) {
      flights.set(origin, { round: round + 1, since: now(), queued: flight ? flight.queued : false });
      ask(origin, next.again, reply.who);
    } else {
      flights.delete(origin);
      if (flight && flight.queued) start(origin);
    }
    return { removed, ...next };
  }

  return { begin, receive, stopped: (origin) => stopped.has(origin), inFlight: (origin) => flights.has(origin) };
}
