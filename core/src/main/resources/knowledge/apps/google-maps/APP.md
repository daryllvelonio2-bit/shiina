---
name: google-maps
display: Google Maps
packages: ["com.google.android.apps.maps"]
aliases: ["Google Maps", "Google Maps", "maps", "Maps"]
sites: ["maps.google.com"]
open: Google Maps
description: Map navigation, route planning, place search and nearby exploration
---
## What it is
Google Maps is Google's map and navigation app, package name `com.google.android.apps.maps`. See `maps.google.com` for website knowledge. It provides global map browsing, place lookup, multi-mode route planning and real-time voice navigation.

## Interface
At the top is the global search box "Search here", with a microphone and personal account avatar on the right. Below the search box are category shortcut pills (restaurants, gas stations, convenience stores, coffee, hotels, etc.).
- **Base-map controls**: at the top right of the map is a layer switch button (default, satellite, terrain, transit, live traffic), and at the middle-right are a compass and a "locate to current position" target icon.
- **Bottom navigation**: contains "Explore", "Go", "Saved", "Contribute", "Updates".
- **Place info drawer**: after tapping a map pin or selecting a place in search, a half-screen details card slides up from the bottom showing the place name, overall rating and total reviews, open status, category, Directions, Start, call, save and share. Drag up to expand detailed opening hours, official website URL, menu, user photos and popularity charts.
- **Route planning panel**: at the top are two input boxes (origin defaults to "Your location", destination is the target place), below are transport-mode icons (driving, public transit/subway, walking, rideshare, cycling). Each mode lists the recommended route, estimated time, distance and traffic colours (green smooth, yellow slow, red congested).
- **Turn-by-turn navigation screen**: tap the green "Start" to enter a full-screen dark HUD navigation, with the next-turn arrow and distance at the top, remaining time, estimated arrival time and distance at the bottom, and mute speaker, traffic search and a red "Exit (X)" button on the right.

## Features
- **Prevent staying in leftover state and close overlays**:
  - If on launch you are still on the large place card or route panel from the last query, the base map is largely covered. Tap the back arrow at the top left or drag the handle at the top of the half-screen card down to collapse it and restore global search.
- **Place lookup and reading details**:
  - Type a merchant, building or full address in the search bar and tap the target directly in the matching dropdown list.
  - To view opening hours and phone number, swipe up to expand the place details page and tap the "Opening hours" dropdown arrow to see specific opening times Monday to Sunday.
- **Compare routes in multiple modes**:
  - Tap the blue "Directions" button to enter the planning page and tap the transit, walking or driving icon as the task requires.
  - In transit mode, tap a specific option to expand detailed transfer stations, timetables, walking directions and fare information.
- **Start and stop navigation**:
  - Tap "Start" to enter real-time simulation or live guidance; if you only need to view route instructions without navigating, tap "Steps" to see all textual nodes.
  - **Exit navigation**: in the HUD screen you must tap the X at the bottom left or bottom right and confirm "Exit navigation"; never directly carry out other unrelated tasks in the navigation flow.

## Known quirks
- **Location permission and GPS-on prompts**: when precise location is not authorised or system GPS is off, an underlying system dialog "To continue, turn on device location" often pops up; tap "OK" or "Allow only while using the app".
- **Overlapping map pins and multiple targets**: searching in a dense commercial area shows multiple red dot pins; swipe the bottom card left and right to switch between results one by one.
- **Offline map reminder**: on network fluctuation or a first long-distance route plan it may prompt "Download offline maps"; tap "Later" to skip.
