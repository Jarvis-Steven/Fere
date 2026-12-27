# FERE — Your phone, made easier.

**FERE is a voice-first Android accessibility companion that helps people navigate unfamiliar digital tasks through conversation, on-screen highlights and step-by-step guidance.**

Built for **Hack4Hack Buildathon 1.0 Finale** · **PS-7: Build for Bharat's Next 100 Million** · Open Innovation.

## The problem

A smartphone can provide access to essential services, communication and information — but knowing which app to open, which button to press, or how to complete a form is not always easy. Traditional instructions often assume the user already understands the interface.

FERE is designed for first-time smartphone users, people with low digital confidence, older adults, and users who benefit from voice or visual accessibility support. Rather than simply describing a task, it tries to meet the user on the screen where the task happens.

## What FERE does

- **Voice and text input:** ask for help from the main screen or the floating companion.
- **Guided mode:** locate supported controls using Android accessibility information and highlight the next relevant action.
- **Autonomous mode:** execute supported, explicit actions where Android permits them; fall back to guidance when a change cannot be performed or verified.
- **Advisory mode:** provide instructions without requiring FERE to control the interface.
- **Floating companion:** a compact, movable mascot that stays available across supported screens, with Speak, Chat, Repeat, Done and recovery options.
- **Context-aware form guidance:** inspect visible Google Forms controls in Chrome instead of assuming a fixed list of questions. Guide the user through visible inputs and offer review at the end. Only the user submits.
- **Local command routing:** handle supported phone tasks without a Gemini request.
- **Optional online AI:** use Gemini through a Python backend for additional natural-language assistance when the connection and model are available.

## Example demo commands

| Request | Expected experience |
| --- | --- |
| "Open YouTube" | Launch the app if installed and available. |
| "How to change my brightness" | Open Quick Settings and highlight the brightness control when accessible. |
| "Make my text bigger" | Navigate to display/font accessibility settings and guide the user. |
| "How can I connect to Wi-Fi?" | Open the relevant settings and provide guidance. |
| "Turn on the flashlight" | Provide or perform the supported action, depending on mode and device. |
| "Guide me through filling this form" | Inspect a Google Form already open in Chrome and guide the user through visible questions. |
| "Show me how to create a Google account" | Assist with the account creation flow, adapting to supported page controls; the user enters and confirms private information. |
| "I need government proof of how much I earn" | Guide the user through the clearly labeled **fictional income-certificate practice portal**. |

The practice portal is a demonstration, not an official government service. It does not apply for a real certificate or collect real applicant details.

## Architecture

```mermaid
flowchart TD
    U["User: voice or chat"] --> UI["Android UI / floating companion"]
    UI --> R["Shared Kotlin task router"]
    R -->|Recognized local task| L["Local task plan and actions"]
    R -->|Additional online assistance| B["Python backend /interpret"]
    B --> G["Gemini API"]
    G --> B
    B --> R
    L --> S["FERE Accessibility Service"]
    S --> W["Visible Android or Chrome accessibility controls"]
    W --> S
    S --> H["Highlight, guide, or perform supported action"]
    H --> UI
    UI --> T["Text-to-speech and thought bubble"]
```

### Technology stack

| Layer | Technology |
| --- | --- |
| Mobile app | Kotlin, Jetpack Compose, Android Studio / Gradle |
| Screen interaction | Android Accessibility Service, accessibility nodes and overlays |
| Voice | Android speech recognition and text-to-speech |
| Local execution | Kotlin task router, Android intents and supported system actions |
| Online assistance | Python HTTP backend, Gemini API |
| Development transport | ADB reverse over USB for the optional debug backend |

### Repository structure

```text
Fere/
├── app/
│   ├── src/main/
│   │   ├── java/           Android activities, task router and accessibility service
│   │   ├── res/            UI resources and accessibility configuration
│   │   └── AndroidManifest.xml
│   └── src/debug/           Debug-specific Android configuration
├── backend/
│   └── fere_backend.py      Optional Gemini interpretation server
├── gradle/                 Gradle wrapper and version configuration
├── build.gradle.kts
├── settings.gradle.kts
└── README.md
```

Key source files:
- `MainActivity.kt` — home interface, user input and mode selection.
- `FloatingInputActivity.kt` — compact speech and chat entry from the companion.
- `FereTaskRouter.kt` — shared local intent classification and task planning.
- `FereAccessibilityService.kt` — screen inspection, overlays, guidance and supported actions.
- `LiveFormReader.kt` — visible form-control inspection.
- `PhoneTaskActions.kt` and `LocalAppCommands.kt` — device tasks and app navigation.
- `PublicServicesActivity.kt` — fictional public-services practice flow.

## Getting started

### Prerequisites

- Android Studio with the Android SDK and the JDK required by the project's Gradle configuration.
- An Android phone with USB debugging enabled, or an Android emulator.
- Python 3 and a valid Gemini API key **only if online AI assistance is needed**.

### 1. Clone and build

```powershell
git clone https://github.com/Jarvis-Steven/Fere.git
cd Fere
.\gradlew.bat assembleDebug
```

