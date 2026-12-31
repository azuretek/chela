'use strict';

const { contextBridge, ipcRenderer, webFrame } = require('electron');

// This preload is attached to the same window that later loads the remote
// Control UI, so gate the bridge on the page being one of *our* local pages.
// Remote gateway content gets no API surface at all, it is a website, and it
// should not be able to rewrite gateway settings or read pinned fingerprints.
const isLocalPage = location.protocol === 'file:';

// The App-settings affordance runs in the REMOTE gateway page's main world (see
// core/app-settings-affordance.js), which gets no other bridge: it is a website.
// The one thing it may do is ask this app to open its own settings surface, and
// that is the whole of what is exposed here. `open` is a single named call to an
// IPC that runs openSettings() in main; there is no state to read and nothing to
// write, so a hostile gateway calling it can do no more than a user pressing the
// footer control could. The injected script reads `window.__clawAppSettings` and
// merges its own config onto it, so exposing `open` here before the script runs
// is what wires the desktop's half of the bridge.
contextBridge.exposeInMainWorld('__clawAppSettings', {
  open: () => { ipcRenderer.invoke('app:open-settings'); },
});

/* The device-pairing observer's report, and the second of exactly two things the
   remote gateway page may say to this app.

   The observer (core/spec/pairing.json) watches the page's own WebSocket and
   reports a pairing refusal, which is the one connection state this app cannot
   learn from the navigation delegate: the page's HTML loaded, so the socket
   close is an event inside the page. It prefers a host message handler, which
   Electron has none of, so `desktop/src/pairing.js` defines the global it falls
   back to as a live channel pointing here.

   One direction, no reply, and the payload is narrowed to the shared contract in
   main (a kind the spec names, a reason it knows, an id that passes its pattern)
   before anything is shown. The worst a hostile page can do with it is make this
   app show its own pairing screen, which is a page it cannot read, write or
   navigate away from, and which offers nothing but a retry. The report is also
   ignored unless it comes from the gateway page itself; see the sender check on
   the handler in src/main.js. */
contextBridge.exposeInMainWorld('__clawPairingReport', (payload) => {
  try {
    ipcRenderer.send('pairing:report', typeof payload === 'string' ? payload : '');
  } catch { /* nothing to report it to; the page is on its own */ }
});

/* The observer itself, injected into the gateway page's MAIN world at document
   start, which is the one moment early enough to wrap `WebSocket` before the
   page opens its gateway socket.

   Why here and not from the main process. `webContents.executeJavaScript` runs
   once the document already exists, and CDP's
   `Page.addScriptToEvaluateOnNewDocument` cannot be relied on at all from there:
   measured on this app, a registration fired before the first navigation is
   queued until the renderer exists and lands after the document it was meant to
   precede, and one that does resolve is scoped to the renderer it was sent to,
   so it missed even a plain reload. Both left the page holding a native
   `WebSocket` with nothing to report a refusal.

   `webFrame.executeJavaScript` from the preload has neither problem: the preload
   is already running before the page has a document, and this evaluates in the
   page's main world (measured: the injected marker lands before the document's
   first script, with the bridge below already visible to it). It is not subject
   to the page's CSP, because it evaluates rather than inserting a script element.
   The other direction is still closed: the isolated world cannot see this call,
   and the page gains no function it can invoke.

   The bytes come from main over a SYNCHRONOUS channel, because the ordering is
   the whole point: an async read would resolve a tick later, after the page's
   own first script. Two short strings, once per document.

   Fail-soft and LOUD: a document that could not be injected says so to main,
   which logs it in the app's own stdout, because a silent non-installation is
   exactly how this shipped broken once. */
