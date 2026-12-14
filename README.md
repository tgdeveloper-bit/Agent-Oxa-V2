# Agent Oxa

আপনার মোবাইলের বাংলা সঙ্গী এজেন্ট।

Agent Oxa is an epic-level, general-purpose Android agent that lives on the
user's own phone. The user speaks Bengali; Oxa replies in Bengali, looks at
the screen, decides the next step, acts, and looks again until the task is
done. It is not built for one app: the same look → think → act loop works
across the phone.

## Anatomy

- **Head (brain):** a Groq model reached through the user's own proxy
  servers, using an OpenAI-compatible `chat/completions` API. Up to six
  endpoints can be configured; they are used in rotation and as failover,
  and rate limits (HTTP 429) are respected.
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
- Settings for up to six proxy endpoints, model name (default
  `openai/gpt-oss-120b`) and an API key encrypted with the Android KeyStore.
- Full agent loop with confirmation overlay, question-and-answer pause,
  loop detection and stop control.
- GitHub Actions workflow that builds a debug APK on every push to `main`.

## Build

Open in Android Studio, or let GitHub Actions build it: download the
`agent-oxa-debug-apk` artifact from the workflow run and install it on the
phone. Then:

1. Open Agent Oxa and tap the Accessibility setup button.
2. Enable **Agent Oxa** in Android Accessibility settings.
3. Enter your proxy server address(es), model and key, then save.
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
