// Whether this build of the app is older than its gateway supports, and the prompt
// that says so (core/spec/client-support.json owns the script, the rule's inputs and
// the words; that file's why says what this is for).
//
// The page side is SCRIPT: installed at document start, it hears the Control UI's
// publish event and posts the gateway's entry for this app to the shell. Everything
// after the post is here, as plain functions over plain values, so the desktop runs
// this module and the iPhone and Android ports prove the same cases against
// core/fixtures/client-support.json.

import spec from './spec/client-support.json' with { type: 'json' };
import naming from './spec/naming.json' with { type: 'json' };
import { compare, parse } from './version.js';

/** The page script, as the spec holds it. */
export const SCRIPT = spec.script.join('\n');

/** The handler the script posts to on iOS and Android, and the global the desktop exposes instead. */
export const MESSAGE_NAME = spec.messageName;
export const FALLBACK_HANDLER = spec.fallbackHandler;

/** What the Control UI dispatches on window after each publish. */
export const EVENT = spec.event;

/** The notice's id, and the command its button runs. */
export const NOTICE_ID = spec.notice.id;
export const COMMAND = spec.notice.command;

/** Which of the gateway's links each platform opens. */
export const LINKS = Object.freeze({ ...spec.links });

function text(value, max) {
  return typeof value === 'string' && value.length > 0 && value.length <= max ? value : null;
}

/** The link as sent, when it is an https URL within the spec's bound, else null. */
function https(value) {
  const raw = text(value, spec.maxLink);
  if (!raw) return null;
  try {
    return new URL(raw).protocol === 'https:' ? raw : null;
  } catch {
    return null;
  }
}

/**
 * What the script posted, read defensively because it comes from a page this app does
 * not own: the gateway's entry for this app, or null for an absent, partial or
 * malformed one, which means no prompt.
 *
 * @returns {{id: string, minVersion: string, capabilities: string[], installUrl: string, releasesUrl: string}|null}
 */
export function readSupport(body) {
  if (!body || typeof body !== 'object' || body.type !== 'support') return null;
  const s = body.support;
  if (!s || typeof s !== 'object') return null;
  const id = text(s.id, spec.maxText);
  const minVersion = text(s.minVersion, spec.maxText);
  const installUrl = https(s.installUrl);
  const releasesUrl = https(s.releasesUrl);
  if (!id || !minVersion || !parse(minVersion) || !installUrl || !releasesUrl) return null;
  const capabilities = Array.isArray(s.capabilities)
    ? s.capabilities.filter((c) => text(c, spec.maxText) !== null).slice(0, spec.maxCapabilities)
    : [];
  return { id, minVersion, capabilities, installUrl, releasesUrl };
}

function fill(template, values) {
  return template.replace(/\{(\w+)\}/g, (whole, key) => (key in values ? values[key] : whole));
}

/**
 * The update prompt, or null when there is nothing to say.
 *
 *   current   this build's version as the client identity reads it (core/client-identity.js)
 *   support   readSupport()'s answer, or null
 *   platform  'desktop', 'ios' or 'android', which picks the link (spec.links)
 *
 * Null for no entry, for a version this app cannot parse, for a build run from source
 * (spec.unversioned), and for a build at or above
 * the gateway's minimum; otherwise the notice to raise under NOTICE_ID and the link its
 * button opens.
 *
 * @returns {{id: string, url: string, notice: {tone: string, message: string, detail: string, dismissible: boolean, action: {label: string, command: string}}}|null}
 */
export function prompt({ current, support, platform }) {
  if (!support || typeof current !== 'string' || !parse(current)) return null;
  if (current === spec.unversioned) return null;
  if (compare(current, support.minVersion) >= 0) return null;
  const url = support[LINKS[platform]];
  if (typeof url !== 'string' || !url) return null;
  const values = { app: naming.product + ' app', current, minimum: support.minVersion };
  return {
    id: NOTICE_ID,
    url,
    notice: {
      tone: spec.notice.tone,
      message: fill(spec.notice.message, values),
      detail: fill(spec.notice.detail, values),
      dismissible: true,
      action: { label: spec.notice.actionLabel, command: COMMAND },
    },
  };
}
