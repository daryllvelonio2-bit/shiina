---
name: wechat
display: WeChat
packages: ["com.tencent.mm"]
aliases: ["WeChat", "weixin", "wechat"]
sites: []
open: WeChat
pace: careful
description: Chat, official accounts and social
---
## What it is
WeChat is a chat and social app, package name `com.tencent.mm`.

## Interface
The main structure is usually the chat list, contacts, Discover and the profile page, with the exact layout varying by version, account status and font settings. Top search returns contacts, group chats, chat history, mini-programs and official accounts together, grouped in the results.

## Features
- **Conversations**: unread marks, pinned items, drafts, service notifications and regular messages are all in the list and easily confused. Display names, remark names, group names and avatars may look similar; the title after entering a conversation is the actual counterpart. Text in the input box is only a draft; your own bubble appears in the conversation only after sending. In group chats each message has a speaker.
- **Official accounts**: content is separate from personal conversations.

## Known quirks
- The conversation list and chat page are custom-drawn screens, and on some models the accessibility tree may be unreadable (`treeQuality=unusable`): elements are empty, and screen reading, tapping, typing and scrolling are all unavailable, leaving only a fallback to "screenshot + visually locate coordinates" to tap. This relates to WeChat's accessibility mode being off by default.
- Turning on WeChat's "Accessibility Mode" significantly improves readability: in WeChat go to "Me > Settings > General > Accessibility" and turn on the accessibility options (menu names may differ slightly by version). Once on, widgets in the list and chat page are basically all readable.
- When the tree is empty and taps do not respond, first confirm the right window/page is selected and you are not stuck on a system popup (such as the "Choose an app to use" clone chooser on some models), rather than repeatedly retrying the same position with different coordinates.

## Common flows
- **Post a Moment**: from the bottom "Discover" enter "Moments"; at the top right the camera selects photos, or long-press the camera to post text only; the menu names at each step before posting are in `references/send-moments.md`.
