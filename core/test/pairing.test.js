// Device pairing: reading the gateway's policy close into a state, keeping it
// apart from an auth failure and a network drop, and moving through the four
// phases. These are the contract the Swift port proves itself against
// (mobile/NucleoTests/PairingParityTests.swift), from the same golden cases, so
// both clients read one gateway close the same way rather than agreeing by luck.

import test from 'node:test';
import assert from 'node:assert';
import { readFileSync } from 'node:fs';
import { fileURLToPath } from 'node:url';
import path from 'node:path';

import {
  CONNECTING,
  PAIRING_REQUIRED,
  AUTHENTICATED,
  FAILED,
  POLICY_CLOSE_CODE,
  PAIRING_REASONS,
  COPY,
  RETRY_SECONDS,
  CONFIRM_SECONDS,
  readRequestId,
  readPairingClose,
  nextPhase,
  approveCommand,
  requirement,
  observerScript,
  OBSERVER_GLOBAL,
  OBSERVER_MESSAGE_NAME,
  ROUTE_PAIRING_SCREEN,
  ROUTE_SETTINGS_GATEWAYS,
  pairingRoute,
} from '../pairing.js';

const HERE = path.dirname(fileURLToPath(import.meta.url));
const REPO = path.join(HERE, '..', '..');
const FIXTURES = path.join(HERE, '..', 'fixtures');
const SPEC_PATH = path.join(REPO, 'core', 'spec', 'pairing.json');

function load(name) {
  return JSON.parse(readFileSync(path.join(FIXTURES, name), 'utf8'));
}

const spec = JSON.parse(readFileSync(SPEC_PATH, 'utf8'));

test('the phases and the policy code come from the spec, not string literals', () => {
  assert.strictEqual(CONNECTING, spec.phases.connecting);
  assert.strictEqual(PAIRING_REQUIRED, spec.phases.pairingRequired);
  assert.strictEqual(AUTHENTICATED, spec.phases.authenticated);
  assert.strictEqual(FAILED, spec.phases.failed);
  assert.strictEqual(POLICY_CLOSE_CODE, spec.policyCloseCode);
});

test('the policy code is 1008, pinned so a spec drift fails loudly', () => {
  // The WebSocket "Policy Violation" code, which the gateway uses for a pairing
  // refusal. Pinned as a literal so a change to the spec value is a deliberate
  // edit rather than a silent one that would stop pairing being detected at all.
  assert.strictEqual(POLICY_CLOSE_CODE, 1008);
});

test('readPairingClose() reproduces every fixture', () => {
  const { close } = load('pairing.json');
  assert.ok(close.length > 0, 'expected pairing close fixtures');
  for (const { name, input, output } of close) {
    assert.deepStrictEqual(readPairingClose(input), output, name);
  }
});

test('a 1008 close is pairing only with a pairing reason, never on its own', () => {
  // 1008 is a general policy code, so pairing is code AND reason. This is the one
  // rule a client must not collapse: a 1008 with any other reason is an ordinary
  // failure with its own copy, and a pairing-looking reason on any other code is
  // not pairing either.
  assert.strictEqual(readPairingClose({ code: 1008, reason: 'message too large' }), null);
  assert.strictEqual(readPairingClose({ code: 1006, reason: 'pairing required' }), null);
  assert.strictEqual(readPairingClose({ code: 1000, reason: '' }), null);
  assert.ok(readPairingClose({ code: 1008, reason: 'pairing required' }));
});

test('readRequestId() reproduces every fixture and holds to the id pattern', () => {
  const { requestId } = load('pairing.json');
  assert.ok(requestId.length > 0, 'expected requestId fixtures');
  for (const { name, input, output } of requestId) {
    assert.strictEqual(readRequestId(input), output, name);
  }
});

