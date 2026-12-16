---
name: spotify
display: Spotify
packages: ["com.spotify.music"]
aliases: ["Spotify", "spotify"]
open: Spotify
description: Music and podcast streaming: song playback, playlists, search and your library
---
## What it is
Spotify is a music and podcast streaming app, package name `com.spotify.music`. It supports global singles, albums, custom and recommended playlists, and listening to all kinds of podcasts.

## Interface
The bottom navigation usually has three tabs: "Home", "Search", "Your Library" (some versions have four, including "Create").
- **Home**: at the top left is the avatar (entering settings and profile), in the middle "All", "Music" and "Podcasts" filter pills; the body is a grid of recently played albums/playlists and a personalised recommendation feed.
- **Search page**: at the top is the search bar "What do you want to listen to?", tap to enter the input screen, below are all kinds of browse categories laid out (Pop, Podcasts, Charts, etc.).
- **Your Library**: at the top you can filter by "Playlists", "Podcasts", "Artists", "Albums", showing liked songs (Liked Songs), custom playlists and followed podcasts. The "+" at the top right creates a new playlist.
- **Mini player bar**: floating above the bottom navigation bar, showing the current cover, song name, artist and play/pause button.
- **Full-screen player**: at the top a large cover, in the middle song and artist names and plus/heart favourite icons, below the progress bar, shuffle, previous track, play/pause, next track and repeat-one icons. Swipe up to expand real-time synced lyrics.

## Features
- **Prevent full-screen blocking and restore state**:
  - If when you last quit the full-screen player was expanded, reopening may stay directly in the large-cover full-screen player, **blocking the bottom navigation bar**. You must first tap the down-collapse arrow "v" at the top left or swipe down from the top to shrink the player to the bottom mini bar before you can see the Search and Library entries.
- **Precise search and playback**:
  - Enter a song or artist name in the search bar. On the results page use the top pills to switch precisely between "Songs", "Artists", "Playlists" and "Albums", to avoid tapping the wrong item in combined results.
  - Tap an artist to enter the artist home page, listing a "Popular" chart at the top.
- **Manage playlists and favourites**:
  - The three-dot menu at the right of a song offers "Add to Playlist", "Add to Liked Songs", "View Artist" and "View Album".
  - In "Your Library", tap "+" to enter a playlist name and tap "Create" to create a new playlist.
- **Device connection**: the device icon (speaker/monitor icon) on the mini bar or full-screen page switches the audio output device (this device, Bluetooth headphones, LAN speakers).

## Known quirks
- **Free-tier limits**: on mobile, a free account tapping a single song usually enters "Shuffle mode" and cannot precisely play a non-recommended song on demand; skipping has an hourly cap (usually 6), after which the next-track button greys out.
- **Audio/video ads**: a free account gets full-screen ads inserted while skipping or during timed playback, unskippable during the ad and the progress bar cannot be dragged.
- **Premium promotion blocking**: full-screen popups "Try Premium free for 1 month" or "Upgrade to Premium" appear frequently; tap the "x" at the top right or "No thanks/Skip" at the bottom to exit.
- **Offline and downloads**: downloading songs/playlists for offline listening is a Premium membership feature; a free account's download switch is greyed out or pops up a payment prompt.
