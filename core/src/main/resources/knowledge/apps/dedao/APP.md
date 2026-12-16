---
name: dedao
display: Dedao
packages: ["com.luojilab.player"]
aliases: ["Dedao", "dedao", "Dedao App"]
sites: []
open: Dedao
description: Knowledge courses, audiobooks, e-books and a learning community
---
## What it is
Dedao is a knowledge-learning app, package name `com.luojilab.player`. It has paid courses, audiobooks, e-books, livestreams and a learning community.

## Interface
Bottom tabs: Home, Listen and Read Books, Knowledge City, Learn, and furthest right the Profile page (shows "Not signed in" when signed out). Most tabs have a search box at the top, with points, Recent Learning, Messages or Settings icons on the right.
- **Home**: to the right of the search box are growth tasks / redeem points for gifts, Recent Learning, and Message Center; below are channels: Recommended, Courses, Long Talk, AI Study Circle, etc. (sometimes a campaign channel is inserted); the Recommended page has operation banners, a row of entries (Dedao Rankings, Dedao Courses, Listen and Read Books, Dedao Points, All Categories, etc.), column content, and livestream previews.
- **Listen and Read Books**: at the top, split into My Membership, Audiobooks, E-books, etc.; there is an audiobook membership sign-up strip, New Books, Experts Explain Books, House Treasures, Knowledge Map, category entries, and below that Daily New Arrivals and Blockbuster New Books.
- **Knowledge City**: community activity, split into Videos, Following, Recommended; each post has author, time, body text (can be "Expand"), forward, comment, like, share.
- **Learn**: your own learning content; when signed out there is only "Sign in / Sign up".
- **Profile page**: avatar (tap to sign in/sign up), credits, Today's Learning, medals, certificates; "My Account" (account balance, coupons, orders, cart, membership, event tickets, points); "My Content" (notes, recent learning, downloads, favorites/lists, subscription notifications); invite friends. The gear at the top right is Settings.

## Features
- **Search**: enter via the search box at the top. There is an input field, a voice button, and "Cancel"; below are search history (with delete), then rankings for Hot Searches, Discover, Courses, Audiobooks and E-books tabs.
- **Settings**: account/binding settings, address management, security center, personal identity verification, privacy settings, background playback optimisation, night mode, message notifications, one-tap note taking, software upgrades, add home-screen widgets, version notes, clear cache, about us.

## Known quirks
- When signed out, opening the app first goes to the phone-number sign-in page (send verification code, password sign-in, WeChat sign-in); the back button at the top left can skip it, and browsing works without signing in.
- After opening, a full-screen campaign ad often pops up, with a close button at the bottom (resource ID `close`, no name).
- Switching to some tabs for the first time may show a guidance hint (e.g. "Your recent learning moved here"), which blocks taps; dismiss the hint before switching.
- The word in the search box rotates, and element names change with it; tapping by element may report the element is stale, so tap by position instead.
- Most icons at the top right (points, recent learning, settings) have no name, only a resource ID; settings for example is `settingImageView`.
- In the element tree you cannot tell which bottom tab is selected; look at the screen.