test('a pairing close from an established session enters the pairing state', () => {
  // The regression this contract exists to prevent, named rather than left to
  // the fixture sweep: a device that was approved and WORKING, and then had its
  // approval revoked server-side, is refused with the same 1008 pairing close a
  // first connection gets. A client whose pairing screen only ever opened from
  // its initial connecting phase showed that user a dead app with no
  // explanation, because the refusal arrived while it was in `authenticated`.
  //
  // Entering pairing from every prior phase is the rule; `authenticated` is the
  // one that was missing from the fixture set, which is how the gap survived a
  // suite that already covered `connecting` and `pairing-required`.
  const refusal = { reason: 'not-paired', requestId: 'req-established-1' };
  assert.strictEqual(nextPhase(AUTHENTICATED, { type: 'close', pairing: refusal }), PAIRING_REQUIRED);
  // And the same close from the other two phases, so the rule reads as "any
  // phase" rather than "the three phases tried":
  for (const phase of [CONNECTING, FAILED]) {
    assert.strictEqual(nextPhase(phase, { type: 'close', pairing: refusal }), PAIRING_REQUIRED, phase);
  }
  // A non-pairing close from an established session stays an ordinary failure:
  // the socket dropping is not a device approval problem.
  assert.strictEqual(nextPhase(AUTHENTICATED, { type: 'close', pairing: null }), FAILED);
});

test('the retry and settle cadences come from the spec, one owner for both clients', () => {
  // The desktop reads these to drive its own reload cadence and to decide when
  // an open has survived long enough to count as an approval; the Swift port
  // reads the same fields off the bundled spec. A second copy of either number
  // in a client is what makes one client flash where the other holds still.
  assert.strictEqual(RETRY_SECONDS, spec.timing.retrySeconds);
  assert.strictEqual(CONFIRM_SECONDS, spec.timing.confirmSeconds);
  // A settle window inside a retry interval is the property that makes it work:
  // a genuine approval clears the screen before the next attempt is due, and
  // the refusal that follows an unapproved open always lands inside the window.
  assert.ok(CONFIRM_SECONDS > 0 && CONFIRM_SECONDS < RETRY_SECONDS, 'confirm must sit inside retry');
  assert.ok(RETRY_SECONDS >= 1, 'a sub-second retry would hammer a gateway that is refusing this device');
});

test('nextPhase() reproduces every fixture', () => {
  const { phase } = load('pairing.json');
  assert.ok(phase.length > 0, 'expected phase fixtures');
  for (const { name, from, event, to } of phase) {
    assert.strictEqual(nextPhase(from, event), to, name);
  }
});

test('an open while pairing is unconfirmed and holds the screen; only confirm clears it', () => {
  // The anti-flicker rule. A 1008 pairing close is deliverable only after a
  // WebSocket handshake completes, so the gateway opens the socket and then
  // closes it 1008 on every retry: the page's socket fires `open` before the
  // pairing close. Clearing the screen on that `open` tore the overlay away for
  // the gap between open and close, once per retry, which was the flicker. So an
  // open while pairing-required HOLDS, and only a `confirm` (an open that
  // survived the settle window without a pairing close) clears the screen.
  assert.strictEqual(nextPhase(PAIRING_REQUIRED, { type: 'open' }), PAIRING_REQUIRED);
  assert.strictEqual(nextPhase(PAIRING_REQUIRED, { type: 'confirm' }), AUTHENTICATED);
  // A first-connect open (no pairing screen up) is authenticated at once, and a
  // confirm without a held open changes nothing.
  assert.strictEqual(nextPhase(CONNECTING, { type: 'open' }), AUTHENTICATED);
  assert.strictEqual(nextPhase(CONNECTING, { type: 'confirm' }), CONNECTING);
});

test('a retry connect while pairing-required holds the screen, it does not drop to connecting', () => {
  // The anti-flap rule at the reducer level: a retry attempt while the pairing
  // screen is up is a `connect`, and answering it with `connecting` is what made
  // the screen flash once per retry. The device is still unapproved, so the
  // visible state holds until an `open` or a non-pairing close.
  assert.strictEqual(nextPhase(PAIRING_REQUIRED, { type: 'connect' }), PAIRING_REQUIRED);
  // From any other phase, a connect is still a first-connect: connecting.
  assert.strictEqual(nextPhase(CONNECTING, { type: 'connect' }), CONNECTING);
  assert.strictEqual(nextPhase(FAILED, { type: 'connect' }), CONNECTING);
});

