---
name: slack
display: Slack
packages: ["com.Slack"]
aliases: ["Slack", "slack"]
open: Slack
description: Workspace communication and collaboration: workspaces, channels, direct messages and thread replies
---
## What it is
Slack is an enterprise and team workspace communication and collaboration app, package name `com.Slack`. Content is isolated by workspace, and internally organised into public/private channels, direct messages (DMs) and topic threads (Threads).

## Interface
The bottom navigation usually has four tabs: "Home", "DMs", "Activity", "You" (some versions include Catch Up to-dos).
- **Home and channel drawer**: at the top left is the current workspace avatar and name (tap or swipe left to bring up the workspace switch panel and settings); in the middle or right is a search bar or magnifier; below, categorised: unread messages, Threads, public channels (prefix `#`), private channels (prefix small lock), externally shared channels and Canvases.
- **Channel chat page**: at the top are the channel name, member count, search and headphone icon (Huddle instant audio); in the middle the message timeline; at the bottom the message input box, supporting quick input, `@` members, emoji reactions and the attach-file "+".
- **Thread reply page**: tap "X replies" below a message in a channel to enter. At the top it is marked "Thread" with the owning channel name, on the right a follow bell; the bottom input box carries an "Also send to #channel" checkbox.

## Features
- **Confirm the current workspace and channel**:
  - A user may have joined multiple enterprise or community workspaces at once. On opening the app, first check the workspace avatar at the top left and the current channel title. If the target channel is in another workspace, tap the avatar at the top left to bring up the sidebar and switch workspace.
- **Thread replies**:
  - Team communication emphasises replying inside topic threads. Long-press a message or tap the reply count below a message card to enter the Thread. Type and send in the input box; if unnecessary, **never tick "Also send to #channel"**, to avoid flooding a public channel.
- **Send messages and rich text**:
  - The input box supports bold, italic, strikethrough, code blocks and bullet-list formatting. Use `@` to mention a specific member, or `@here`/`@channel` to alert everyone.
- **Search to locate history**:
  - Tap global search and use syntax filters: `in:#channel` limits the channel, `from:@member` specifies the speaker, `has:link` finds links.

## Known quirks
- **Leftover state and deep threads**: quitting and reopening often stays directly in a deep Thread or DM chat, so the Home channel list is not visible. Tap the top-left "back arrow" to return level by level.
- **Accidental Huddle**: the headphone switch at the top right of a channel is an instant voice room; tapping it immediately starts the microphone and broadcasts an entry chime; never turn it on casually.
- **Permission and archive limits**: a channel archived by an admin shows "This channel has been archived and is read-only" at the bottom, and no new content can be entered.
- **Two-factor authentication and SSO interception**: on first use or when a token expires, a browser or authenticator may be invoked for SSO sign-in authentication.
