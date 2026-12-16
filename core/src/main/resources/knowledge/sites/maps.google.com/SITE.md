---
name: maps.google.com
display: Google Maps
description: Look up place details, and routes by driving, transit, walking, etc.
domains: ["maps.google.com"]
aliases: ["Google Maps"]
apps: ["google-maps"]
open: maps.google.com
mode: desktop
---
## What it is
Google's web map for place information and routes, usually without sign-in. Actual URLs are under `google.com/maps`, sharing the google.com domain with Google Flights and others.

## Pages and URLs
- Search: `https://www.google.com/maps/search/<encoded query>`.
- Directions: `https://www.google.com/maps/dir/<encoded origin>/<encoded destination>`.

## Features
- **Places**: name, address, rating and review count, open status, full opening hours, phone number. Opening hours and phone number are visible only after expanding in the details.
- **Directions**: after opening the directions panel, enter origin and destination and switch travel mode (driving, transit, walking, etc.). Each mode lists multiple options, each with duration, distance, roads passed or transfer lines and notes.

## Known quirks
- A place name in the URL does not mean the page selected that place; same-named branches are common, so verify the name, address and city on the page.
- Pressing Enter directly in the origin/destination input box may select the current location, a recently searched place, or another place with the same name; picking from the candidate list is safer.
- After switching travel mode or opening another option card, the page content refreshes wholesale, and previously read data belonged to the previous state.
