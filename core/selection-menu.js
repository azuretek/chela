// The text-selection menu over the gateway page: when the phone's own menu is shown.
//
// The Control UI draws its own selection toolbar over a selected chat passage, and
// the phone drew its system menu (iOS's edit menu, Android's floating selection
// toolbar) over it at the same time. The page cannot turn the system menu off; the
// host that owns the web view can. spec/selection-menu.json is the one owner of the
// script that reports the selection's facts and of the decision cases; the iOS and
// Android clients bundle that file and install its script, and this module is the
// JavaScript reading of the same decision, which the core tests hold to the cases.
//
// The desktop installs nothing: Electron draws no menu on a selection, only on an
// explicit right-click (desktop/src/main.js, attachContextMenu).

import spec from './spec/selection-menu.json' with { type: 'json' };

/** The message handler the script posts to. */
export const SELECTION_MENU_MESSAGE = spec.messageName;

/** The selector for the page's own toolbar root. */
export const SELECTION_TOOLBAR_MARKER = spec.toolbarMarker;

/** The decision cases every client answers the same way. */
export const SELECTION_MENU_CASES = spec.cases;

/** The injected script, exactly as the spec holds it. */
export function selectionMenuSource() {
  return spec.script.join('\n');
}

/**
 * Whether the platform's own selection menu may be shown for the page's last
 * report: hidden only while the page's toolbar is up over a selection that is not
 * in an editable field, and left alone when there is no report.
 */
export function systemMenuAllowed(report) {
  if (!report || typeof report !== 'object') return true;
  return report.editable === true || report.toolbar !== true;
}