if (!isLocalPage) {
  contextBridge.exposeInMainWorld('__chelaStorageReport', (entry) => {
    try { ipcRenderer.send('storage:report', entry); } catch { /* passive only */ }
  });
  try {
    const source = ipcRenderer.sendSync('storage:script');
    if (source) webFrame.executeJavaScript(source);
  } catch { /* The page must still load when diagnostics are unavailable. */ }

  let report = { ok: false, error: 'no script from main' };
  try {
    const sources = ipcRenderer.sendSync('pairing:script') || [];
    for (const source of sources) webFrame.executeJavaScript(source);
    report = { ok: true, error: '' };
  } catch (err) {
    report = { ok: false, error: (err && err.message) || String(err) };
  }
  try { ipcRenderer.send('pairing:injected', report); } catch { /* nothing left to report it to */ }

  /* The app frame inset, published at the same moment and for the same reason.
     The page's viewport-anchored overlays take their geometry from
     window.innerHeight as they render, so a value published after the first paint
     is a visible jump from full bleed to bounded. The bytes are the shared module
     (core/app-frame-inset.js, read from core/spec/app-frame-inset.json), and they
     come over their own SYNCHRONOUS channel for exactly the reason the observer's
     do: an async read resolves after the page's own first script, which is the
     frame the rule has to precede.

     Reported the same way and for the same reason as the observer above: a silent
     non-installation is how this failed before, so the app's own stdout says
     whether the page was told where our frame is. */
  let frameReport = { ok: false, error: 'no script from main' };
  try {
    const frameScript = ipcRenderer.sendSync('frame:inset-script') || '';
    if (!frameScript) throw new Error('no script from main');
    webFrame.executeJavaScript(frameScript);
    frameReport = { ok: true, error: '' };
  } catch (err) {
    frameReport = { ok: false, error: (err && err.message) || String(err) };
  }
  try { ipcRenderer.send('frame:injected', frameReport); } catch { /* nothing left to report it to */ }

  /* This client's identity (core/client-identity.js, read from
     core/spec/client-identity.json), at document start for the same reason as the
     frame: the Control UI reads it as its own script runs, to name Núcleo first on
     every surface that shows a version. A read-only global and nothing else, so
     the rule at the top of this file still holds: the page gets no API surface.
     Reported the same way, because a silent non-installation is the failure this
     file has had. */
  let identityReport = { ok: false, error: 'no script from main' };
  try {
    const identityScript = ipcRenderer.sendSync('client-identity:script') || '';
    if (!identityScript) throw new Error('no script from main');
    webFrame.executeJavaScript(identityScript);
    identityReport = { ok: true, error: '' };
  } catch (err) {
    identityReport = { ok: false, error: (err && err.message) || String(err) };
  }
  try { ipcRenderer.send('client-identity:injected', identityReport); } catch { /* nothing left to report it to */ }

  /* The outbox reconcile (core/outbox-reconcile.js, read from
     core/spec/outbox-reconcile.json), at the same moment and for the observer's
     reason: it wraps the page's WebSocket constructor to see the page's own
     socket, so it has to be in place before the page opens it. Reported the same
     way, because a silent non-installation is the failure this file has had. */
  let outboxReport = { ok: false, error: 'no script from main' };
  try {
    const outboxScript = ipcRenderer.sendSync('outbox:reconcile-script') || '';
    if (!outboxScript) throw new Error('no script from main');
    webFrame.executeJavaScript(outboxScript);
    outboxReport = { ok: true, error: '' };
  } catch (err) {
    outboxReport = { ok: false, error: (err && err.message) || String(err) };
  }
  try { ipcRenderer.send('outbox:injected', outboxReport); } catch { /* nothing left to report it to */ }

  /* The client-context hook (core/spec/prompt-metadata.json), at the same moment
     and for a sharper reason than the three above. It wraps
     WebSocket.prototype.addEventListener and onmessage, so a rewind editorText is
     stripped on its way back to the composer, and it wraps send, so the block
     rides a chat.send frame. A listener registered before that wrap is a
     listener the strip never sees, and the Control UI builds its socket as its
     own script runs: earlier than any webContents.executeJavaScript can land,
     which is what dom-ready was. Measured 2026-10-01: rolling back to a message
     handed the composer the client-context block. Reported the same way as the
     others, because a silent non-installation is the failure this file has had. */
  let metadataReport = { ok: false, error: 'no script from main' };
  try {
    const metadataScript = ipcRenderer.sendSync('prompt-metadata:script') || '';
    if (!metadataScript) throw new Error('no script from main');
    webFrame.executeJavaScript(metadataScript);
    metadataReport = { ok: true, error: '' };
  } catch (err) {
    metadataReport = { ok: false, error: (err && err.message) || String(err) };
  }
  try { ipcRenderer.send('prompt-metadata:injected', metadataReport); } catch { /* nothing left to report it to */ }

  /* Attention notifications (#193): the shell hook the Control UI reads, and the
     Notification shim it is answered by. See src/attention.js for why the page's
     own Notification is replaced rather than used.

     `openclawShell` is what tells the Control UI it is inside Núcleo: its
     `capabilities` carries `notifications.local`, which the page declares to the
     gateway so that it is sent live attention alerts, and `focusWindow()` is the
     hook a notification's click calls. It is the third thing a remote gateway page
     may ask of this app, and as narrow as the other two: it brings the app's own
     window forward, which is what pressing the tray icon does, and main honours it
     only from the live gateway page at the active gateway's origin.

     `__chelaNotifications` is the shim's bridge and nothing else's: one call to
     show, one to close, one listener for what became of each. The listener is
     handed the narrowed { id, type } and never the IPC event, for the reason the
     local pages' listeners are wrapped: `event.sender` is a way back into IPC.

     The capability list and the shim's bytes come from main over one synchronous
     channel, at document start and for the observer's reason: the Control UI reads
     the capability as it builds its gateway connection, which is its own first
     script. Reported either way, because a silent non-installation is the failure
     this file has had. */
  let attention = { script: '', capabilities: [] };
  try { attention = ipcRenderer.sendSync('attention:script') || attention; } catch { /* reported below */ }
  const attentionListeners = [];
  ipcRenderer.on('attention:event', (_event, value) => {
    const narrowed = { id: String((value && value.id) || ''), type: String((value && value.type) || '') };
    for (const fn of attentionListeners) {
      try { fn(narrowed); } catch { /* one listener cannot stop the next */ }
    }
  });
  contextBridge.exposeInMainWorld('openclawShell', {
    capabilities: Array.isArray(attention.capabilities) ? attention.capabilities.map(String) : [],
    focusWindow: () => ipcRenderer.invoke('shell:focus-window'),
  });
  contextBridge.exposeInMainWorld('__chelaNotifications', {
    show: (request) => {
      const r = request || {};
      ipcRenderer.send('attention:show', {
        id: String(r.id || ''), title: String(r.title || ''), body: String(r.body || ''),
        tag: String(r.tag || ''), silent: r.silent === true, requireInteraction: r.requireInteraction === true,
      });
    },
    close: (id) => { ipcRenderer.send('attention:close', String(id || '')); },
    onEvent: (fn) => { if (typeof fn === 'function') attentionListeners.push(fn); },
  });
  let attentionReport = { ok: false, error: 'no script from main' };
  try {
    if (!attention.script) throw new Error('no script from main');
    webFrame.executeJavaScript(attention.script);
    attentionReport = { ok: true, error: '' };
  } catch (err) {
    attentionReport = { ok: false, error: (err && err.message) || String(err) };
  }
  try { ipcRenderer.send('attention:injected', attentionReport); } catch { /* nothing left to report it to */ }

  /* The withdrawals catch-up (src/withdrawals.js, core/spec/attention.json): the
     shared script asks the Gateway, on the page's own socket, what it withdrew since
     the cursor main hands it, and posts each answer here. The global it posts to is
     the whole of what is exposed, one direction and no reply, and main reads the
     answer only from the live gateway page. At document start, because the script
     wraps WebSocket.prototype.send before the page opens its socket. */
  let catchUpReport = { ok: false, error: 'no script from main' };
  try {
    const injection = ipcRenderer.sendSync('withdrawals:script') || {};
    if (!injection.script || !injection.handler) throw new Error('no script from main');
    contextBridge.exposeInMainWorld(String(injection.handler), {
      postMessage: (body) => {
        try { ipcRenderer.send('withdrawals:report', JSON.stringify(body)); } catch { /* an answer that cannot be sent is asked again on the next trigger */ }
      },
    });
    webFrame.executeJavaScript(injection.script);
    catchUpReport = { ok: true, error: '' };
  } catch (err) {
    catchUpReport = { ok: false, error: (err && err.message) || String(err) };
  }
  try { ipcRenderer.send('withdrawals:injected', catchUpReport); } catch { /* nothing left to report it to */ }

  /* The update prompt (core/client-support.js, core/spec/client-support.json): the
     shared script hears the Control UI publish the gateway's identity and posts the
     gateway's entry for this app here, and main decides whether this build is older
     than the gateway supports. One direction and no reply, read only from the live
     gateway page. At document start, so it is listening before the first publish. */
  let supportReport = { ok: false, error: 'no script from main' };
  try {
    const injection = ipcRenderer.sendSync('client-support:script') || {};
    if (!injection.script || !injection.handler) throw new Error('no script from main');
    contextBridge.exposeInMainWorld(String(injection.handler), {
      postMessage: (body) => {
        try { ipcRenderer.send('client-support:report', JSON.stringify(body)); } catch { /* the next publish reports again */ }
      },
    });
    webFrame.executeJavaScript(injection.script);
    supportReport = { ok: true, error: '' };
  } catch (err) {
    supportReport = { ok: false, error: (err && err.message) || String(err) };
  }
  try { ipcRenderer.send('client-support:injected', supportReport); } catch { /* nothing left to report it to */ }
}

