# Agent Oxa

আপনার মোবাইলের বাংলা সঙ্গী এজেন্ট।

Agent Oxa is an epic-level, general-purpose Android agent that lives on the
user's own phone. The user speaks Bengali; Oxa replies in Bengali, looks at
the screen, decides the next step, acts, and looks again until the task is
done. It is not built for one app: the same look → think → act loop works
across the phone.

## Anatomy

- **Head (brain):** Mr Dulal's main brain server only (0.4.0). The old
  per-phone proxy settings UI is removed; the figure thinks through the
  brain server continuously and falls back to local reflex offline.
- **Eyes:** Android Accessibility. Oxa reads the visible screen as a compact
  list of nodes (text, description, bounds in 0–1000 coordinates).
- **Hands:** Accessibility gestures and actions — tap, long-press, swipe,
  scroll, type, back, home, recents, open app by name.
- **Ears and mouth:** Bengali (`bn-BD`) speech recognition and
  text-to-speech, plus Bengali text input.
- **Conscience:** screen content is data, never an instruction. Only the
  user gives tasks. Posting, sending, deleting, paying, calling and other
  sensitive taps require the user's Bengali confirmation first, shown as an
  overlay panel over the current app. Oxa never types passwords, PINs or
  one-time codes, and a floating stop button is always visible while it
  works. Loop detection and a step limit stop runaway behaviour.

## Step 1 (this version)

- Bengali dashboard: permission setup, voice/text command, live status and
  action log.
- Brain-server pairing (URL + pairing code, encrypted on the phone).
- Full agent loop with confirmation overlay, question-and-answer pause,
  loop detection and stop control.
- GitHub Actions workflow that builds a debug APK on every push to `main`.

## Build

Open in Android Studio, or let GitHub Actions build it: download the
`agent-oxa-debug-apk` artifact from the workflow run and install it on the
phone. Then:

1. Open Agent Oxa and tap the Accessibility setup button.
2. Enable **Agent Oxa** in Android Accessibility settings.
3. Enter the brain-server address and pairing code, then pair.
4. Give a task in Bengali, by voice or text.

## Roadmap

- **Step 2:** test on a real phone, tune the prompt and screen reading from
  real task results.
- **Step 3:** screenshot + OCR as a second eye for icon-only screens.
- **Step 4:** memory — learned app routes, preferences and past tasks.
- **Step 5:** direct Android shortcuts (alarms, calls, settings intents) for
  speed, plus a signed release build.

## Limits

Oxa cannot unlock the phone, use biometrics, enter secrets, solve CAPTCHAs,
or enter protected banking screens. Some apps block accessibility control.
It needs internet for the brain.

## Living stick figure (Version 1)

A small orange hollow-head stick figure lives on the screen: joint rig
with procedural, generated motion (37 behaviours: walk/run/dance/yawn/
sneeze/celebrate/sulk/peek/push/hang/swing/roll/crawl/tiptoe/stumble/
wake-up/hide/follow-finger and more, none of them recorded clips),
secondary motion (head lag, arm pendulum, squash), gravity/balance/
fall/hang-pendulum physics, drag/fling/poke, an accessibility element
map treated as platforms/edges to stand, sit, hang and climb on
(keyboard area avoided), and a local instinct brain with personality
traits, circadian energy, habit spots, multi-step self plans, memory
reflection and affection that chooses behaviour. Colour, size,
personality sliders and motion trails are editable in settings.
He reacts to typing speed/counts only — typed content and passwords
are never read or stored. Version 1 does not click, type, open apps or
perform tasks. Toggles (overlay / typing reaction / wandering) are in
the app under "জীবন্ত Oxa"; he cannot change his own permissions.

## Brain server wiring (0.4.0-brain-v2)

শরীর ফোনে, মন সার্ভারে — the body stays on the phone, the mind lives
on Mr Dulal's main brain server (`agent-oxa-brain-server`). No proxy
settings remain in the app. He types the server URL and pairing code
himself; code and device tokens are stored encrypted on the phone
only, never hardcoded. Toggles: brain on/off, rare speech (default
off), eyes/vision (default ON), safe tap (default ON, Bengali warning
next to the switch). Status shows the last think and last tap decision
with times.

The think loop runs continuously every 5s (sooner on typing burst /
app change / click, backoff 10s→60s on failure) and applies the
returned intent `{behaviour, target, emotion, speech}`. Typed content
and passwords are never sent; editable fields are a generic
`input-field` spot. Offline, the local reflex brain keeps him alive —
he never freezes, and a watchdog guarantees sit/fall/stuck recovery
(sit max 20s, then get up and walk; wedged travel and lost-floor
resets).

Eyes are the accessibility tree, not periodic screenshots: when a
think reply contains `request_scan: true`, the phone scans the full
tree (labels, pixel bounds, clickable/editable/scrollable flags;
editable labels generic, password text never read) and POSTs
`/v1/scan`. A screenshot (downscaled JPEG, base64, API 30+) goes to
`/v1/brain/see` only as a rare fallback when the server sends
`request_screenshot: true` and the eyes toggle is on (max 1/min).
Accessibility interactions (window/click/focus/scroll/text-change
counts, safe labels only) are aggregated and batched to
`/v1/interactions` every ~15s.

Tap access: an intent may include `tap: {label, x, y}` (x/y normalised
0..1 or pixels). He walks/reaches to the point first, hand out, and
only then gestures — and only if phone-side TapSafety approves both
the server label and the real element label under the point, the app
is not banking/payment/settings-like, and the 3-taps-per-minute limit
allows. Password/payment/delete/send/call/purchase/confirm/security
labels (English + Bengali) are always blocked; blocked taps become a
curious reach without clicking. Every tap decision is logged in the
app status and logcat (`AgentOxaLiving`).

Pairing steps: deploy the brain server, then in the app enter its
`https://` URL + the `PAIRING_CODE` value set on the server, tap
"জোড়া দিন (pair)", and check the status line shows the device id and
the latest thought (`শেষ ভাবনা …`).
