---
name: youtube
display: YouTube
packages: ["com.google.android.youtube"]
aliases: ["YouTube", "youtube", "YT"]
sites: ["youtube.com"]
open: YouTube
description: Long videos, Shorts, channel subscriptions and playlists
---
## What it is
YouTube is Google's global video-streaming platform app, package name `com.google.android.youtube`. See `youtube.com` for website knowledge.

## Interface
The bottom navigation usually contains five tabs: "Home", "Shorts", "+ (Create)", "Subscriptions", "You (personal centre and library)".
- **Home**: at the top left is the YouTube icon, on the right a cast button, notification bell, search magnifier and avatar. The body feed mixes long-video cards, Shorts shelves and community posts.
- **Video playback page**: the upper half is the video playback window, the lower half in order shows the video title, the small arrow to expand the description, channel avatar and name, "Subscribe" button, like/dislike, share, Remix, download, save-to-playlist buttons. Further below is the "Comments" overview entry (showing total comment count and hot pinned comments).
- **Shorts screen**: a full-screen single-column vertical swipe feed, with like, dislike, comment, share, Remix and original-sound spinning vinyl icons arranged top to bottom on the right.
- **Mini-player**: when swiping down from a long-video playback page or pressing Back, the video shrinks to a bottom-floating strip or small window, with play/pause and close buttons.

## Features
- **Handling leftover playback state**:
  - If on opening the app the bottom or bottom right is still on an unfinished mini-player from last time, **do not mistake it for full-screen playback**. For a new search, tap the top magnifier directly; to close the old video, tap the "x" at the right of the mini bar.
- **Search and precise filtering**:
  - Tap the top magnifier to enter search. After searching by keyword, tap the funnel/filter button at the top right to filter by "Upload date" (last 1 hour, today, this week, this year), "Type" (video, channel, playlist, movie) and "Duration" (under 4 minutes, 4-20 minutes, over 20 minutes).
- **Playback and controls**:
  - Tap the playback window to show the control overlay: pause/play, forward 10 seconds, back 10 seconds, previous episode, next episode.
  - The gear icon at the top right adjusts "Quality", "Playback speed" (0.25x to 2x), "Subtitles (CC)", "Loop playback".
- **Engagement and favourites**:
  - Like/dislike, save to an existing or custom "Playlist".
  - Tap the "Comments" area to slide up a comments drawer from the bottom, where you can write a reply in the input box or like others' comments.

## Known quirks
- **Pre-roll and mid-roll ads**: non-Premium users often get 5-15 second ads inserted at the start or middle of playback. For skippable ads, a "Skip Ads" button appears at the bottom right after 5 seconds of playback; wait until it is clickable before tapping; unskippable ads must play to the end.
- **Premium full-screen popup**: on first open or periodically, a "Try YouTube Premium" promotion overlay may pop up; tap the "x" at the top left or "No thanks" to close it.
- **Top bar lost in Shorts**: in Shorts mode the regular search bar and top bar are not shown; tap another bottom tab or press the system Back key to exit Shorts and return to the main screen.
- **System notifications and picture-in-picture permission**: leaving on first playback may request "Picture-in-picture" or system notification permission; the popup belongs to the system layer.
