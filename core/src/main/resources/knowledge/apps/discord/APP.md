---
name: discord
display: Discord
packages: ["com.discord"]
aliases: ["Discord", "discord", "DC", "gaming"]
open: Discord
description: Community and voice/text chat: servers, channels, direct messages and friends
---
## What it is
Discord is a community communications app, package name `com.discord`. Content is organised by servers (Guilds) and channels, and it also supports direct messages (DMs) and voice calls.

## Interface
The bottom navigation usually has four tabs: "Servers", "Direct Messages", "Notifications", "You (Profile)" (some versions have a separate Search tab).
- **Server and channel drawer**: on the left is the server list (the Direct Messages entry at the very top, icons of joined servers below it, and "Add +" and "Explore" at the bottom). Tapping a server expands its categories and channel list (#text channels, voice channels, announcements, forums).
- **Chat screen**: the top shows the current channel name (`#channel-name`) or the DM partner, the left side has the back/drawer hamburger button, and the right side has search, notifications and the member list. At the bottom is the input area: attach-file "+", Nitro gifts, GIFs, stickers, and the text input "Message #...".
- **Direct Messages page**: at the top are search and a "New DM" button, showing friends' online status and recent DM conversations.

## Features
- **Determine where you currently are (avoid being misled by leftover state)**: 
  - Opening the app often directly restores the screen from when you last quit (such as a deep channel, post or DM in a particular server).
  - **Do not post unrelated messages or search unrelated content in the channel you are currently in**. To send a DM, first switch to the bottom "Direct Messages" tab; to go to another server, first tap the back/drawer button at the top left to return to the server list, then switch to the target.
- **Find and send channel messages**:
  - Pick the text channel in the server channel list and enter it.
  - Type text in the bottom input box and tap Send. To reply to a specific message, long-press it and choose "Reply".
- **Search scope differences**:
  - The search bar at the top of a channel defaults to the current channel (`in:#...`) or the current server.
  - To search people or servers globally, use the Search/Explore entry in the bottom navigation.
- **Voice channels**: tapping a voice channel pops up a preview panel; you only join after tapping "Join Voice"; a green call bar stays at the top, and tapping the hang-up button at the top right disconnects.

## Known quirks
- **Leftover state**: quitting and reopening stays in the last channel. To carry out a new task, first observe the title at the top and the back button at the top left, go back to the top level, then navigate.
- **No permission to speak**: in a read-only channel (such as announcements or rules), the bottom input box becomes "You do not have permission to send messages in this channel" and is greyed out; never try to type here.
- **Slow mode**: a countdown bar shows below the input box, and you cannot send messages continuously before the countdown reaches zero.
- **New-server rules confirmation**: just after entering a new server, a "complete a few steps before speaking" popup often appears at the bottom; tap "Done", tick agreement to the rules to unlock typing.
- **Forums and Threads**: a forum channel requires tapping a specific post topic first before you can reply inside the post.
- **Full-screen image/file picker**: when tapping "+" expands the media picker, pressing Back usually closes the picker first.
