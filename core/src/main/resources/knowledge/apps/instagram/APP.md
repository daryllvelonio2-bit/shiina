---
name: instagram
display: Instagram
packages: ["com.instagram.android"]
aliases: ["Instagram", "instagram", "IG", "ins", "photo wall"]
sites: ["instagram.com"]
open: Instagram
pace: careful
description: Photo and Reels short-video social: feed, stories, explore and direct messages
---
## What it is
Instagram is a global photo and short-video social platform app, package name `com.instagram.android`. See `instagram.com` for website knowledge. Because the platform has strict anti-scraping mechanisms, browse at a measured pace (`pace: careful`).

## Interface
The bottom navigation contains five tabs: "Home (Feed)", "Search and Explore", "+ (Create)", "Reels", "Profile".
- **Home (Feed)**: at the top left is the Instagram header, on the right the notification heart and direct-message chat entry (paper-plane/Messenger icon). At the very top is a horizontally scrolling row of circular "Stories" avatars; the body is a single-column photo/video feed.
- **Post card**: at the top are the publisher's avatar, username, location and three-dot more menu; in the middle a single image, multi-image carousel (with a small dot indicator at the bottom) or video; below are heart like, bubble comment, paper-plane share, bookmark save, and further below the like count, caption body text and "View all X comments".
- **Explore page**: a grid of popular photos and short videos, with a global search box at the top.
- **Reels screen**: a full-screen immersive vertical video feed, with like, comment, share, save and audio entries arranged vertically on the right.
- **Direct Messages**: entered from the paper plane at the top right of Home, containing a recent-conversation list, follower active circles and a search box.

## Features
- **Prevent leftover state and return by level**:
  - If on opening the app you are still in a full-screen Reels playback page or a deep DM conversation, the bottom navigation may be hidden. Tap the back arrow at the top left or press the system Back key to exit the current module and return to the main Home.
- **Browse Stories**:
  - Tap an avatar circle to enter Stories. Each story auto-advances after a few seconds; tap the right half of the screen to jump quickly to the next, tap the left half to go back to the previous; swipe down from the top to close Stories.
- **Browse multi-image carousels**:
  - For a carousel post with a small dot indicator, **swipe left horizontally** in the image area to browse subsequent images or attached videos.
- **Interact and comment**:
  - Double-tap an image or tap the heart icon to like; tap the bubble icon to slide out the comments drawer, write a reply in the bottom input box and tap "Post".

## Known quirks
- **Screenshot policy and all-black confusion prevention (FLAG_SECURE)**:
  - Most regular feed and public post pages can be read normally on most models, so screenshots and visual analysis can be attempted as usual.
  - But in Vanish Mode DMs, View Once media, or a strict privacy mode on some models, the system enables `FLAG_SECURE` screenshot protection, causing screenshots to appear all black.
  - **If you encounter an all-black screen, do not be confused and do not misjudge it as a crash or freeze**: you can seamlessly switch to reading accessibility node text (`interfaces`) to identify UI elements and text, or press Back to exit the protected screen directly. A screenshot of single-view media in DMs may also alert the other party, so do not trigger it unless necessary.
- **Rate limiting and risk control (Pace Careful)**: continuously fast liking, frequent fast swiping or bulk DMing in a short time triggers a "Please try again later" operation-limited block; leave intervals between operations.
- **DM entry is not in the bottom bar**: Instagram's bottom bar has no separate Direct Messages tab; the DM entry is fixed at the top right of Home. If you are not currently on the Home tab, you must first switch to the first "Home" tab at the bottom to see the DM entry.
- **Save login info and contacts-sync popups**: after signing in or updating, full-screen prompts "Save your login info?" and "Find your Facebook friends" often appear; tap "Not Now" to skip.
- **Full-screen posting mode**: tapping the middle "+" enters a full-screen camera or gallery picker; tap the "x" at the top left to cancel and exit.
