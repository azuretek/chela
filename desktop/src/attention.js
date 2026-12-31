// Attention notifications: an agent is waiting and Núcleo is not in front (#193).
//
// The Control UI raises a local notification with the web Notification API when a
// client declares the `notifications.local` capability and the page is not the one
// being looked at. Núcleo declares it (the `openclawShell` bridge in preload.cjs)
// and answers the API with this module, so the page keeps ONE code path, the web
// API, and every alert it raises is shown by the app rather than by the page.
//
// Why the page's own Notification is not used as it stands. What the OS shows as
// the sender, and the picture beside it, would come from the PAGE rather than from
// the app:
//
//   Windows  a toast takes its sender name and icon from the app's AppUserModelID
//            and the Start menu shortcut that carries it, but a page's `icon` is
//            drawn as the toast's logo, over that icon, so the gateway's artwork
//            would stand in for Núcleo's.
//   Linux    the notification server draws whatever image the notification names,
//            which for a page is the page's icon or nothing at all.
//   macOS    the sender is the bundle either way; a page icon adds a second image.
//
// So the page's constructor is replaced, in the page's main world at document
// start, by a shim that hands each notification to the main process, and main
// shows it with Electron's Notification under the app's own identity. The shim
// keeps the web API's shape (the constructor, `permission`, `requestPermission`,
// `close()`, the onclick/onclose/onshow/onerror handlers and their events), so a
// page written against the standard needs nothing Núcleo specific beyond the
// capability it reads.
//
// A click is answered in main FIRST: the window is restored from the tray or the
// taskbar, shown and focused, and only then is `click` fired on the page's object,
// so the page navigates to the item on a window that is already in front. The
// page's `data` (the path it opens) never leaves the page.
//
// Platform-free and Electron-free, so `node --test` can drive every branch with a
// stand-in for Electron's Notification class (test/attention.test.js).

/** What this client tells the Control UI it can do. One owner; the preload reads it from main. */
export const CAPABILITIES = Object.freeze(['notifications.local']);

/** The bounds a page's request is narrowed to before it reaches the OS. */
export const LIMITS = Object.freeze({ title: 200, body: 1000, tag: 200 });

/** The ids the shim mints, and the only ones main accepts. */
const ID = /^[A-Za-z0-9_-]{1,64}$/;

const clip = (value, max) => (typeof value === 'string' ? value : '').slice(0, max);

/**
 * A request from the page, narrowed to the fields the OS is shown, or null.
 *
 * The page is a website, so nothing is taken on trust: strings only, bounded, and
 * an id in the shape the shim mints. A request without a title is refused rather
 * than shown blank, because a blank notification is one nobody can act on.
 */
export function normalizeRequest(raw) {
  if (!raw || typeof raw !== 'object') return null;
  const id = typeof raw.id === 'string' && ID.test(raw.id) ? raw.id : null;
  const title = clip(raw.title, LIMITS.title).trim();
  if (!id || !title) return null;
  return {
    id,
    title,
    body: clip(raw.body, LIMITS.body),
    tag: clip(raw.tag, LIMITS.tag),
    silent: raw.silent === true,
    // The Control UI asks for this on an approval or a question, which block work
    // until they are answered (issue 212, rule 5: time-sensitive).
    requireInteraction: raw.requireInteraction === true,
  };
}

/**
 * The options Electron's Notification is built with, per platform.
 *
 * The icon is named on Linux only, because Linux is the one platform where the
 * notification's own image is the app's icon in the server's eyes. On Windows the
 * sender icon is the Start menu shortcut's (through the AppUserModelID), and an
 * explicit icon would be drawn as a second logo over it; on macOS the bundle is the
 * sender and an icon is shown as extra content beside the text.
 *
 * A notification that must be answered (an approval or a question) stays until it
 * is: Windows and Linux are told never to time it out, and Linux is told it is
 * critical, which is what keeps it on screen there. macOS has no such option for an
 * app's banner; the person's own alert style for the app decides it.
 */
