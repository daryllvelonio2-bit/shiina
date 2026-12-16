---
name: toutiao
display: Toutiao
packages: ["com.ss.android.article.news"]
aliases: ["Toutiao", "TouTiao", "toutiao"]
sites: []
open: Toutiao
description: News information feed, short videos and a mall
---
## What it is
Toutiao is a news app, package name `com.ss.android.article.news`. It has an article feed, vertical videos and a mall.

## Interface
Bottom tabs: Home, Videos, the centre "+" (publish), Mall, and furthest right the Profile page (shows "Not signed in" when signed out).
- **Home**: at the top is a search box (rotating recommended hot words shown in the box) and "Doubao AI" on the right; below a row of channels: Following, Recommended, Hot List, Discover, Current City, Videos, etc., and furthest right the "Listen mode switch". Content is a recommended feed; each item has a title, source and comment count.
- **Videos**: full-screen vertical videos, switch by swiping up/down; at the top are a search button, channels (Following, Featured, Recommended, Find Short Dramas), publish, more panel; on the right are author avatar (add follow), like, comment, favourite, share.
- **Mall**: the top channels are Livestream, Mall, National Subsidies, below there is a product search box, cart and my orders, check-in, claim coupons, followed stores, shopping messages and other entries, and further below a product feed.
- **Profile page**: when signed out, tapping in goes to the sign-in page, with "Settings" at the top right.

## Features
- **Search**: enter via the Home search box. At the top are back, an input box, camera icon, "Search" button; below are recommended words, search history (with delete), and groups "Guess what you want to search", "Toutiao Hot List", "Film and TV Hot Search", and at the bottom an "AI Search" switch, "Voice Search" and an incognito-search-mode switch.
- **Settings**: scan, privacy settings, dark mode, elder mode, font size, article-detail swipe method, auto-enable reading mode, clear cache, audio settings, playback and network settings, push-notification settings, safe-browsing settings. When signed out, enter from the top right of the sign-in page.

## Known quirks
- When signed out, opening it shows a sign-in page ("One-tap sign-in" using a Douyin account, plus "Other sign-in methods"); the top-left "Close" can dismiss it, and Home and Videos work without signing in.
- Just after opening, the app's own notification prompt "Allow Toutiao to send notifications?" may be stacked on top, with buttons "Always allow" and "Not now".
- The Home search box's element name is the currently rotating hot word, not user input. The search page input box also pre-shows a recommended word.
- In the Home feed, titles are often split one character per element; the whole title is in the name of the outer tappable element.
- Entering the mall may pop up a large check-in-cash popup ("Link Douyin and claim"), with a closing "x" below; this popup exposes no readable elements.
- The mall page's element list is basically only the top channels and bottom tabs; the search box, entries and products must be viewed on screen. When signed out, product prices are incomplete, with a bottom prompt "Sign in to view product prices".