if (isLocalPage) {
  contextBridge.exposeInMainWorld('clawDesktop', {
    getState: () => ipcRenderer.invoke('app:state'),
    testGateway: (url) => ipcRenderer.invoke('app:test-gateway', url),
    addGateway: (entry) => ipcRenderer.invoke('app:add-gateway', entry),
    updateGateway: (id, patch) => ipcRenderer.invoke('app:update-gateway', id, patch),
    removeGateway: (id) => ipcRenderer.invoke('app:remove-gateway', id),
    // Write-only by design: there is no getCredentials. The settings page can
    // set or clear a credential and learn whether one exists, never read it.
    setCredentials: (id, patch) => ipcRenderer.invoke('app:set-credentials', id, patch),
    addHeader: (id, name, value) => ipcRenderer.invoke('app:add-header', id, name, value),
    removeHeader: (id, name) => ipcRenderer.invoke('app:remove-header', id, name),
    // A refused certificate is decided here rather than in a prompt. See the
    // note at the top of src/certs.js for why there is no prompt.
    trustCert: (host) => ipcRenderer.invoke('app:trust-cert', host),
    dismissCertOffer: (host) => ipcRenderer.invoke('app:dismiss-cert-offer', host),
    forgetCert: (host) => ipcRenderer.invoke('app:forget-cert', host),
    connect: (id) => ipcRenderer.invoke('app:connect', id),
    saveSettings: (patch) => ipcRenderer.invoke('app:save-settings', patch),
    openSettings: () => ipcRenderer.invoke('app:open-settings'),
    closeSettings: () => ipcRenderer.invoke('app:close-settings'),

    /* The app's own pages, in place of native ones. See the overlay section in
       src/main.js for why nothing here is a dialog.showMessageBox. */
    closeOverlay: (name) => ipcRenderer.invoke('app:close-overlay', name),
    about: () => ipcRenderer.invoke('app:about'),
    checkUpdates: () => ipcRenderer.invoke('app:check-updates'),
    openReleases: () => ipcRenderer.invoke('app:open-releases'),
    // The listener is wrapped rather than handed the raw event: a renderer
    // given `event` gets `event.sender`, and with it a way back into IPC that
    // the bridge is supposed to be the only door to.
    onAboutChanged: (fn) => ipcRenderer.on('app:about-changed', () => fn()),
    onStateChanged: (fn) => ipcRenderer.on('app:state-changed', () => fn()),

    /* The banner: conditions that stay until they are fixed. `bannerBounds` is
       the page telling main how big to make its view, see ui/banner.js. The bar
       is gone: the view is sized to the card cluster (width AND height) so only
       the cards claim clicks and the rest of the strip passes through. */
    // Unread only: the banner draws what has not been acknowledged. Everything
    // still true, read or not, is liveNotices.
    notices: () => ipcRenderer.invoke('app:notices'),
    // The banner's shared facts (core/spec/banner.json), for the two pages that
    // cannot import them: the bar and the sweep.
    bannerSpec: () => ipcRenderer.invoke('app:banner-spec'),
    liveNotices: () => ipcRenderer.invoke('app:live-notices'),
    bannerBounds: (bounds) => ipcRenderer.invoke('app:banner-bounds', bounds),
    // The sweep, in a view of its own, telling main how big to make it. See
    // ui/sweep.js and refreshSweep in src/main.js for why the control cannot
    // live on the bar's own page.
    sweepBounds: (bounds) => ipcRenderer.invoke('app:sweep-bounds', bounds),
    // Marks read rather than clearing. The condition carries on; the app just
    // stops saying so.
    dismissNotice: (id) => ipcRenderer.invoke('app:dismiss-notice', id),
    markNoticesRead: () => ipcRenderer.invoke('app:mark-notices-read'),
    // A notice's one offer, by name. Main runs only the commands it recognises,
    // so the page can ask for what it was offered and nothing else.
    noticeAction: (command) => ipcRenderer.invoke('app:notice-action', command),
    onNoticesChanged: (fn) => ipcRenderer.on('app:notices-changed', () => fn()),
    // The same failures after the banner has let them go. Read-only on purpose:
    // a page can ask what happened and has no way to write a line or delete one,
    // so the record cannot be edited by the thing displaying it.
    noticeHistory: () => ipcRenderer.invoke('app:notice-history'),
    openNoticeLog: () => ipcRenderer.invoke('app:open-notice-log'),
    // The loading cover, shown while connecting and after a failure. The bar and
    // its line are computed in main and pushed, see the progress section in
    // src/main.js for why the page is not given the curve to run itself.
    reconnect: () => ipcRenderer.invoke('app:reconnect'),
    progress: () => ipcRenderer.invoke('app:progress'),
    onProgress: (fn) => ipcRenderer.on('app:progress', (_event, value) => fn(value)),

    /* The pairing screen. The page renders what main already parsed and
       narrowed through core/pairing.js, so the screen holds no rule of its own
       about what counts as pairing, and a second client that renders the same
       page gets the same answer from its own host. */
    pairing: () => ipcRenderer.invoke('app:pairing'),
    onPairingChanged: (fn) => ipcRenderer.on('app:pairing-changed', () => fn()),

  });

  /* The settings page's own door, and the desktop's half of a contract the
       iOS client implements too.

       core/ui/settings.js is loaded by both clients, so it cannot call
       `clawDesktop.invoke('app:state')`, which only exists here. It calls
       `invoke(command, args)` and `on(event, handler)` instead, and this is the
       desktop's implementation of that: one table from the shared vocabulary to
       the channels above, all of which already existed. Names, not callbacks,
       because the same page runs against a WKScriptMessageHandler on the phone
       and a name is the only thing both can carry.

       Unknown command is an error rather than nothing. The notice-action lookup
       in src/main.js resolves an unknown name to nothing on purpose, because a
       renderer must not be able to invent commands; this is the other case, a
       page asking for a command its own client was supposed to implement, and a
       silent `undefined` there is a button that does nothing.

       Its own global rather than one more property of the bridge above, which is
       where it was first written and where it did nothing: the shared page reads
       `window.clawSettings` and nothing else, so a nested object is simply
       absent, and a page whose host is absent throws while loading and renders
       nothing at all. That is the whole page, tabs included, with no error on
       screen to say why. Measured 2026-09-15. */
  contextBridge.exposeInMainWorld('clawSettings', {
      invoke: (command, args = []) => {
        const table = {
          state: () => ipcRenderer.invoke('app:state'),
          testGateway: ([url]) => ipcRenderer.invoke('app:test-gateway', url),
          addGateway: ([entry]) => ipcRenderer.invoke('app:add-gateway', entry),
          updateGateway: ([id, patch]) => ipcRenderer.invoke('app:update-gateway', id, patch),
          removeGateway: ([id]) => ipcRenderer.invoke('app:remove-gateway', id),
          setCredentials: ([id, patch]) => ipcRenderer.invoke('app:set-credentials', id, patch),
          addHeader: ([id, name, value]) => ipcRenderer.invoke('app:add-header', id, name, value),
          removeHeader: ([id, name]) => ipcRenderer.invoke('app:remove-header', id, name),
          trustCert: ([host]) => ipcRenderer.invoke('app:trust-cert', host),
          dismissCertOffer: ([host]) => ipcRenderer.invoke('app:dismiss-cert-offer', host),
          forgetCert: ([host]) => ipcRenderer.invoke('app:forget-cert', host),
          connect: ([id]) => ipcRenderer.invoke('app:connect', id),
          pairWithCode: ([code]) => ipcRenderer.invoke('app:pair-with-code', code),
          saveSettings: ([patch]) => ipcRenderer.invoke('app:save-settings', patch),
          closeSettings: () => ipcRenderer.invoke('app:close-settings'),
          // Closes this surface and takes the reader to the Control UI's own
          // settings, which is what the card on the Gateways tab promises. One
          // command for one action: the page cannot express "close, then press
          // that control" as two calls without knowing the order matters.
          openControlUiSettings: () => ipcRenderer.invoke('app:open-control-ui-settings'),
          // Opens the app's own About page over whatever is on screen, the same
          // overlay the menu bar and tray open. It is About's one way in on a
          // build with no reachable menu bar (the Windows desktop hides its
          // behind Alt), and the desktop's half of a command iOS answers too.
          openAbout: () => ipcRenderer.invoke('app:settings-open-about'),
          liveNotices: () => ipcRenderer.invoke('app:live-notices'),
          noticeHistory: () => ipcRenderer.invoke('app:notice-history'),
          openNoticeLog: () => ipcRenderer.invoke('app:open-notice-log'),
        };
        const run = table[String(command)];
        if (!run) return Promise.reject(new Error(`clawSettings: no such command on this client: ${command}`));
        return run(args);
      },
      on: (event, fn) => {
        const table = {
          state: () => ipcRenderer.on('app:state-changed', () => fn()),
          notices: () => ipcRenderer.on('app:notices-changed', () => fn()),
        };
        const run = table[String(event)];
        if (!run) throw new Error(`clawSettings: no such event on this client: ${event}`);
        return run();
      },
  });
}