test('the pairing screen does not flicker or flap across repeated retries (sequence fixtures)', () => {
  // Both rules reproduced at the level they happened: a run of retries, each a
  // `connect`, an `open`, and another pairing `close`, must leave the visible
  // phase on pairing-required throughout and never once pass through
  // `connecting` (the flap) OR `authenticated` (the flicker, the overlay tearing
  // away on a retry's open). Only a `confirm` (an approved socket that survived)
  // or a non-pairing close ends it.
  const { sequence } = load('pairing.json');
  assert.ok(Array.isArray(sequence) && sequence.length > 0, 'expected sequence fixtures');
  for (const { name, from, events, phases, never } of sequence) {
    assert.strictEqual(events.length, phases.length, `${name}: one expected phase per event`);
    let phase = from;
    const seen = [];
    for (let i = 0; i < events.length; i += 1) {
      phase = nextPhase(phase, events[i]);
      seen.push(phase);
      assert.strictEqual(phase, phases[i], `${name}: step ${i}`);
    }
    for (const banned of never || []) {
      assert.ok(!seen.includes(banned), `${name}: passed through ${banned}, which is a visible churn`);
    }
  }
});

/*
 * Where a pairing close sends the reader, which is not the same answer for both
 * of the ways in. A first connection is a setup problem and the pairing screen
 * is the whole answer; the same close arriving at a session that was already
 * approved and working is a revocation, and that reader needs the settings
 * surface with the gateway row saying so, because the first question is which
 * gateway this client is pointed at.
 */
test('pairingRoute() reproduces every fixture', () => {
  const { routing } = load('pairing.json');
  assert.ok(routing.length > 0, 'expected routing fixtures');
  for (const { name, from, to, output } of routing) {
    assert.strictEqual(pairingRoute({ fromPhase: from, toPhase: to }), output, name);
  }
});

test('a revocation routes to the settings surface rather than only the pairing screen', () => {
  assert.strictEqual(pairingRoute({ fromPhase: AUTHENTICATED }), ROUTE_SETTINGS_GATEWAYS);
  assert.strictEqual(pairingRoute({ fromPhase: CONNECTING }), ROUTE_PAIRING_SCREEN);
  assert.strictEqual(pairingRoute({ fromPhase: FAILED }), ROUTE_PAIRING_SCREEN);
  // Not a pairing entry at all, so nothing routes.
  assert.strictEqual(pairingRoute({ fromPhase: AUTHENTICATED, toPhase: AUTHENTICATED }), null);
});

test('approveCommand() reproduces every fixture', () => {
  const { command } = load('pairing.json');
  assert.ok(command.length > 0, 'expected command fixtures');
  for (const { name, input, output } of command) {
    assert.strictEqual(approveCommand(input), output, name);
  }
});

test('every pairing reason has a requirement sentence', () => {
  for (const reason of PAIRING_REASONS) {
    assert.ok(requirement(reason), `no requirement for ${reason}`);
  }
  // An unknown reason falls back rather than returning nothing.
  assert.ok(requirement('nonsense'));
});

test('the copy reflects the real approve instruction, not an invented one', () => {
  assert.ok(COPY.commandWithId.includes('openclaw devices approve'));
  assert.ok(COPY.commandNoId.includes('openclaw devices approve --latest'));
  assert.ok(COPY.cannotRunHere, 'the screen says the device cannot approve itself');
});

test('the observer script is one copy, and reports through the message handler it names', () => {
  const script = observerScript();
  assert.strictEqual(script, spec.hook.join('\n'), 'the script is the spec hook joined, not a second copy');
  assert.strictEqual(OBSERVER_GLOBAL, spec.global);
  assert.strictEqual(OBSERVER_MESSAGE_NAME, spec.messageName);
  // The handler name the script posts to has to be the one the native client
  // registers, or the report is dropped silently.
  assert.ok(script.includes(`messageHandlers.${OBSERVER_MESSAGE_NAME}`));
  // It watches close and open, and it wraps rather than replaces the constructor
  // so the page's own socket behaviour is untouched.
  assert.ok(script.includes("addEventListener('close'"));
  assert.ok(script.includes("addEventListener('open'"));
  assert.ok(script.includes('window.WebSocket = Wrapped'));
});

