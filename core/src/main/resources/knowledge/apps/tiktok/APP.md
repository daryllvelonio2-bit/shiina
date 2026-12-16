---
name: tiktok
display: TikTok
packages: ["com.zhiliaoapp.musically"]
aliases: ["TikTok", "tiktok", "Douyin overseas version"]
open: TikTok
pace: careful
description: Short-video and livestream social: recommended feed, creation, search and direct messages
---
## What it is
TikTok is a globally popular short-video and livestream social app, package name `com.zhiliaoapp.musically`. It is the international counterpart of Douyin. It has strict automated risk control, so browsing operations must keep a measured pace (`pace: careful`).

## Interface
The bottom navigation contains five tabs: "Home", "Friends", "+ (Create)", "Inbox", "Profile".
- **Home**: at the top centre you can switch "For You", "Following", "Friends", "LIVE"; at the top right is a search magnifier. The body is a single-column full-screen vertically swiped short-video feed.
- **Right interaction tool column**: arranged top to bottom are the publisher avatar (with a follow red-circle plus), heart like icon (showing like count), bubble comment icon (showing comment count), yellow bookmark favourite icon, share arrow (forward, send DM, copy link) and the spinning music-original vinyl record at the bottom right.
- **Search page**: entered from the magnifier at the top right of Home, supporting filtering by "Top", "Users", "Videos", "Sounds", "LIVE" and "Hashtags" categories.
- **Inbox**: at the top are DM chat conversation entries and online contacts, below a summary of system notifications and interaction messages (likes, comments, new followers).

## Features
- **Full-screen swipe browsing and staying judgement**:
  - Swipe up lightly to switch to the next recommended video, swipe down lightly to go back to the previous video.
  - Tap anywhere on the screen to pause/resume video playback.
- **Interaction and reading comments**:
  - Double-tap the video picture or tap the heart on the right to like.
  - Tap the bubble icon to slide up a half-screen comments drawer from the bottom, supporting scrolling up/down to read top comments, liking quality comments, or writing a reply in the bottom "Add comment..." box. Swipe the drawer down or tap the "x" at the top left to close comments.
- **Follow creators and audio originals**:
  - Tap the "+" below the author avatar to follow directly; or tap the author avatar/username to enter their home page and view all their published works and pinned works.
  - Tap the spinning record at the bottom right to enter that background music (Sound) aggregation page and view other popular videos using the same BGM.

## Known quirks
- **Risk control and too-fast swiping blocks**: high-frequency paging or rapid repeated taps in a short time triggers swiping freezes or a verification-code puzzle challenge; `pace: careful` must be followed.
- **Forced sign-in/register blocking popup**: after browsing several videos while signed out, an unskippable full-screen "Sign in to TikTok" page often pops up (supporting Google, Facebook or phone-number sign-in).
- **Livestreams mixed into the feed**: a currently livestreaming room occasionally appears in the recommended flow (the picture carries a "LIVE" red mark and its layout differs from regular short videos); swipe up to pass it quickly.