export function notificationOptions(platform, request, iconPath) {
  const options = { title: request.title, body: request.body, silent: request.silent };
  if (platform === 'linux' && iconPath) options.icon = iconPath;
  if (request.requireInteraction && platform !== 'darwin') options.timeoutType = 'never';
  if (request.requireInteraction && platform === 'linux') options.urgency = 'critical';
  return options;
}

/**
 * The main process half: shows, replaces, closes, and reports back.
 *
 *   Notification  Electron's class (or a stand-in with the same surface)
 *   platform      process.platform
 *   iconPath()    the app icon to name on Linux, read at show time so a theme or
 *                 icon change is followed
 *   focus()       restores, shows and focuses the window
 *   send(event)   delivers { id, type } to the page's shim
 *   asSender(fn)  runs fn, which builds and shows the notification, with the
 *                 app named as the sender (see senderNameWrapper); optional
 *
 * Each live notification is held here until it is clicked, closed or replaced.
 * That is not bookkeeping for its own sake: an Electron Notification nobody holds
 * can be collected, and its click is then delivered to nothing.
 */
export function createAttention({ Notification, platform, iconPath, focus, send, asSender = (fn) => fn() }) {
  const live = new Map();

  function show(raw) {
    const request = normalizeRequest(raw);
    if (!request) return false;
    // Every call into Electron's Notification runs inside one sender window, the
    // support check included: whichever call reaches the platform first is the one
    // that initialises it, and on Linux that fixes the sender name for good
    // (measured: with only the constructor and show() wrapped, isSupported() got
    // there first and the server was told the pinned keychain name).
    return asSender(() => display(request));
  }

  function display(request) {
    if (typeof Notification.isSupported === 'function' && !Notification.isSupported()) {
      send({ id: request.id, type: 'error' });
      return false;
    }
    // The web API's tag rule: a notification with the tag of one still showing
    // replaces it, so a session that asks twice is one alert, not two.
    if (request.tag) {
      for (const [id, entry] of live) {
        if (entry.tag !== request.tag) continue;
        live.delete(id);
        entry.notification.close();
      }
    }
    const notification = new Notification(notificationOptions(platform, request, iconPath()));
    live.set(request.id, { notification, tag: request.tag });
    const current = () => live.get(request.id)?.notification === notification;
    notification.on('show', () => { if (current()) send({ id: request.id, type: 'show' }); });
    notification.on('click', () => {
      live.delete(request.id);
      focus();
      send({ id: request.id, type: 'click' });
    });
    notification.on('close', () => {
      if (!current()) return;
      live.delete(request.id);
      send({ id: request.id, type: 'close' });
    });
    notification.on('failed', () => {
      if (!current()) return;
      live.delete(request.id);
      send({ id: request.id, type: 'error' });
    });
    notification.show();
    return true;
  }

  function close(id) {
    const entry = live.get(id);
    if (!entry) return false;
    live.delete(id);
    entry.notification.close();
    return true;
  }

  /** What is on screen, as the withdrawal rule reads it: a desktop notification has a tag and no thread. */
  function delivered() {
    return [...live].map(([id, entry]) => ({ id, thread: null, tag: entry.tag || null }));
  }

  /**
   * Closes the notifications the Gateway withdrew (src/withdrawals.js), and tells the
   * page each one closed, as the OS closing it would. Returns the ids it closed.
   */
  function withdraw(ids) {
    const closed = [];
    for (const id of ids) {
      if (!close(id)) continue;
      send({ id, type: 'close' });
      closed.push(id);
    }
    return closed;
  }

  return { show, close, delivered, withdraw, size: () => live.size };
}

