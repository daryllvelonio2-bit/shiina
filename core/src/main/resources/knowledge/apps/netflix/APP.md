---
name: netflix
display: Netflix
packages: ["com.netflix.mediaclient"]
aliases: ["Netflix", "netflix"]
open: Netflix
description: Film and TV streaming: title search, episode selection and My List
---
## What it is
Netflix is a global film and TV streaming platform app, package name `com.netflix.mediaclient`. It provides online playback and offline downloads of movies, TV series, documentaries and anime.

## Interface
On first open or when switching apps, a "Who's watching?" profile-selection page often appears.
- **Home**: at the top is a persistent pill navigation of "TV Shows", "Movies", "Categories", and at the top right a cast icon and search magnifier. Directly above is the current featured blockbuster poster; the body presents in order "Continue Watching", "Popular Picks", "Today's Top 10", "My List".
- **Bottom navigation**: contains "Home", "New & Hot", "My Netflix (including downloads and My List)".
- **Title details page**: at the top a trailer or poster image, below the title name, release year, maturity rating, number of seasons, quality (HD/4K), followed by two large black-and-white buttons: white "Play" and grey "Download". The lower part of the details page has episode selection (season dropdown), similar titles and cast information.
- **Full-screen player**: tap the screen to bring up the control bar: in the middle pause/play, rewind 10 seconds, forward 10 seconds; at the bottom the progress bar; the toolbar below provides "Lock", "Episodes", "Audio & Subtitles", "Playback speed (0.5x to 1.5x)", "Next Episode".

## Features
- **Profile selection navigation**:
  - If after opening you stay on the profile-selection grid, tap the target user avatar to enter that profile's home page. If the profile has a 4-digit security PIN set, enter the PIN on the numeric keypad to unlock.
- **Search titles and genres**:
  - Tap the search magnifier at the top right and enter the title's original Chinese or English name, an actor or director name. Search results are shown in a poster grid.
- **Episode selection and season switching**:
  - On a TV series playback page, scroll down to the "Episodes" area, tap the "Season 1" dropdown to switch to the target season, then tap a specific episode row to start playback.
- **Set audio and subtitles**:
  - In the playback control bar, tap "Audio & Subtitles" to slide out the options panel and tick the target original audio track (such as English 5.1) and target subtitles (such as Simplified Chinese). After setting, tap the top right to apply.

## Known quirks
- **DRM screen-recording black screen (FLAG_SECURE)**: because of digital-rights protection, the video playback area appears all black in accessibility screenshots. **This is normal protection; do not misjudge it as a load failure or crash**. The control interface relies on the widget element tree and screen actions.
- **Exit the playback page**: in full-screen playback, press the system Back key or tap the left arrow at the top left to exit the player and return to the title details page.
- **Offline download limits**: some titles have no download button due to licensing; on mobile networks it may prompt "Wi-Fi only downloads", which is system protection.
