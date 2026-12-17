# MyAndroidAssistant (v8)

A Siri-style hands-free Android AI assistant built with Kotlin, Jetpack Compose, `AccessibilityService`, and an OpenAI-compatible LLM tool-calling engine.

## Features in v8
- **Voice-Trained Wake Word:** Defaults to `"Maple"` and updates automatically whenever you say *"Please activate when I say [name]"* (or via the UI).
- **Hands-Free Continuous Conversation:** Re-opens the microphone automatically after speaking each answer until you say *"Stop"*, *"Thank you"*, *"Bye"*, or *"That's all"*.
- **Screen-Off & Background Service:** Uses a foreground microphone service, partial wake lock, and battery optimization exemption request so wake listening stays active in the background.
- **Philippine English / Taglish Recognition:** Defaults to `en-PH` with quick switching between `en-PH`, `fil-PH`, and `en-US`.
- **Cross-App UI Automation & Safety Guard:** Controls Google Maps, Messenger, TikTok, and alarms while prompting before sensitive taps (`Send`, `Pay`, `Delete`, etc.).