/**
 * Name the app as the sender while a notification is built and shown, on Linux.
 *
 * Electron initialises libnotify ONCE, at the first notification, with the app's
 * name as it is at that moment (`notify_init(GetApplicationName())`), and every
 * notification after it carries that name as `app_name`. This app's name is pinned
 * to its keychain identity (`app.setName(profile.KEYCHAIN_NAME)`, a retired product
 * name kept on purpose so safeStorage finds its key), so without this a Linux
 * notification server is told the sender is the retired name. The product name is
 * put in place for the synchronous construct-and-show and restored straight after,
 * so nothing that reads the name later sees it changed: safeStorage's name on Linux
 * is fixed at startup, and there is no await inside the window.
 *
 * macOS and Windows take the sender from the bundle and the AppUserModelID, never
 * from this name, so there it does nothing.
 */
export function senderNameWrapper({ platform, getName, setName, product }) {
  return (fn) => {
    if (platform !== 'linux') return fn();
    const kept = getName();
    if (kept === product) return fn();
    setName(product);
    try {
      return fn();
    } finally {
      setName(kept);
    }
  };
}

/**
 * The page half: replaces `Notification` in the page's main world.
 *
 * Takes the global as an argument so a test can hand it a stand-in, and refers to
 * nothing outside its own body, because it is shipped as source (shimScript) and
 * evaluated in the page. Does nothing when the bridge is absent, so a page this
 * app did not bridge keeps the browser's own API.
 */
export function installNotificationShim(g) {
  const bridge = g.__chelaNotifications;
  if (!bridge || typeof bridge.show !== 'function' || typeof bridge.onEvent !== 'function') return false;
  if (g.Notification && g.Notification.__chela === true) return true;

  const ids = new WeakMap();
  const byId = new Map();
  let seq = 0;
  const EVENTS = ['show', 'click', 'close', 'error'];

  function fire(target, type) {
    const event = new g.Event(type, { cancelable: true });
    const handler = target['on' + type];
    if (typeof handler === 'function') {
      try { handler.call(target, event); } catch (err) { g.setTimeout(() => { throw err; }, 0); }
    }
    target.dispatchEvent(event);
  }

  class Notification extends g.EventTarget {
    constructor(title, options) {
      super();
      if (title === undefined) throw new TypeError("Failed to construct 'Notification': 1 argument required, but only 0 present.");
      const o = options || {};
      this.title = String(title);
      this.body = o.body == null ? '' : String(o.body);
      this.tag = o.tag == null ? '' : String(o.tag);
      this.icon = o.icon == null ? '' : String(o.icon);
      this.data = o.data === undefined ? null : o.data;
      this.silent = o.silent === true;
      this.requireInteraction = o.requireInteraction === true;
      this.onclick = null;
      this.onclose = null;
      this.onshow = null;
      this.onerror = null;
      seq += 1;
      const id = 'n' + seq + '-' + Date.now().toString(36);
      ids.set(this, id);
      byId.set(id, this);
      bridge.show({ id, title: this.title, body: this.body, tag: this.tag, silent: this.silent, requireInteraction: this.requireInteraction });
    }

    close() {
      const id = ids.get(this);
      if (!id || !byId.delete(id)) return;
      bridge.close(id);
    }

    static get permission() { return 'granted'; }

    static requestPermission(callback) {
      if (typeof callback === 'function') callback('granted');
      return Promise.resolve('granted');
    }

    static get maxActions() { return 0; }
  }
  Object.defineProperty(Notification, '__chela', { value: true });

  bridge.onEvent((event) => {
    const id = event && event.id;
    const target = typeof id === 'string' ? byId.get(id) : null;
    if (!target || !EVENTS.includes(event.type)) return;
    if (event.type !== 'show') byId.delete(id);
    fire(target, event.type);
  });

  Object.defineProperty(g, 'Notification', { value: Notification, writable: true, configurable: true });
  return true;
}

/** The shim as the source the preload evaluates in the page's main world. */
export function shimScript() {
  return '(' + installNotificationShim.toString() + ')(globalThis);';
}
