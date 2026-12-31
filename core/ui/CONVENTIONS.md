# Design conventions: our own surfaces

How the pages in this directory (settings, about, pairing, loading, banner,
titlebar) look and behave when something changes. `spec/tokens.json` owns the
VALUES; this file owns the RULES that use them, so a new view does not have to
guess what "smooth" meant to the last one.

**It is also the design language for our own surfaces**, which is why the rules
below cover the space between two blocks, what a press does and where a colour
choice comes from as well as what moves: a fault that has been reported twice
belongs here rather than in the fix that answered it.

Applies to every client. The desktop draws these pages in child views over the
Control UI and the phone draws them in sheets, and the motion below is CSS in the
pages they share, so both clients move alike. Where a client's own chrome is
native (an iOS sheet's presentation), the platform's own animation stands in and
the same rules apply to choosing it.

## ★ The rule: a view change never shows a view the reader did not ask for

Smooth and intentional starts here and this part is not about motion at all.

**The destination must be READY before it is revealed**, and nothing in between
may be shown: not the previous view, not a half-painted destination, not a
placeholder. If a change would put the wrong thing on screen for a moment, that
is a SEQUENCING fault and it is fixed by making the right thing arrive first.
Animation is what makes the right thing arrive well. It is never a way to make
the wrong thing arriving acceptable, and a cross-fade over a view the reader did
not ask for is still that view.

The worked example, and the reason this file exists: "Go to the Control UI"
dismissed our settings surface and then asked the Control UI for its own
settings, so the reader was returned to whatever the Control UI had been showing
and watched it for the whole of the destination's load. Nothing was wrong with
the destination. The order was wrong, and no easing would have fixed it. See
`app-settings-affordance.js`'s readiness question and `main.js`'s
`openControlUiSettings`.

Corollary, for the case where the destination genuinely cannot be ready: hold the
surface the reader is on and reveal on a bounded deadline. A waiter that can only
succeed is a surface that never lets go, which is a worse fault than the one being
avoided.

Held by: desktop: `desktop/test/settings-surface.test.js` "the handoff reveals the destination only once it is ready"; iOS: `mobile/NucleoTests/AppSettingsAffordanceParityTests.swift` `testTheReadinessQuestionNeedsBothTheRouteAndThePaintedNode`, `mobile/NucleoUITests/SurfacesHandoffUITests.swift` `testAboutCoversSettingsAndComesBackToTheSameTab`; Android: `android/app/src/test/kotlin/<package>/AppSettingsAffordanceParityTest.kt` `theReadinessQuestionAsksAboutTheSpecsOwnSurfaceAndRoute`.

## ★ The second rule: a disconnected or failing client never presents a gateway view

**A gateway's page on screen is a claim about the reader's state.** It says "you are
connected to this gateway, authenticated, and this is it". So it may be shown only
while both halves of that claim hold: **the document belongs to the gateway this
client is pointed at**, and **the connection it belongs to has not failed or ended**.
Either half false and the client shows ONE OF ITS OWN surfaces instead: the loading
cover in its stopped state, the pairing screen, or settings.

This is worse than a missing screen, which is why it is a rule rather than a
preference: a blank window or a failure notice tells the reader nothing, and a
previous gateway's working interface tells them something untrue, in the one place
they would go to find out whether they are connected. "Eventually" is not the claim
either. The hold must end when the connection does, because a hold that outlives
its connection has no bound of its own.

The rule is one function, `mayPresentGatewayView` in `core/connection.js`, so every
client reads the same answer rather than deciding case by case:

| On screen, and the client is... | May the gateway view be shown? |
|---|---|
| the ACTIVE gateway's document, connected or connecting | Yes. The reader's place, or the place being fetched. |
| the ACTIVE gateway's document, awaiting device approval (`pending`) | Yes. Our pairing screen is drawn OVER it; the gateway did answer. |
| a DIFFERENT gateway's document | Never. The reader asked to go somewhere else. |
| any document, connection `failed` | Never. Nothing is connected. |
| any document, no gateway configured (`idle`) | Never. |
| one of our own pages, or nothing | n/a, there is no gateway view to show. |

The two failures the rule was written from, both measured with
`desktop/scripts/test-held-gateway-view.js` rather than reasoned about, and both
screens that looked authenticated and working:

- **Connect to a gateway that fails, from a gateway that was working.** The attempt
to the second gateway was made *beside* the first gateway's document, and the
failure ended nothing: the reader was left looking at the gateway they were last
connected to, with only a notice over it, for as long as they kept looking.
- **A gateway that dropped.** Nothing on this side could see it: the page holds the
only socket either side has, so a close with no pairing reason reached no surface
this client owns and its Control UI stood there for as long as the window was open.

Both halves are therefore part of the rule, not implementation detail: an attempt
to a different gateway raises the cover BEFORE it is made, and a failed attempt, a
dead renderer, or a socket the gateway closed all END the hold. A failure is
reported over the app's own surface, never over a document that was being kept.

What this does NOT change, and the reason the two rules sit together: a fresh copy
of the destination may be fetched WITHOUT disturbing what is on screen (the attempt
happens off-screen and is promoted only once it has loaded), and a successful
attempt lands on the new document with nothing shown in between. The hold is
bounded, not the sequencing. `desktop/scripts/test-held-gateway-view.js --case
normal` is the measurement that the sequencing still holds.

Implemented by `mayPresentGatewayView` (`core/connection.js`), the hold itself and
the failure and drop handlers in `desktop/src/main.js` (search `payloadGateway`),
and the observer's `socketClosed` report in `core/spec/pairing.json`. Guarded by
`desktop/test/connection.test.js` (the truth table),
`desktop/test/payload-freshness.test.js` (the host's half) and
`desktop/scripts/test-held-gateway-view.js` (the frames).

Held by: desktop: `desktop/test/connection.test.js` "a FAILED connection may present nothing, whatever is on screen", `desktop/test/payload-freshness.test.js` "what may be shown is the shared rule, not a decision taken at the call site"; iOS: `mobile/NucleoUITests/LoginGateConnectUITests.swift` `testTheControlUisOwnConnectionScreenIsNeverTheSurface`, `mobile/NucleoTests/LoginGateConnectParityTests.swift` `testAPaintOnThePagesOwnGateFailsTheCoverRatherThanLiftingIt`; Android: `android/app/src/androidTest/kotlin/<package>/LoginGateConnectTest.kt` `thePagesOwnConnectionScreenIsNeverTheSurface`, `android/app/src/test/kotlin/<package>/LoginGateConnectParityTest.kt` `aGateThatStaysUpFailsTheCoverRatherThanLiftingIt`.

## ★ The third rule: nothing takes focus unless by rule

Requested 2026-09-17: *"can we also make these banners not change our focus? when they
pop up what I'm typing gets stopped. nothing should take focus unless its by
rule"*. This is the third fault in this one area, after click-swallowing and the
transparent overlay, and it is a rule rather than a fix because the first two were
each re-introduced by the next change that seemed reasonable on its own.

**What may take the keyboard is an action the reader took, and nothing else.**

| MAY take focus | MAY NOT take focus |
|---|---|
| A control the reader pressed, or a field they clicked into. | A surface that APPEARED on its own, meaning the notice bar or the loading cover. |
| A surface the reader OPENED: Settings, About, pairing, and anything a notice offers to open. | A card being dismissed, or the bar going away. |
| A key that moves focus by convention, such as the tab bar's own arrow keys. | A value, a status or a count changing where it sits. |
| The window itself, when the reader asks for it: the tray, the global shortcut, the Dock. | A list rebuilding, or a view being replaced under the reader. |

**A caret and a text buffer survive everything in the right-hand column.** That is
the test rather than a side effect: focus is the reader's, so a notice arriving
mid-sentence must leave their cursor exactly where it was and their half-typed text
in the field it was in.

**★ The mechanism, because it is not a `focus()` call and reading the code will not
find it.** Measured 2026-09-17 on Electron 44: a `WebContentsView` that is added to
the window and THEN loaded hands the window's keyboard to its own page the moment
its document commits, and it keeps it. `new WebContentsView(...)` does not do it,
`contentView.addChildView(...)` does not do it, `setVisible(false)` does not stop
it, and removing the view afterwards drops the keyboard to NOTHING rather than
handing it back. So the fix is the ORDER: **load a view while it is OFF the
window, then attach it**, which is `attachReadyView` in `desktop/src/main.js`.
Measured in the same run: loaded detached, the page underneath kept the keyboard
through the load, the attach, a DOM change and the view's removal.

So a surface that appears on its own, the notice bar and the loading cover, is
loaded off the window and attached once its document is ready, and a surface the
reader OPENED is attached first and explicitly focused. That second half is part of
the rule rather than an exception to it: a dialog the reader cannot type into is a
dialog that does not work, and the reader opening it is the action that licenses
the keyboard.

### Every place a surface of ours moves focus

Walked on 2026-09-17, one row per call site, so a new one can be added here or
named as deliberate rather than left to be discovered by a report.

| Where | What happens | Why it is right |
|---|---|---|
| `main.js` `showMainWindow()` | `mainWindow.focus()` | The tray, the global shortcut and the Dock are the reader asking for the window. |
| `main.js` `openOverlay()` | `wc.focus()` once the page has loaded, and again when an already-open overlay is re-opened | The reader opened Settings or About. A surface they are meant to type into must own the keyboard. |
| `main.js` `closeOverlay()` | Hands the keyboard to the overlay still under it, else to the gateway page | The reader closed a surface, and this is the keyboard going back where they were. |
| `main.js` `refreshBanner()` | **Nothing, and that is the change.** Its page is loaded off the window; a dismissal hands the keyboard back only if the reader had tabbed into the bar | The bar appearing, changing and going are all things nobody did. |
| `main.js` `showLoadingCover()` and `styleLoadingCover()` | The cover no longer takes the keyboard at all: loaded off the window, attached once styled | A cover appearing on its own is not an action, so the page underneath keeps the caret while it is up. |
| `main.js` `hideLoadingCover()` | Hands the keyboard to the top overlay, else to the page | The view the reader was typing in may have been REPLACED while the cover was up, so the keyboard has to be put somewhere rather than left with nothing. |
| `main.js` `createMainWindow()` and `beginGatewayConnect()` | The gateway page is attached and then loaded, so it takes the keyboard as it loads | The reader's own page, opened by their own action, and the Control UI's own composer must be typable the moment it arrives. |
| `settings.js`, the filter's clear control | `gatewayFilter.focus()` | The reader pressed it, and the cursor goes back to the field they were filtering by. |
| `settings.js`, the tab bar | `tab-<name>.focus()` on arrow, Home and End | The reader pressed the key, and moving focus within the tab list is the convention for a tab bar. |
| `banner.js`, `banner.html` | No `focus()` call and no `autofocus` anywhere. Its controls are focusable | The reader may tab into the bar, which is an action and is why the bar must stay reachable by keyboard; nothing is ever pressed on them. |
| `mobile/Nucleo/NoticeBanner.swift`, `ContentView.swift` | The banner is a plain SwiftUI overlay: no `@FocusState`, no `becomeFirstResponder`, no sheet for a notice | The phone's half of the same rule. A SwiftUI overlay appearing does not move focus, so nothing had to change; this client's fault was the desktop's view hierarchy, not a shared page. |
| `android/.../NoticeLayer.kt`, `LoadingCover.kt` | No `requestFocus` anywhere: the bar and its sweep are web views added to the root while anything is unread, and the cover is shown and hidden in place | Android's half. A view added to the hierarchy or made visible does not take focus, so the page under them keeps the caret, which is measured on a device rather than assumed. |

Held by: desktop: `desktop/test/focus-rule.test.js` "no page of ours takes focus on its own"; iOS: `mobile/NucleoTests/NoticeLayerTests.swift` `testTheNoticeSurfaceIsAWindowAboveTheAppsOwn`; Android: `android/app/src/androidTest/kotlin/<package>/DesignRulesTest.kt` `aSurfaceThatAppearsOnItsOwnLeavesTheCaretAndTheTextWhereTheyWere`, `android/app/src/test/kotlin/<package>/DesignRulesParityTest.kt` `theSurfacesThatAppearOnTheirOwnNeverAskForTheKeyboard`.

## ★ The fourth rule: one gap between two blocks, and it comes from the scale

**A gap is a value like any other**, so it comes from the spacing scale in
`ui.css`'s `:root` (`--space-1` at 4px through `--space-8` at 40px) and never from
a number typed at the call site.

**Between two blocks there is ONE gap, and it belongs to the block BELOW.** A top
margin on the lower block rather than a bottom margin on the upper one is what
keeps the value single when a block moves: the first block in a holder, the last
and one in the middle of a list all take the same gap without a boundary case, and
no two margins can add up into a distance nobody chose.

| Where | Gap |
|---|---|
| Between two blocks in a holder: two cards, a card and the block after it, two entries in a host | `--space-3`, 12px |
| A card's last row to the card's own edge | `--space-4`, 16px, because the card's corner rounds 14px and a control inside that curve reads as clipped |
| Inside a row: the text column against the control column | `--space-4` |
| Inside a row: two controls beside or under each other | `--space-2` |
| A heading above its block | the heading's own margin, and it is the larger one so collapsing gives it the win |

**A block that asks for spacing of its own keeps it.** Headings and the settings
footer carry their own larger top margin, and the shared gap is written so it
cannot displace one: the rule in `ui.css` sits at zero specificity, which is what
makes it a fallback rather than an assignment. Written with a specificity of its
own it silently flattens both.

**★ The reported case, because it is the shape of the trap.** The About page's
fact table follows the cached-code CARD, and it took no gap at all: the table sat
hard under the card's edge while the two cards above it were spaced 12px apart.
The rule that existed asked "is this a group with something above it?", and the
table is not a group, so the question never reached it. **Ask it in both
directions**, and ask it of the block that is there rather than of the kind of
block the last fault happened to involve.

Held by: all platforms: `core/test/spacing.test.js` "the card gap is one value, and it covers the block BELOW as well as the card", `core/test/spacing.test.js` "the spacing scale is the one the rules name", which read the one stylesheet every client ships.

## ★ The fifth rule: no Save buttons, and a press is answered where it was made

**Our surfaces have no Save button, on any client.** A value commits on the
reader's OWN commit gesture: Enter in a field, leaving a field after editing it,
or a control that is switched or chosen. The confirmation belongs to the row the
value is in and it STAYS there.

Both halves of that are the reason rather than a side effect:

- **A Save button makes the screen's state and the stored state two things that
  can disagree**, and it makes every field raise "have I saved this?" while the
  reader is still typing. A phone has no such control for its own settings, and
  neither do we.
- **A write that spans several fields becomes a sequence of commits rather than
  one press.** Empty means keep, per field: emptying a field writes nothing to
  it, and the control that REMOVES a stored value stays the only way to clear
  one.
  - **A section's fields commit on their own gestures, and leaving the section
    commits whatever was filled in it.** That second half is what keeps a value
    from being typed, left and silently dropped when the reader's own gesture was
    not the one the page expected. **A move WITHIN the section is never a commit**,
    because the re-render that follows a commit takes the field a reader who is
    still filling the form in was moving to.

**A control that cannot answer instantly is answered in place, and its RESULT goes
to the banner**, in that order:

| The control | When |
|---|---|
| Disables itself, so a second press cannot start a second job | on the press |
| Says what it is doing on ITSELF, its label in the progressive form: "Check for updates" becomes "Checking…" | on the press |
| Ends the busy state on the host's own push that the work finished, or on a bounded deadline, whichever comes first | when the job ends |

**★ A press never writes a line that appears and then disappears.** That is a view
the reader did not ask for, which the first rule already forbids, and it is what a
reader experiences as something flashing that they cannot read. Reported
2026-09-17 on the phone's About page: the only thing a press showed was a line
that appeared and vanished, and the answer it carried was never seen. The busy
state being on the CONTROL is also what makes it visible where the reader is
looking, and it is the phone platforms' own answer for the same job.

**A result that outlives the press belongs to the banner**, because the reader may
have looked away, and a result that expired with their attention is one they never
got. A line under a control is for a report that stays until the surface closes,
meaning a host that refused the press.

**A press whose answer is the app doing something in front of the reader writes
nothing at all.** These controls work this way, and both take the three rows above:

- **Go to the Control UI** says "Opening…" and ignores every press after the first,
  while the Control UI's own settings arrive behind this surface; the surface goes
  when they are on screen, held the minimum-visible floor from the press, and a
  bounded deadline gives the button back if neither happens.
- **Connect on the Control UI's own login gate** (its "Gateway unreachable" screen)
  is upstream's control rather than ours, and it gets the same answer from outside
  the page (2026-09-25): the launch loading screen goes up on the press, stays
  until the gate has gone and the interface has been presented, held the floor
  from the press, and a connect the page refuses again, or one with no answer by
  the deadline, lands on the failed state with Try again. The page's own press is
  untouched; a script beside the pairing observer only reports it
  (`spec/login-gate-connect.json`).

**The loading screen is one page on every client** (2026-09-25):
`core/ui/loading.html`, which the desktop hosts in its cover view and the phone
hosts in `LoadingSurface`, so its mark, ring, progress bar, quips and failed state
change everywhere at once. Each host computes the progress from `spec/progress.json`
and the quip from `spec/quips.json` and pushes them; the page only draws. A load
that fails keeps the cover up in its failed state on both clients, never takes it
down onto a page that did not load.

Held by: all platforms: `desktop/test/settings-surface.test.js` "the gateway section has no Save control, and says what an empty field means", `desktop/test/settings-surface.test.js` "every preference on this tab commits from its own control", which read the one shared Settings page every client hosts.

## ★ The sixth rule: colour is not ours to choose

**No client draws an appearance control.** The system's appearance flows down, and
the Control UI's own theme flows up: the page reports its theme and our chrome
repaints from it, which is what `adoptTheme` in `desktop/src/main.js` already does.
A control of our own is a second control for a choice the Control UI owns, and the
two disagree the first time only one of them is used. Reported 2026-09-17 as "it
does not work right anyway".

Where a client paints something the page cannot reach, meaning the phone's status
bar and the strips above and below the web view, it takes the same two answers in
that order and does not add a third.

**★ Every colour a control of ours paints, in every state, comes from a token the
theme actually sets.** Rest, hover, focus, pressed and disabled, light and dark. A
custom theme imported from tweakcn sets a FIXED list of names
(`live.customTheme` in `spec/tokens.json`, upstream's `MODE_TOKEN_ORDER`), and
every other name keeps upstream's base value on the page, so a token we take
live that the theme does not set arrives as upstream's default. Reported
2026-09-25: the primary button went upstream's red on hover and press inside a
window wearing the reader's own palette. So:

- **A name a custom theme does not set is DERIVED in `ui.css` from one it does**,
  and listed as ours rather than live (`--primary-hover` from `--primary`).
- **Nothing falls through to the platform's colours.** Keyboard focus draws the
  theme's `--ring`, never the engine's default ring, and a checkbox is drawn by
  us from theme tokens rather than in the platform's greys.
- **An error keeps the theme's own `--destructive`.** No red is written anywhere.

Guarded by `core/test/live-tokens.test.js` (every live colour is one a custom
theme sets) and measured by `desktop/scripts/test-controls-follow-theme.js`, which
drives every control on every page through every state under two custom themes
and fails on any colour that does not move between them, with
`mobile/NucleoTests/ControlsFollowThemeTests.swift` the phone's half.

Held by: desktop: `desktop/test/settings-surface.test.js` "no client draws an appearance control", `desktop/test/theme-store.test.js` "no surface of ours writes the appearance, and the cover only reads one"; iOS: `mobile/NucleoTests/PageAppearanceTests.swift` `testThePalettesAppearanceWinsOverThisClientsOwnSetting`; Android: `android/app/src/test/kotlin/<package>/AppearanceParityTest.kt` `theNightModeAdapterMapsSchemeToConfiguration`, `android/app/src/androidTest/kotlin/<package>/HostedPageTest.kt` `settingsIsDrawnInTheAppearanceThePageResolved`, `android/app/src/test/kotlin/<package>/DesignRulesParityTest.kt` `thisClientKeepsNoAppearanceOfItsOwn`.

## ★ The seventh rule: the colour flows into the strips, from ONE source

**The strips the safe area leaves above and below a page belong to the app, and they
are painted from ONE background, so the top of the screen and the bottom are the same
colour by construction.** Reported 2026-09-18: "the color on the top and bottom of my
screen being different, it should always flow".

- **The page is laid out INSIDE the safe area** (see `mobile/Nucleo/ContentView.swift`),
  so neither strip is the page's to draw: it cannot paint a band the reader sees above
  or below itself, and whatever appears there is the app's paint.
- **One painter, at the root, outside the safe area.** A `background` rather than an
  overlay, because a background takes no part in layout: the page's own frame must not
  move for a colour. It went on the web view first, where it was clipped to the web
  view's own inset frame, and that is the arrangement in which one end can disagree
  with the other.
- **The colour is the page's own reported background**, through the theme relay
  (`WebView.themeScript`): the value the interface is actually painted with, not a
  token of ours and not the window's colour.
- **A colour is read from what the page COMPUTES, converted to sRGB, and never parsed from the authored value**, because a theme authored in `oklch()` keeps that space in its computed value and a reader that parses `#hex` and `rgb()` refuses it (#88).
- **A band that disagrees is a bug in the wrapper, not a style.** Same shape as the
  sixth rule: the reader must never see our chrome and the interface disagree.
- **On Android the one painter is the activity's root**, whose padding is the system
  bars' insets, so both strips are its background (`StripColour.kt`). The page reports
  its computed `--bg` over the transport it already has, converted to sRGB on a canvas,
  and again whenever its root's theme attributes, the appearance query or a style tag in
  its head move, which is how an imported custom theme changes with no attribute at all.

Held by: desktop: `desktop/test/gateway-view-theme.test.js` "refreshThemedPages repaints the strip surface, the one it always has"; iOS: `mobile/NucleoUITests/SheetBandUITests.swift` `testTheBandAboveSettingsIsThePageBackground`, `mobile/NucleoTests/CustomThemeFollowTests.swift` `testACustomThemeSwapWithNoAttributeChangeReachesTheStripsAndTheMark`; Android: `android/app/src/androidTest/kotlin/<package>/DesignRulesTest.kt` `theStripsAboveAndBelowThePageArePaintedFromItsOwnBackground`, `android/app/src/test/kotlin/<package>/DesignRulesParityTest.kt` `theStripsTakeTheChannelsThePageReported`, `android/app/src/test/kotlin/<package>/DesignRulesParityTest.kt` `theRelayReadsTheComputedBackgroundAndWatchesEveryWayItMoves`.

## ★ The eighth rule: a transient state is held long enough to read

Requested 2026-09-18: *"make the speed of the state changes visually take long enough
for someone to be able to understand what is happening, lets make that part of our
design language and apply it to everything in our ui."*

**A state the reader is meant to READ has a floor on how long it stays on screen,
and the floor is the same everywhere.** The floor is `motion.minVisibleMs` in
`spec/tokens.json` (900ms), and the primitive that applies it is
`core/ui/motion.js` (`remainingVisibleMs`, `heldLongEnough`) on the desktop, with
`mobile/Nucleo/Motion.swift` its iOS mirror so the two clients hold a transient the
same length. A transient state shown at time T may be replaced no earlier than T +
the floor: a caller with something newer to show waits out the remainder and then
shows it; a caller with nothing newer ignores it.

**This is about how long a state STAYS, not how it MOVES.** The durations under
Durations and easing govern the animation of a change; this governs the dwell of
the state between two changes. The two are different questions and a fast animation
onto a state that is then replaced in the next tick is still a flash. So the floor
is far longer than `--duration-normal` (180ms): it is the span of a glance that
lands, finds a short sentence, reads it and confirms it.

**The fault it answers, and why it is a rule rather than a fix.** Reported on the
"Check for updates" button: the first press raised the banner, a second press "just
flashes and returns quickly". The check's answer settled in the time a cached
network reply takes, which is no time at all, so the card it raised was replaced
before it could be read. The same shape is the fifth rule's "a press never writes a
line that appears and then disappears" seen from the other side: there the answer
was on a control, here it is on the banner, and the floor is what both need.

**Where it applies, and where it deliberately does not:**

| Floor it | Do NOT floor it |
|---|---|
| The answer to a press: "up to date", "an update is available", a check that failed. It is transient (it has a TTL) and it is the reader's answer, so it must outlast the glance. | A STANDING condition. A notice that stays until it is fixed is not transient; it is already on screen for as long as the condition holds, so a floor is meaningless. |
| A transient state that REPLACES another transient state: "checking" giving way to its result. The result waits until "checking" has had its floor, so the reader sees that a check happened before they see what it found. | A value changing in place that the reader is watching (a count, a progress percent). The seventh-and-below rules already say these snap; a floor would freeze a live number. |
| The held "up to date" the manual check shows from cache, so it is a state and not a flash. | Anything the reader triggers repeatedly or at speed. A floor there stacks into lag, which is the at-speed case the motion rules already exempt. |

**The primitive is clock-free and takes `now`**, so the rule can be exercised for
every timing from one test run (`core/test/motion.test.js`, and the iOS mirror in
`mobile/NucleoTests/MotionParityTests.swift`) rather than by waiting real seconds. A
surface that owns a live timer (the desktop update lane, and the phone's
`NoticeBoard`) reads the remainder and schedules its own replacement; a surface
that cannot (a page) reads the same constant through the token layer.

**How each client applies it.** The floor is one keyed mechanism per client rather
than logic the update lane owns a copy of: on the desktop `raiseFloored` in
`src/main.js` holds any transient notice by its id, and the update answer routes
through it; on iOS `NoticeBoard.raise` floors any TTL'd raise the same way, by
notice id. A standing condition (no TTL) is never floored on either client, which
is the split the table above draws. So a new transient on either client honours the
floor by going through its client's raiser, not by copying the hold. Android raises no
transient of its own (its notices carry no TTL, and its update answer is About's line),
so its floor is the pages': `ui/surface.js` reads `--motion-min-visible` off the `ui.css`
it ships unchanged, and About's "Checking…" is held for it on a device.

**Rollout is deliberate, not a sweep.** The primitive plus the update banner plus
the other clearly-transient states is the safe unit; applying it to every component
at once is the mass edit the reader did not ask for. The floor is now applied by
both clients' notice raisers rather than the desktop update lane alone, so each
application is a place someone decided a state
was transient rather than a global default that freezes something live.

Held by: desktop: `core/test/motion.test.js` "the minimum-visible floor comes from the token spec, and is a real dwell", `desktop/test/updates.test.js` "★ a transient answer is held the minimum-visible duration before a fresher one replaces it"; iOS: `mobile/NucleoTests/MotionParityTests.swift` `testFloorComesFromTheSpecAndIsARealDwell`; Android: `android/app/src/androidTest/kotlin/<package>/DesignRulesTest.kt` `aCheckWhoseAnswerArrivesAtOnceIsStillShownForTheFloor`, `android/app/src/test/kotlin/<package>/DesignRulesParityTest.kt` `theFloorThePagesHoldIsTheSpecsAndARealDwell`.

## ★ The ninth rule: no surface scrolls sideways

Reported 2026-09-19: the About card *"made the whole settings page have to scroll sideways, I do not want that"*, and the standard *"should apply to all design surfaces"*.

**The horizontal axis is never a scroll axis on our own surfaces.** A reader scrolls a long page down; a paragraph that runs off the right edge and has to be dragged left to read is a layout that failed, not a feature. So long content WRAPS within the padding it was given, and no descendant may establish a width wider than the surface.

**The trap, because it is where this keeps coming from: a long, near-unbreakable string.** A dev build line (`1.0.1-dev.291.<sha> (<sha>-dirty, built …Z)`), a Windows config path (`C:\\Users\\…\\config.json`), a tailnet URL. None of them has a space to break at, so by default each one sets a min-content width wider than the card and takes the whole surface into a sideways scroll. It was reported on the settings footer's build line, which reached 511px at scale 1 and 652px at 1.5 in a 400px window, measured through electron with `desktop/scripts/prove-settings-overflow.mjs` rather than reasoned about.

**Three things make it hold, and a surface needs all three where it applies:**

| Where | What |
|---|---|
| The long text element itself | `overflow-wrap: anywhere`, so the string breaks mid-word rather than pushing width. `.mono`, `.url`, `.fact__value`, `.sub`, `.about-footer__build` carry it. |
| Every flex or grid ANCESTOR between it and the surface | `min-width: 0` (flex) or `minmax(0, …)` (grid track). A flex item and a grid track both default to a min of their content, so the wrap above cannot engage while an ancestor refuses to shrink below the word. This is the half that gets missed, because the element with the wrap looks correct in isolation. |
| The scroll container, as the guard | `overflow-x: hidden` on `.modal__body`, so a missed one is impossible rather than merely unlikely: a descendant that still cannot shrink is clipped, never scrolled. |

**Do NOT reach for `white-space: nowrap` plus ellipsis as the general answer.** That is the gateway URL's deliberate exception (`#gateways .settings-row__text .url`), where the row stacks below a breakpoint and the whole address reads there; it is a truncation the reader can recover, chosen for one row. The default is to WRAP and show the whole string, because a build line or a path truncated to `…config.json` is the part a bug report needed.

Guarded by `desktop/scripts/prove-settings-overflow.mjs` and `prove-about-overflow.mjs` (the rendered before/after, which a source scan cannot give): every element's right edge is measured against the viewport at scale 1 and 1.5, and none may exceed it.

Held by: desktop: `desktop/scripts/prove-about-overflow.mjs`, `desktop/scripts/prove-settings-overflow.mjs`, the harnesses CI runs on the rendered pages; iOS: `mobile/NucleoTests/SurfaceLayoutTests.swift` `testNoSurfaceScrollsSidewaysAtEitherReadingScale`; Android: `android/app/src/androidTest/kotlin/<package>/DesignRulesTest.kt` `noSurfaceOfOursScrollsSidewaysAtEitherReadingScale`.

## ★ The tenth rule: a fixed pixel box never clips scaled text

The interface has a reading-size setting (`--control-ui-text-scale`, 1 through 1.5), and our pages grow with it (every `font-size` is `calc(… * var(--control-ui-text-scale))`; `desktop/scripts/measure-text-scale.mjs` proves the rendered result). **Accessibility is a first-class constraint here, not a mode:** a person who turns the text up is not asking for a broken layout, so nothing our pages draw may clip, cut or overlap when the text grows.

**The specific trap is a box sized in fixed px around text sized in scaled px.** They track apart: `.result` reserved `min-height: 17px` for a 12px line, and at 1.5 the line is 18px and clips against the 17px box, so the reply the reader most needs, a failure in red or a confirmation in green, was the one cut off. The fix is to size the box in the SAME scaled unit as its text: `min-height: 1.4em` with a stated `line-height`, so the reserved space is the text's own height at every scale.

**The check, and the reason it is here rather than left to a source scan:** a fixed `height` or `min-height` on anything holding text is the smell, but the failure is what a source scan cannot see, so it is measured on the rendered page. `desktop/scripts/prove-about-overflow.mjs` reads each text element's `scrollHeight` against its `clientHeight` at scale 1 and 1.5 and asserts nothing is clipped. A fixed height on an ICON, a logo or a progress bar is fine: those hold no text, and every other fixed height in `ui.css` is one of those.

Held by: desktop: `desktop/scripts/measure-text-scale.mjs`, `core/test/text-scale.test.js` "every font size our pages declare follows the reading scale"; iOS: `mobile/NucleoTests/SurfaceLayoutTests.swift` `testNoBoxClipsTheTextItHoldsAtEitherReadingScale`; Android: `android/app/src/androidTest/kotlin/<package>/DesignRulesTest.kt` `noBoxOnOurSurfacesClipsTheTextItHoldsAtEitherReadingScale`.

## ★ What counts as a transition

**A transition is any change the reader can SEE, and it does not have to change the
view to be one.** The two rules above say what may be on screen while something
changes, and the motion below is how the change is made; both apply to a change
INSIDE a view exactly as they do to one BETWEEN views. That includes, and this list
is the point of the section rather than an example of it:

- **A surface arriving or leaving the window**, and a panel replacing another inside
  one.
- **A form, a panel or a row expanding or collapsing in place**, which is the
  gateway editor's own disclosure: the reader presses Edit and the fields take the
  space they need, and presses Done and gives it back.
- **A section appearing or disappearing** without anything having navigated.
- **A list reordering**, or an entry joining or leaving it.
- **One value replaced by another in place**, such as a status line or a count.

**An in-place change is NOT exempt merely because no view changed.** This is the
case that gets left as a pop, and the reason is exactly that nothing navigated: a
rule about view changes never fires, so the fields are simply there on the next
frame and nobody notices that a transition happened at all. Naming it here is what
stops the next one being left that way, since a rule whose scope is "view changes"
reads as satisfied by every screen that never changes view.

**Every transition runs in BOTH directions.** A change is not over when the thing
appears: it has to go away as well, and the reader is watching for that. So a
disclosure that opens smoothly and shuts in a single frame is half a transition, and
half is not a smaller version of the rule; it is a pop with a nicer entrance. The
departure is the arrival played backwards when it is the same path, and a movement of
its own when it is not.

**They are not all moved by the same thing.** This section says what COUNTS as a
transition; which of them moves, and how, is the tables below, and two kinds
deliberately snap there and say why: anything the reader triggers repeatedly or at
speed, where any movement lags the hand, and a value changing in place, which is one
number moving rather than a view arriving. Every one of them is nonetheless subject
to the sequencing rule above, to the reduced-motion form, and to the verification at
the end of this file.

**A host takes a surface away only once its page has played its departure.** The
page owns the timing (`ui/surface.js` `leave()`); the desktop waits on it in
`leaveSurface()`, and Android in `SharedPage.leave`, under the same one-second ceiling,
so Settings and About leave rather than vanish. The phone's sheets leave by the
platform's own presentation.

Held by: desktop: `desktop/test/surface-motion.test.js` "the in-place half is still a proof of the transition, in both directions", `core/test/motion.test.js` "every animation in the shared sheets has a reduced-motion counterpart"; iOS: `mobile/NucleoTests/MotionParityTests.swift` `testViewMotionIsTheSpecs`; Android: `android/app/src/androidTest/kotlin/<package>/DesignRulesTest.kt` `aSurfaceTheReaderClosesPlaysItsOwnDepartureBeforeItGoes`.

## Durations and easing

Every duration and curve is a token, and nothing animates on a number of its own.
Two families, and which one a change takes depends on what it is:

| Token | Value | Use |
|---|---|---|
| `--motion-sheet-in` | 500ms | Settings and About ARRIVING: a sheet sliding up from the bottom edge. |
| `--motion-sheet-out` | 400ms | Settings and About LEAVING: the same sheet sliding back down. Also the pairing screen's departure. |
| `--motion-screen` | 350ms | A screen moving INSIDE a surface: a settings tab, the gateway editor opening and closing. |
| `--motion-spring` | 730ms | The pairing screen ARRIVING, on a spring. The time the spring takes to settle, not a number chosen beside it. |
| `--duration-normal` | 180ms | The notice card arriving, the first run's own page arriving, and every arrival under reduced motion. |
| `--duration-fast` | 100ms | The notice card leaving, the loading cover leaving, and every departure under reduced motion. |

**Settings and About move like an iOS sheet, on every client** (2026-09-25,
emphatically). They slide up from the bottom edge over a fading scrim and slide back
down on close, at the iOS sheet's own speed and on its curve. About opened from
Settings is a second sheet over the first, and its departure is what reveals Settings
again. That is why these are the slowest motions here: a sheet crosses the whole
window, and at the Control UI's 180ms it would read as a jump rather than as a sheet.

**Leaving is always quicker than arriving.** A surface arriving has to be read; a
surface leaving has already been read, and the reader is waiting to see what is
behind it. So a sheet arrives over `--motion-sheet-in` and leaves over the shorter
`--motion-sheet-out`, and the notice card arrives over `--duration-normal` and
leaves over `--duration-fast`.

Easing:

| Token | Value | Use |
|---|---|---|
| `--motion-sheet-ease` | `cubic-bezier(0.32, 0.72, 0, 1)` | A sheet, both ways, and a screen inside a surface. The curve web implementations of the iOS sheet use to match UIKit's own presentation: fast off the mark and a long, gentle settle. |
| `--motion-spring-ease` | a `linear()` sampling of the spring | The pairing screen's arrival. |
| `--ease-out` | `cubic-bezier(0.16, 1, 0.3, 1)` | The notice card and the first run's own page. The Control UI's own curve. |

**A departure that is its arrival played backwards keeps the arrival's curve**, and
takes the shorter duration to say it is going. It is the same movement in reverse
rather than a movement of its own, so reversing the curve with it is what makes the
pair read as one object going back the way it came. A sheet leaves this way, and so
does the notice card.

**The spring is the phone's own.** SwiftUI's `.spring(response:dampingFraction:)`
is what iOS runs, with the default parameters, and CSS has no spring, so
`core/ui/motion.js` `springCurve()` samples the same spring into a `linear()`
easing and the time it takes to settle. `ui.css` restates that string and
`core/test/motion.test.js` recomputes it, so the two clients run one spring.

**Where the values live.** The two short durations and `--ease-out` are the Control
UI's own borrowed tokens. The sheet, screen and spring values are OURS, and they live
in `motion` in `spec/tokens.json` beside `minVisibleMs`, exempt from the
upstream-parity check the borrowed tokens face, because both clients read them:
`core/ui/motion.js` exports them, `ui.css` restates them as custom properties
(a page cannot import the spec), and `mobile/Nucleo/Motion.swift` mirrors them.
`core/test/motion.test.js` holds each CSS literal to the spec and
`MotionParityTests` holds the Swift mirror to it.

### The dim behind a sheet

**The Control UI stays on screen behind Settings and About, under a dim.** Reported 2026-09-25: *"right now the control ui sort of flickers into the background color as the settings/about us pages slide up ... or like a dim like the slide out of the menu on mobile from the left"*. Measured on a macOS desktop, frame by frame: the sheet's page painted html and body with the page colour, so the moment its view attached the Control UI was replaced by a flat, opaque sheet of --bg, in the fallback palette for its first frames until the live theme arrived. The scrim over it was the page colour at 70% as well, so there was no interface left to dim.

- **The dim is a value of ours, and it is DARKER than the Control UI own.** It started as the Control UI mobile nav drawer backdrop (`.shell-nav-backdrop`, black at 44% in every palette), restated as `--scrim` in `ui.css` so the two dims matched. Requested 2026-10-01: *"make that a bit darker and blurred"*, so it is black at 60% now, and `core/test/backdrop.test.js` holds it darker than the drawer backdrop it came from rather than equal to it. It fades in with the slide up and out with the slide down, on the sheet duration and curve.
- **The interface behind a sheet is BLURRED, by the client that owns that interface.** A `backdrop-filter` samples only the document it is in, and a sheet is a separate view on the desktop and a native sheet on the phone, so the blur cannot live on the sheet own scrim: there is no backdrop in that document to sample. The page BEHIND blurs itself. The desktop injects a fixed full-window pseudo-element with `backdrop-filter: blur(14px)` into the Control UI and fades it in and out on the sheet own durations, from `syncSurfaceBehind` in `desktop/src/main.js`; the phone blurs the app behind the sheet natively, with a `UIVisualEffectView` under the presentation and the extra darkening solved against the platform's own dim, so the composite is the 60% above rather than 60% painted on top of it. Measured 2026-10-01.
- **A sheet's page paints nothing behind its scrim.** Its html and body are transparent, so what shows through the dim is the Control UI itself, from the first frame.
- **One dim however many sheets are up.** A sheet opened over another (About from Settings) keeps its own scrim clear: the desktop host adds `?stacked=1` and `ui/surface.js` sets `surface--stacked` before first paint. If the lower sheet leaves first, the host clears the mark so the dim stays.
- **Where nothing is behind, there is no dim.** Settings as the window's own content keeps the opaque page colour, and inside the phone's native sheet the page draws no dim, because the platform draws one behind the sheet.
- **Two of our surfaces are never on screen at once.** About over Settings COVERS the surface under it rather than stacking on it: `ui/surface.js` `cover()` slides the settings card down and holds it there, and the view STAYS ATTACHED, so the tab and the scroll position are still there to come back to. `reveal()` brings it back up when About leaves, by the arrival path the stylesheet already declares. The dim deliberately does not go with the card: it is the window one dim, and the sheet above keeps its own scrim clear, so the interface never flashes undimmed between the two.
  - **On the phone the pair is ONE native sheet, not a sheet over a sheet.** A native sheet IS its card: it cannot be slid down and held without being dismissed, which is the tab and the scroll position the rule above exists to keep, so `cover()` answers `false` inside one on purpose. Two native sheets are also the fault itself on that client, since iOS leaves the lower card on screen behind the upper one: the desktop's two cards in one window, reached a different way. So Settings and About share one presentation, and `SurfacesHandoff` runs the handoff inside it: the settings card slides down and is held with its view attached, then About slides up over it, and closing About brings the settings card back by the arrival path.

Measured on the composited window by `desktop/scripts/test-settings-backdrop.js`, which samples every frame of each transition and requires the backdrop to move only along the line from the bare interface to the dimmed one.

## What moves, and what stays still

Only `opacity` and `transform` ever animate. Both are compositor properties, so a
view can move without the page relaying out, and no animation can resize the
window or shift the reader's content under them.

**Animates:**

| Change | Motion |
|---|---|
| Settings or About arriving | The dim fades in and the interface behind blurs (see The dim behind a sheet). The card SLIDES UP from below the window's bottom edge into its place, like an iOS sheet, over `--motion-sheet-in` on `--motion-sheet-ease`. No fade and no scale on the card: the slide is the motion. About arriving from Settings is SECOND: the settings card has gone down first, so the two are never on screen together. |
| Settings or About leaving | The dim fades out and the blur lifts. The card slides back DOWN past the bottom edge by the same path, over `--motion-sheet-out`. About leaving REVEALS the Settings card that was covered under it, which slides back up by the arrival path. |
| Settings or About on the phone | The native sheet's own slide, and nothing else: the phone's host marks the page `surface--native-sheet` and the card draws no motion of its own inside it, so there are never two motions for one arrival. The handoff BETWEEN them is the host's own, on the sheet's token and curve, because the two share one presentation (see the fifth rule above). |
| The pairing screen arriving | Rises from below the bottom edge on the spring (`--motion-spring`, `--motion-spring-ease`), on both clients; it leaves by the sheet's path. |
| The loading cover | Keeps its short fade: it is held back a beat and fades in, so a connect that resolves at once never flashes it, and it fades out over `--duration-fast` once the page under it has painted. |
| The first run's own settings page | The window's content rather than a sheet over anything, so the card fades in and RISES 8px (`--motion-rise`) over `--duration-normal`. |
| A panel replacing another in the same surface (settings tabs) | The incoming panel fades in and enters from the side the reader moved TOWARD, 12px (`--motion-slide`), on the sheet's curve over `--motion-screen`. |
| A notice card appearing | Slides DOWN from above the viewport (already so, and it keeps that direction: it arrives from the edge it occupies). |
| A notice card being dismissed | Slides back UP by the same path, over `--duration-fast`. |
| **A disclosure opening or closing in place** (the gateway editor's Edit) | The panel's wrapper opens its track from `0fr` to `1fr`, and the panel underneath fades in and RISES 8px into place (`--motion-rise`), on the sheet's curve over `--motion-screen`. Closing shuts the same track by the same path, with the panel fading out in place: the arrival's rise has a direction the collapse does not, so only the opacity is mirrored. |

**Snaps, always, and an animation here is a fault:**

- **Layout.** Height, width and reflow. A view's height must be final on its first
  frame, or everything under it moves while it animates. The banner's own comment
  records this being learned the hard way.
  - **The one exception is a DISCLOSURE, and it is named rather than allowed in
    general: the gateway editor's opening and closing, and nothing else.** The space
    a disclosure takes IS the change, so there is no frame at which its height could
    already be final, and there is no compositor-only way to make room for it:
    opacity and transform cannot open a gap.
  - What animates is therefore **`grid-template-rows` on one wrapper**, `0fr` to
    `1fr` and back, with the wrapper a grid at rest as well as while it moves so the
    box it measures is the same before, during and after. The item that track is
    measured against is a **bare panel**, never the visible editor: a track will not
    shrink below the item's own margin, border and padding, and the editor has all
    three, so with the editor as the item the track floored at 29px and the closing
    press ended in a jump of exactly that height.
  - **Its content still arrives on opacity and transform** underneath the track, and
    it takes `--motion-screen` in both directions. Clipping is part of the
    moving classes only, never of the resting rule, so an element at rest is not a
    clip container and no focus ring is cut.
  - **A VIEW's height is still final on its first frame.** This does not license
    animating the window, a surface, a panel, a list reorder, or a reflow of the page
    around anything else.
- **Anything the reader triggers repeatedly or at speed**: hover, focus,
  selection, disabled, checkbox flips, the tab bar's own underline, text and
  numbers changing in place.
- **The outgoing thing, whenever two things would overlap.** A tab change hides
  the old panel at once and animates only the new one. Cross-fading two panels
  means both are on screen for the duration, which is showing the reader a view
  they did not ask for, and it needs absolute positioning to stop them stacking.
- **The Control UI.** Its content, its scroll position, its theme.
- **Values that are not view changes.** A progress bar's width is one value
  moving, not a view arriving, and it keeps its existing linear transition.

**In-place changes that deliberately snap, and each one by name.** Because the rule
above covers a change INSIDE a view, these are answers rather than omissions: every
one was found by walking our own surfaces, and every one is a case where motion
would cost the reader something.

- **A count or a status line changing where it sits.** The Problems tab's count, the
  About page's update hint, the answer line under a gateway form. These are the
  "values, not view changes" case above, and they change while the reader is looking
  at them.
- **A CONTROL appearing as the surface's own state changes.** The loading cover's
  Retry button is the clearest: it appears at the moment the attempt fails, and that
  failure is the answer the reader has been waiting on, so a hundred milliseconds of
  it fading in is a hundred milliseconds of the one control they now need. The
  pairing page's docs link is the same shape.
- **A list the reader is filtering.** The gateway search rebuilds its list on every
  keystroke. This is the "at speed" case, and an entry animating under a typing hand
  is a list that lags the keyboard.
- **An entry arriving in, or leaving, a list the page draws from state.** The notice
  history, and the certificates waiting review. These ARE transitions the rule
  covers, and the reason they are left alone is not the one above: the space an entry
  takes comes from the state rather than from a press, so it is one of many rows a
  reader may be scanning, and animating each of them makes a list of two hundred
  entries the animation. Where such a change is the reader's own doing, it is the
  at-speed case instead.

**Direction follows the change.** Motion points the way the reader moved, or the
way the thing is going:

- Moving to a tab to the RIGHT brings its panel in from the RIGHT. The incoming
  panel starts offset toward the side it is arriving from and settles at zero.
- A sheet arrives from the bottom edge and leaves back through it, the way an iOS
  sheet does.
- A notice arrives from the edge it lives on (above) and leaves back through it.

Motion that points the wrong way is worse than no motion: it tells the reader they
went somewhere they did not.

## Reduced motion

**Every rule above has a reduced-motion form, and it is part of the rule rather
than an exception to it.**

**Reduced motion is a plain fade, everywhere** (2026-09-25).
`@media (prefers-reduced-motion: reduce)` swaps every view change for
`surface-fade-in` over `--duration-normal` or `surface-fade-out` over
`--duration-fast`: the sheets, the pairing screen, the settings panels and the
editor's content all fade and nothing moves, and the editor's track snaps while its
content fades. `clawSurface.leave()` waits out that short fade rather than a slide,
so a host removes the surface as the fade ends. On the phone the native sheets and
the pairing screen take the platform's own reduced-motion cross-fade, and the pairing
screen's spring becomes a fade.

Two things this must NOT change:

- **The sequencing.** Reduced motion removes MOTION, not the readiness rule. The
  destination is still ready before it is revealed, nothing intermediate is still
  shown, and a reader with the preference set gets the same CORRECT transition,
  just without the movement.
- **The end state.** Nothing may depend on an animation having run. Every
  animated element must be at its correct resting state when no animation runs at
  all, which is also what makes a view that never painted behave.

The preference is read in the page (`matchMedia`) and never passed down from a
client, so one page cannot animate while its sibling respects the setting.

## Verifying a transition

A transition is a claim about what was on screen DURING it, so it is checked with
a recording or a burst of captures, never by its endpoints. `npm test` passing
says nothing about a view that appeared for four frames.

- Capture from the trigger to the destination being visible, at frame or
  near-frame resolution, and assert that **no frame shows a view the reader did
  not ask for**. Compare frames against BOTH ends of the journey, not just the
  destination: a frame close to where the reader came from and far from where they
  were going is the fault this file opens with.
- Report the measured duration. Compare it against the token above, since an
  animation that takes longer than `--duration-normal` is a delay.
- State the reduced-motion behaviour for the transition, and that it is the same
  sequence without movement.
- **An in-place transition is checked the same way, and in both directions.** A
  disclosure has an opening AND a closing to capture, and the closing is the half
  that gets skipped: it is the same claim about what was on screen, and a reader
  who watches a panel fold away deserves the same answer as one who watched it
  arrive. The duration is measured across the whole of each direction, from the
  press to the element being gone.
- `desktop/scripts/test-affordance-placement.js` is the worked example: it drives
  the real control, captures the composited window through the change with several
  concurrent capturers, samples the layers and the route alongside, and compares
  every frame against both ends.
