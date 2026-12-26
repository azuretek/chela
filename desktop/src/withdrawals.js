// Catching up on withdrawn notifications on the desktop (core/withdrawals.js).
//
// The desktop registers no native push: the Control UI raises its own notifications
// from the Gateway's live attention.notify events, and this app shows them
// (src/attention.js). A notification the Gateway withdrew while the window was away
// can still be on screen, so on focus, on show and when the page raises a new one,
// main asks the page to call attention.withdrawals.since with the cursor stored for
// the gateway's origin, closes the notifications whose tag was withdrawn and stores
// the cursor it got back. A desktop notification has a tag and no thread, which the
// shared rule matches by its tag alone.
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

/**
 * The last cursor per gateway origin, kept in one small JSON file. A file that is
 * missing or unreadable is an empty store, so the next catch-up asks from the start
 * of what the Gateway retains, which is the contract's meaning of no cursor.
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
  return {
    get(origin) {
      const value = read()[origin];
      return typeof value === 'string' ? value : null;
    },
    set(origin, cursor) {
      const next = { ...read(), [origin]: cursor };
      cache = next;
      try {
        fsImpl.mkdirSync(path.dirname(file), { recursive: true });
        const temp = file + '.tmp';
        fsImpl.writeFileSync(temp, JSON.stringify(next));
        fsImpl.renameSync(temp, file);
      } catch (err) {
        console.warn('[chela-desktop] the withdrawals cursor was not saved: ' + ((err && err.message) || String(err)));
      }
    },
  };
}

/**
 * The desktop's catch-up: the shared controller over this app's notifications.
 *
 *   store    createCursorStore(...)
 *   center   attention's center: delivered() and withdraw(ids)
 *   execute  (origin, statement) evaluates the statement in the gateway page, when that page is at origin
 */
export function createDesktopCatchUp({ store, center, execute }) {
  return createCatchUp({
    store,
    delivered: () => center.delivered(),
    remove: (ids) => { center.withdraw(ids); },
    ask: (origin, cursor) => execute(origin, sinceStatement(cursor)),
  });
}