Alternatively, open the cloned folder in Android Studio, sync Gradle, select a connected device and run the app. Android Studio will configure your machine-specific SDK path. The debug APK is generated at:

```text
app/build/outputs/apk/debug/app-debug.apk
```

### 2. Install and enable FERE

For a USB-connected Android phone, using PowerShell and the default Windows Android SDK location:

```powershell
$adb = "$env:LOCALAPPDATA\Android\Sdk\platform-tools\adb.exe"
& $adb devices
& $adb -d install -r ".\app\build\outputs\apk\debug\app-debug.apk"
```

If the SDK is installed elsewhere, adjust the ADB path. For an emulator, use the corresponding emulator device selector instead of `-d`.

1. Open FERE and finish the initial setup.
2. In Android Settings, enable the FERE accessibility service.
3. Grant microphone permission if prompted for voice input.
4. Select **Guided**, **Autonomous** or **Advisory**.
5. Use **Launch Floating FERE** to access the companion across supported apps.

Android may restrict accessibility settings for sideloaded apps; enable access only if you trust the app and understand its permissions. Settings paths vary by device.

### 3. Optional: start the Gemini backend

Local supported commands do not require the backend. For online assistance, start the debug server in a separate PowerShell window from the repository root:

```powershell
py -u backend\fere_backend.py
```

Enter your own Gemini API key when prompted. The server should listen on port **8766**. If your server requires an environment variable instead, set `GEMINI_API_KEY` locally (never commit it).

In another PowerShell window, connect the phone to the local backend:

```powershell
$adb = "$env:LOCALAPPDATA\Android\Sdk\platform-tools\adb.exe"
& $adb -d reverse tcp:8766 tcp:8766
```

For an emulator, use `-e` instead of `-d` if only one emulator is connected. Keep the Python server running and verify the USB connection. Debug online requests use `http://127.0.0.1:8766/interpret` through ADB reverse; this is not a publicly deployed production backend.

A local backend test:

```powershell
Invoke-RestMethod -Uri "http://127.0.0.1:8766/interpret" -Method POST -ContentType "application/json" -Body '{"text":"Show me how to create a Google account"}'
```

If online generation returns quota or service-availability errors, wait for the API to recover or use supported local commands. **Never embed a Gemini API key in the APK or push it to GitHub.**

## PS-7 requirement coverage

| Official requirement | Current prototype status |
| --- | --- |
| Low-end Android usability and useful screen in under 3 seconds on throttled 4G | Local routing is designed to reduce network dependence. The specified low-end device, throttling and startup benchmark have not been measured. |
| End-to-end support for two Indian languages | Not yet verified. Voice input and output use Android speech services; full regional-language intent, content and response support remains future work. |
| Core task works offline or through dropped connections, with later sync and no loss | Partial: supported typed local phone commands and form-control inspection do not require Gemini. External pages, online speech recognition and unknown AI requests may require connectivity. Offline-to-online durable synchronization is not implemented/verified. |
| Test with three real target users outside the team and show resulting changes | Developer testing on a physical Android phone has informed improvements. The three-person external field test and its evidence have not been verified. |
| Accessibility stretch goal | Implemented voice-first interaction, visible target highlights, step-by-step assistance, movable companion and font-size guidance. |

## Working product and known limitations

The development build has been tested by the project developer on a physical Android phone. Iterations addressed speech recognition, screen-dependent guidance, floating companion positioning, end-of-form handling and dismissal of completed-task messages.

- **Exact autonomous brightness adjustment remains unreliable on the tested Samsung device.** Guided brightness control is the recommended demo path.
- Accessibility node names, ranges and positions differ across Android versions, app versions and manufacturers. FERE cannot guarantee a highlight or action for every screen.
- The form reader is semantic accessibility inspection, not OCR or a universal browser agent; some controls or labels may be unavailable.
- Online AI depends on the backend, a working network, a valid key and Gemini availability/quota.
- The current prototype is not an unrestricted phone-control agent. It requires explicit permission and supports a limited set of deterministic actions.
- Some flows are advisory or require user confirmation. FERE does not automatically submit forms or create accounts on a user's behalf.
- No production deployment, universal device compatibility, quantified latency or user-study results are claimed.

## Privacy and user control

The accessibility service is opt-in and can be disabled in Android Settings. Local form guidance uses exposed screen semantics; it is designed not to read editable answer values or password fields. The user enters account credentials, personal form answers and final submissions themselves.

Supported local tasks avoid the Gemini backend. Online queries send user-entered request text for interpretation, so avoid putting confidential information in an online query. Keep API keys and private configuration on your machine. This is a hackathon prototype, not a security-audited product.

## Roadmap

- Validate startup latency on low-end devices and throttled networks.
- Implement and test Tamil and Hindi end-to-end intent routing, guidance and voice responses.
- Improve device-specific action verification and brightness handling.
- Add resilient offline state persistence and safe synchronization.
- Test with at least three representative users and measure independent task completion, recovery rate and time to finish.
- Extend screen-aware guidance to additional everyday services without sacrificing user control.

---

**FERE's aim:** help people use their own phones with greater confidence and independence, rather than requiring them to memorize every interface.