/**
 * The observer, running against stub sockets.
 *
 * The hook is a string that eats \`window.WebSocket\` and reports what happens to
 * the sockets the page opens, so the only honest way to test WHICH socket it
 * reports on is to run it: give it a fake constructor, open and close sockets in
 * the order a page does, and read what it posted. Asserting the script's text
 * proves nothing here, which is exactly how the fault this covers survived.
 */
function observe() {
  const reports = [];
  const sockets = [];
  class FakeSocket {
    constructor(url) { this.url = url; this.listeners = { open: [], close: [] }; sockets.push(this); }
    addEventListener(type, fn) { this.listeners[type].push(fn); }
    emit(type, event) { for (const fn of this.listeners[type]) fn(event); }
    open() { this.emit('open', {}); }
    close(code = 1006, reason = '') { this.emit('close', { code, reason }); }
  }
  // `location` is here because the observer resolves a relative socket URL against
  // it before comparing endpoints; a window without one makes every endpoint
  // uncomparable, which is the branch that falls back to adopting, so the guard
  // below would pass for the wrong reason.
  const win = { WebSocket: FakeSocket, location: { href: 'https://gateway.example/chat' } };
  // The observer posts through the global the spec names, which the preload turns
  // into a call into the app; here it collects.
  Object.defineProperty(win, spec.global, {
    configurable: true,
    get() { return undefined; },
    set(value) { reports.push(typeof value === 'string' ? JSON.parse(value) : value); },
  });
  // eslint-disable-next-line no-new-func
  new Function('window', observerScript())(win);
  return { win, sockets, reports, connect: (url) => new win.WebSocket(url) };
}

test('★ a socket that is not the page\'s session socket is never reported', () => {
  // ★ THE FAULT: the Control UI's Browser panel streams its screencast over its own
  // WebSocket (assets/browser-panel-*.js builds one from the \`wsPath\` the gateway
  // hands it), and the observer wrapped EVERY WebSocket, so a panel's stream
  // closing was posted as this client's session ending. The desktop shell raised
  // its failure surface ("Not connected", with the gateway address and Try again)
  // over a page whose gateway socket was still open, and a panel REFRESH was worse:
  // the false drop was followed by the panel's socket opening, which posted
  // \`authenticated\` and sent the shell reconnecting, so the Control UI reloaded
  // under the reader. Both symptoms, one cause, and this is the assertion that
  // pins it.
  const o = observe();
  const session = o.connect('ws://127.0.0.1:1/gateway');
  session.open();
  assert.deepStrictEqual(o.reports, [{ kind: 'authenticated' }],
    'the page\'s first socket opening is the device authenticating');

  const panel = o.connect('ws://127.0.0.1:1/browser/stream');
  panel.open();
  assert.deepStrictEqual(o.reports, [{ kind: 'authenticated' }],
    'a second socket opening is not another authentication');

  panel.close();
  assert.deepStrictEqual(o.reports, [{ kind: 'authenticated' }],
    '★ a socket that is not the session closing was reported as the session ending, so closing a panel tells the '
    + 'reader the gateway is gone');

  // And the session socket itself is still reported, which is what the report is for.
  session.close();
  assert.deepStrictEqual(o.reports, [{ kind: 'authenticated' }, { kind: 'disconnected' }],
    'the session socket closing is no longer reported, so a dropped gateway would go unnoticed');
});