/* --------------------------------------------------------- theme reporting */

// Runs for remote pages too, and deliberately so: this reads colours OUT of the
// page and sends them to the main process. It adds nothing to `window`, so the
// gate above still holds, the page cannot call this, only be measured by it.
//
// Worth stating the trust boundary plainly: a hostile gateway could report any
// colour it liked and repaint our caption strip. That is the whole blast radius
// main parses every value into `#rrggbb` before it reaches an Electron API
// (see chrome.js `normalizeColor`), so the worst case is an ugly title bar.

// Ask the page to resolve `var(--bg)` for us rather than reading the custom
// property directly. `getComputedStyle().getPropertyValue('--bg')` hands back
// the raw token exactly as authored, so a theme written in `oklch()` would
// arrive as a string nothing in the main process can parse. Assigning it to a
// real property and reading the *computed* value makes the engine do the
// conversion, and it always answers in a resolved form.

// Which CSS property each token type is resolved through, and the fallback that
// proves absence. A token the theme does not define makes `var()` fall back, 
// and without a sentinel the property would quietly land on its inherited or
// initial value, which for a colour is a perfectly plausible-looking answer
// that is not the token. Anything coming back equal to the sentinel is dropped.
const RESOLVE = {
  color: { prop: 'color', read: 'color', absent: 'rgb(1, 2, 3)' },
  length: { prop: 'width', read: 'width', absent: '31337px' },
  font: { prop: 'fontFamily', read: 'fontFamily', absent: '__claw_absent__' },
  shadow: { prop: 'boxShadow', read: 'boxShadow', absent: '0px 0px 0px rgb(1, 2, 3)' },
  // The interface's reading scale: a unitless multiplier the Control UI sets on
  // :root as --control-ui-text-scale. It is resolved through `flex-grow` rather
  // than read off the custom property directly for the same reason the colours
  // are, so the engine hands back a resolved NUMBER whatever the token was
  // authored as: flex-grow takes a bare number, computes to that number, and its
  // initial value is 0, which is the sentinel here (a real scale is never 0, and
  // sanitizeTokenValue refuses one that is). A page with no scale token leaves
  // flex-grow at the initial 0 and the reading is dropped, so our pages keep
  // their own fallback of 1.
  scale: { prop: 'flexGrow', read: 'flexGrow', absent: '0' },
};

