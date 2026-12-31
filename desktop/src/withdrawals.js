// Catching up on withdrawn notifications on the desktop (core/withdrawals.js).
//
// The desktop registers no native push: the Control UI raises its own notifications
// from the Gateway's live attention.notify events, and this app shows them
// (src/attention.js). A notification the Gateway withdrew while the window was away
// can still be on screen, so on focus, on show, when the page's socket connects or the
// page becomes visible, and when the page raises a new one, main asks the page to call
// attention.withdrawals.since with the cursor stored for the gateway's origin, closes
// the notifications whose tag was withdrawn and stores the cursor it got back, with who
// it was issued for. A desktop notification has a tag and no thread, which the shared
// rule matches by its tag alone, and no Gateway time (the page raises it through the
// web Notification API, which carries none), so it counts as sent before any
// withdrawal of its tag.
//
// Platform-free and Electron-free, so node --test drives it with stand-ins
// (test/withdrawals.test.js); main supplies the page, the file and the center.

import fs from 'node:fs';
import path from 'node:path';
import { createCatchUp, sinceStatement, SCRIPT, FALLBACK_HANDLER } from '../../core/withdrawals.js';

/** The channels the preload uses: the script, synchronously at document start, and each answer. */
export const SCRIPT_CHANNEL = 'withdrawals:script';
export const REPORT_CHANNEL = 'withdrawals:report';
export const INJECTED_CHANNEL = 'withdrawals:injected';

/** What the preload installs: the shared script, and the global it exposes for the script to post to. */
export function injection() {
  return { script: SCRIPT, handler: FALLBACK_HANDLER };
}

/** The largest answer read: 500 withdrawals with their tags fit many times over. */
export const MAX_REPORT_BYTES = 4 * 1024 * 1024;

/** One answer as the preload forwards it (JSON text), or null. */
export function readReport(json) {
  if (typeof json !== 'string' || json.length === 0 || json.length > MAX_REPORT_BYTES) return null;
  try {
    const body = JSON.parse(json);
    return body && typeof body === 'object' ? body : null;
  } catch {
    return null;
  }
}

/** One stored entry as the controller reads it: { cursor, who }, a bare cursor from an older build as who '', or null. */
function readMark(value) {
  if (typeof value === 'string') return { cursor: value, who: '' };
  if (value && typeof value === 'object' && typeof value.cursor === 'string') {
    return { cursor: value.cursor, who: typeof value.who === 'string' ? value.who : '' };
  }
  return null;
}

/**
 * The last cursor per gateway origin and who it was issued for, kept in one small JSON
 * file. A file that is missing or unreadable is an empty store, so the next catch-up
 * asks from the start of what the Gateway retains, which is the contract's meaning of
 * no cursor.
 */
export function createCursorStore({ file, fsImpl = fs }) {
  let cache = null;
  function read() {
    if (cache) return cache;
    try {
      const parsed = JSON.parse(fsImpl.readFileSync(file, 'utf8'));
      cache = parsed && typeof parsed === 'object' && !Array.isArray(parsed) ? parsed : {};
    } catch {
      cache = {};
    }
    return cache;
  }
  function save(next) {
    cache = next;
    try {
      fsImpl.mkdirSync(path.dirname(file), { recursive: true });
      const temp = file + '.tmp';
      fsImpl.writeFileSync(temp, JSON.stringify(next));
      fsImpl.renameSync(temp, file);
    } catch (err) {
      console.warn('[nucleo-desktop] the withdrawals cursor was not saved: ' + ((err && err.message) || String(err)));
    }
  }
  return {
    get(origin) {
      return readMark(read()[origin]);
    },
    set(origin, mark) {
      save({ ...read(), [origin]: { cursor: mark.cursor, who: mark.who } });
    },
    clear(origin) {
      const next = { ...read() };
      delete next[origin];
      save(next);
    },
  };
}

/**
 * The desktop's catch-up: the shared controller over this app's notifications.
 *
 *   store    createCursorStore(...)
 *   center   attention's center: delivered() and withdraw(ids)
 *   execute  (origin, statement) evaluates the statement in the gateway page, when that page is at origin
 *   now      the clock a call's time in flight is measured on (Date.now when omitted)
 */
export function createDesktopCatchUp({ store, center, execute, now }) {
  return createCatchUp({
    ...(now ? { now } : {}),
    store,
    delivered: () => center.delivered(),
    remove: (ids) => { center.withdraw(ids); },
    ask: (origin, cursor, who) => execute(origin, sinceStatement(cursor, who)),
  });
}