test('★ a socket at another endpoint cannot take the session over, even after a drop', () => {
  // ★ THE SECOND HALF OF THE FAULT, measured 2026-09-17 after the first half was
  // fixed. Releasing the session name on close re-armed ADOPTION, so the next
  // socket to open became the session. After a session close the next socket the
  // page opens is likelier to be a feature than the session, and its `open` is the
  // report that re-runs the shell's own load path, so opening or refreshing a PANEL
  // reloaded the main view under the reader, wiping the composer and the scroll
  // position. The endpoint is what tells the two apart, and this is the assertion
  // that pins it.
  const o = observe();
  const session = o.connect('ws://127.0.0.1:1/gateway');
  session.open();
  session.close();
  assert.deepStrictEqual(o.reports, [{ kind: 'authenticated' }, { kind: 'disconnected' }]);

  const panel = o.connect('ws://127.0.0.1:1/browser/stream');
  panel.open();
  assert.deepStrictEqual(o.reports, [{ kind: 'authenticated' }, { kind: 'disconnected' }],
    '★ a panel socket opening after a drop was reported as the device authenticating, which re-runs the '
    + 'app load path and reloads the main view off a panel action');

  panel.close();
  assert.deepStrictEqual(o.reports, [{ kind: 'authenticated' }, { kind: 'disconnected' }],
    'a panel socket closing after a drop was reported as the session ending');

  // And the page's OWN reconnect, at the same endpoint, is still adopted and still
  // reported: the guard must not cost the recovery it exists to protect.
  const again = o.connect('ws://127.0.0.1:1/gateway');
  again.open();
  assert.deepStrictEqual(o.reports.slice(2), [{ kind: 'authenticated' }],
    'the page reconnecting to its own gateway endpoint is no longer adopted, so a dropped gateway could '
    + 'never be picked up again');
  again.close();
  assert.strictEqual(o.reports[o.reports.length - 1].kind, 'disconnected',
    'the reconnected session socket is not reported when it closes');
});

test('a reconnect carrying a fresh token is still the same session socket', () => {
  // The comparison is host and path, never the query, because the page's own
  // reconnect can carry a new token or a cache-buster and must still be recognised.
  const o = observe();
  const first = o.connect('wss://gateway.example/gateway?token=one');
  first.open();
  first.close();
  const back = o.connect('wss://gateway.example/gateway?token=two');
  back.open();
  assert.deepStrictEqual(o.reports.slice(2), [{ kind: 'authenticated' }],
    'a reconnect with a different query is no longer recognised as this client\'s session socket');
});

test('the session name is released when the session socket closes, so a reconnect takes it', () => {
  // The page reconnects on its own after a drop, and that new socket IS the
  // session from then on. Without this the app would report the first close and
  // then never see another one.
  const o = observe();
  const first = o.connect('ws://127.0.0.1:1/gateway');
  first.open();
  first.close();
  assert.deepStrictEqual(o.reports, [{ kind: 'authenticated' }, { kind: 'disconnected' }]);

  const second = o.connect('ws://127.0.0.1:1/gateway');
  second.open();
  assert.deepStrictEqual(o.reports.slice(2), [{ kind: 'authenticated' }], 'the reconnected socket is not adopted');
  second.close();
  assert.strictEqual(o.reports[o.reports.length - 1].kind, 'disconnected',
    'the socket that took the session over is not reported when it closes');
});

test('a socket that never opened is not reported, and a refusal still is', () => {
  // The guard that keeps a refused handshake out of the drop report, and the one
  // report that IS about any socket: a policy close that names a pairing reason is
  // the gateway refusing this device, and it is answered whatever else is open.
  const o = observe();
  const never = o.connect('ws://127.0.0.1:1/x');
  never.close();
  assert.deepStrictEqual(o.reports, [], 'a socket that never opened reported a close');

  const refused = o.connect('ws://127.0.0.1:1/gateway');
  refused.open();
  refused.close(1008, 'pairing required: device not approved (requestId: abc123)');
  assert.deepStrictEqual(o.reports[o.reports.length - 1],
    { kind: 'pairing-required', reason: 'not-paired', requestId: 'abc123' },
    'a pairing refusal is no longer reported, so a refused device would sit on a dead page');
});

test('the observer install-guard makes a second injection a no-op', () => {
  // Re-installed on every connect (the token script is), so the observer must
  // not stack a second wrapper each time. The guard is the same shape as the
  // prompt-metadata hook's.
  const script = observerScript();
  assert.ok(script.includes('__clawPairingInstalled'));
});