// The token list lives in src/chrome.js, which a sandboxed preload cannot
// require. Asking for it once per page keeps a single owner rather than a copy
// here that drifts the first time the list changes.
// A palette can name a colour in any space CSS has. oklch() is what the palette
// exporters write, color-mix() is what a derived token often is, and
// color(srgb ...) shows up in exported shadcn themes. Chromium KEEPS the space in
// the computed value it hands back, so the "resolved form" this reader has always
// relied on is not always a form this app can parse: measured 2026-09-25, a theme
// imported from tweakcn resolved --bg to oklch(0.97 0.01 95), and the main process
// refused the WHOLE report because that is not a colour it will hold to its
// grammar (chrome.js normalizeColor keeps only what parses into #rrggbb). Our own
// pages, the caption strip and the mark therefore never saw the theme at all.
//
// Painting the value onto a one pixel canvas asks the ENGINE for the colour rather
// than for the notation: the bytes that come back are what a reader sees, and
// rgb()/rgba() is the one form every parser here already reads.
function srgbCanvas() {
  const canvas = document.createElement("canvas");
  canvas.width = 1;
  canvas.height = 1;
  return canvas;
}

// The forms this app already parses. They are passed through untouched, so a
// palette that was already readable keeps its exact bytes and its alpha.
const READABLE_COLOUR = /^(#[0-9a-f]{3,8}|rgba?\([^()]*\))$/i;

// The colour as rgb()/rgba(), or null when nothing can paint it, which is a case
// for the report to refuse rather than one to repair here.
function srgb(canvas, value) {
  const text = String(value).trim();
  if (READABLE_COLOUR.test(text)) return text;
  try {
    const context = canvas.getContext("2d");
    if (!context) return null;
    context.clearRect(0, 0, 1, 1);
    context.fillStyle = "rgba(0, 0, 0, 0)";
    context.fillStyle = value;
    context.fillRect(0, 0, 1, 1);
    const data = context.getImageData(0, 0, 1, 1).data;
    // Nothing painted means nothing paintable: an unpainted canvas is the
    // transparent default, and a real colour never leaves it that way.
    if (!data[3]) return null;
    if (data[3] === 255) return "rgb(" + data[0] + ", " + data[1] + ", " + data[2] + ")";
    const alpha = Math.round((data[3] / 255) * 1000) / 1000;
    return "rgba(" + data[0] + ", " + data[1] + ", " + data[2] + ", " + alpha + ")";
  } catch {
    return null;
  }
}
let tokenSpec = null;
function tokenSpecOnce() {
  if (tokenSpec) return tokenSpec;
  try {
    tokenSpec = ipcRenderer.sendSync('chrome:token-spec') || [];
  } catch {
    tokenSpec = [];
  }
  return tokenSpec;
}

function readTheme() {
  const root = document.documentElement;
  const probe = document.createElement('span');
  probe.setAttribute('aria-hidden', 'true');
  probe.style.cssText =
    'position:fixed;top:-9999px;left:-9999px;height:0;pointer-events:none;'
    + 'background-color:var(--bg);color:var(--text)';
  root.appendChild(probe);
  const computed = getComputedStyle(probe);
  const canvas = srgbCanvas();

  const report = {
    mode: root.getAttribute('data-theme-mode'),
    surface: srgb(canvas, computed.backgroundColor) || computed.backgroundColor,
    symbol: srgb(canvas, computed.color) || computed.color,
    tokens: {},
  };

  for (const [name, kind] of tokenSpecOnce()) {
    const spec = RESOLVE[kind];
    if (!spec) continue;
    probe.style[spec.prop] = `var(${name}, ${spec.absent})`;
    const value = computed[spec.read];
    probe.style[spec.prop] = '';
    if (!value || value === spec.absent) continue;
    // A colour is reported as sRGB, whatever space the palette authored it in:
    // see srgb(). A value nothing can paint is left as it arrived, for the report
    // to refuse the same way it always has.
    report.tokens[name] = kind === 'color' ? (srgb(canvas, value) || value) : value;
  }

  probe.remove();
  return report;
}

// A CUSTOM theme does not arrive as an attribute at all.
//
// The theme picker rewrites data-theme in place with no navigation, which is an
// attribute and is the event the root observer above exists for. A theme IMPORTED
// from a palette exporter is different: upstream writes it into a STYLE TAG in the
// document head (syncCustomThemeStyleTag in ui/src/app/custom-theme.ts, id
// openclaw-custom-theme), and importing a second one REWRITES that tag text.
// data-theme stays custom and every other attribute stays put, so an observer on
// the ROOT receives no event whatever: the page repaints around us while our own
// pages keep the previous palette, the caption strip keeps the previous window
// colour and the mark keeps the previous accent. Reported 2026-09-25: when we use a
// theme from tweakcn our ui elements and the icon do not change, and we need to
// follow even those theme changes.
//
// So the head is watched too, and only for its STYLE elements. A style tag added,
// removed or retyped is a palette change. The built-in palettes arrive as LINK
// elements (syncThemePaletteStylesheet), so switching between those does not fire
// this, and set textContent replaces a style own text node, which is why the
// record target matters as much as the nodes added and removed. The upstream tag id
// is deliberately NOT matched: a name copied from upstream breaks the day upstream
// renames it, and reportTheme() already drops a report whose values have not moved,
// so a wider net costs nothing.
function touchesAStyleTag(records) {
  for (const record of records) {
    if (record.target && record.target.nodeName === "STYLE") return true;
    for (const node of record.addedNodes) {
      if (node.nodeName === "STYLE") return true;
    }
    for (const node of record.removedNodes) {
      if (node.nodeName === "STYLE") return true;
    }
  }
  return false;
}

function observeStyleTags() {
  if (!document.head) return;
  new MutationObserver((records) => {
    if (touchesAStyleTag(records)) reportTheme();
  }).observe(document.head, { childList: true, subtree: true, characterData: true });
}
let lastReport = '';
function reportTheme() {
  try {
    const report = readTheme();
    // The observer fires on our own marker class as well as on real theme
    // changes; skip the repeats so the main process is not repainting a window
    // it already painted.
    const key = JSON.stringify(report);
    if (key === lastReport) return;
    lastReport = key;
    ipcRenderer.send('chrome:theme', report);
  } catch { /* a page we cannot measure keeps whatever colours are current */ }
}

window.addEventListener('DOMContentLoaded', () => {
  reportTheme();
  // The theme picker rewrites `data-theme` in place with no navigation, so
  // there is no load event to hang this off, the attribute IS the event.
  new MutationObserver(reportTheme).observe(document.documentElement, {
    attributes: true,
    attributeFilter: ['data-theme', 'data-theme-mode', 'style', 'class'],
  });
  // The other half of the same event: a custom theme is a style tag, not an
  // attribute. See observeStyleTags().
  observeStyleTags();
});
