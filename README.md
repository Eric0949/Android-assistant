# MyAndroidAssistant

A native Android voice assistant built with **Kotlin**, **Jetpack Compose**, **SpeechRecognizer**, **TextToSpeech**, **App Intents**, an **AccessibilityService**, an **OpenAI-compatible LLM client (`LlmClient.kt`)**, a **Floating Overlay Bubble (`FloatingAssistantService.kt`)**, **Multi-Step UI Automation**, **Customizable Safety Confirmation Prompts (`SafetyGuard.kt`)**, and **GitHub Actions CI**.

## Features
- **Custom Sensitive Keywords UI (`SafetyGuard.kt` & `MainActivity.kt`):** Edit, add, remove, or reset protected button words (such as `send`, `pay`, `delete`, `transfer`, `confirm`, `post`, `call`) directly inside the app. Whenever the assistant attempts to tap a matching label, it shows an overlay confirmation prompt (`Allow` / `Cancel`).
- **Automatic APK Builds (`.github/workflows/android.yml`):** Every push to `main` or `master` automatically compiles `app-debug.apk` in GitHub Actions and attaches it under the **Actions** tab as a downloadable artifact.
- **Multi-Step UI Automation Loop:** Opens an app (e.g., Messenger), waits for it to load (`wait_and_read_screen`), re-reads live screen nodes after each step, and chains taps/typing up to 8 turns per command.
- **Floating Assistant Bubble (`FloatingAssistantService.kt`):** Draggable overlay button that stays on top of Google Maps, Messenger, and TikTok.
- **LLM Brain with JSON Tool-Calling (`LlmClient.kt`):** Connects to any OpenAI-compatible `/v1/chat/completions` endpoint (OpenAI, OpenRouter, Groq, Ollama, vLLM, etc.).
- **Direct App Intents (`AppIntents.kt`):** Start Google Maps turn-by-turn navigation, open apps by package name, and set alarms.

## Building via GitHub Actions (No Android Studio Needed)
1. Upload the contents of this folder to a new GitHub repository (`main` branch).
2. Open the **Actions** tab on GitHub and wait ~2–3 minutes for **Build Android Debug APK** to finish.
3. Click the completed workflow run and download **MyAndroidAssistant-debug-apk** from the **Artifacts** section.
4. Unzip and install `app-debug.apk` on your Android phone (API 26+).

## Device Setup Instructions
1. Grant **Microphone** permission when prompted.
2. Tap **API Settings** in the app to enter your Base URL (e.g., `https://api.openai.com/v1`), API Key, and Model Name (e.g., `gpt-4o-mini`).
3. *(Optional)* Tap **Safety Keywords** to customize which button labels require confirmation before tapping.
4. Enable **Accessibility Service** (`Settings > Accessibility > Installed apps > MyAndroidAssistant`).
5. Grant **Display over other apps** permission, then tap **Start Floating Bubble (Over Apps)**.
