---
name: chatgpt
display: ChatGPT
packages: ["com.openai.chatgpt"]
aliases: ["ChatGPT", "chatgpt", "OpenAI"]
open: ChatGPT
description: OpenAI's official conversational AI: text Q&A, voice conversation and multimodal image recognition
---
## What it is
ChatGPT is OpenAI's official AI assistant app, package `com.openai.chatgpt`. It provides natural-language conversation, text writing, code help, image recognition and real-time voice conversation.

## Interface
The main interface is extremely simple, in three major regions:
- **Top bar**: a two-line hamburger menu on the left (opens the history sidebar and settings), the current-model switcher pill in the center (such as "ChatGPT" or a specific model label), and the new-chat pen icon at the top right.
- **Sidebar**: slides out from the left; search-chats box and "New Chat" at the top, history titles grouped by time in the middle, account information and the settings gear at the very bottom.
- **Conversation window**: the message exchange in the middle (user question bubbles on the right; ChatGPT replies on the left with copy, retry, read-aloud and rating icons).
- **Bottom input bar**: a "+" attach button (camera, photo album, document upload or search), a headphones icon (entering Advanced Voice Mode), the text input "Message", and the upward send arrow on the right.

## Features
- **Start a new conversation and switch history**:
  - Tap the pen icon at the top right to clear the current screen and start a fresh topic.
  - Open the left drawer and tap a target title in the history list to return to a past conversation and follow up.
- **Type and ask**:
  - Type the question into the bottom input box and tap the send arrow on the right. While generating, that button becomes a black square (stop-generation icon); tapping it interrupts the answer.
- **Multimodal image recognition**:
  - Tap "+" left of the input box, choose "Camera" for a live photo or "Photos" for a saved screenshot, add an explanation in the input box, then send.
- **Advanced Voice Mode**:
  - Tap the headphones icon to enter the fullscreen voice-animation orb mode, where you talk to the AI by microphone in real time without typing. Tap the bottom circular microphone to mute, and tap "x" at the bottom right to exit voice mode back to text chat.

## Known quirks
- **Voice mode covers everything fullscreen**: after entering voice mode the text UI is covered by a black animated background, and text reading resumes only after tapping "x" to exit.
- **Model quota notices**: with frequent use of advanced thinking models or an unpaid account, the UI may say "You have reached this model's limit and have been switched to the standard model".
- **Sign-in verification**: first launch or expired authorization pops up "Continue with Google", "Sign in with Apple", or an email field; this is routine sign-in security verification.
