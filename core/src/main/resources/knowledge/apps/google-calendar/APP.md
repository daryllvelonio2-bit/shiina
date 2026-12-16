---
name: google-calendar
display: Google Calendar
packages: ["com.google.android.calendar"]
aliases: ["Google Calendar", "Google Calendar", "Calendar"]
sites: ["calendar.google.com"]
open: Google Calendar
description: Scheduling and time management: event creation, multiple views and reminders
---
## What it is
Google Calendar is Google's official scheduling and time-management app, package name `com.google.android.calendar`. See `calendar.google.com` for website knowledge. It supports creating schedule events and to-do tasks on the phone and viewing schedules.

## Interface
At the left of the top bar is the hamburger sidebar menu, in the middle the current month title (tap to expand the month calendar for quick date jumps), and on the right a back-to-"Today" button (calendar icon with today's date), a search magnifier and the account avatar.
- **Side drawer**: switch the main views: "Schedule", "Day", "3 Days", "Week", "Month"; below are multi-select checkboxes for each Google account and its sub-calendars (personal events, work, Tasks, birthdays, public holidays).
- **Floating create button (+)**: the coloured "+" button at the bottom right; tapping it pops up "Event" and "Task" options.
- **Event details page**: tapping any schedule block slides out a full-screen page showing the title, start-end time range, location, Google Meet link, participant list (with reply status: accepted/tentative/declined) and detailed notes. At the top are a pencil edit icon and a three-dot delete menu.

## Features
- **Switch views to view a schedule**:
  - To find one day's schedule, switch in the sidebar to "Day" or "Schedule" view and scroll vertically along the timeline to read event details and conflicting periods.
- **Create a new event**:
  - Tap "+" at the bottom right and choose "Event", then type the schedule title at the top.
  - **Time setting**: by default it is not an all-day event. For a specific moment, tap the start and end time wheels to adjust precisely; for an all-day matter, turn on the "All-day" switch.
  - **Add location and notifications**: type an address in "Add location" and set a reminder 10 minutes or 1 day ahead in "Add notification".
  - Tap "Save" at the top right to finish creating.
- **Delete and edit recurring events**:
  - Tap an event card to enter it, then tap the three-dot menu at the top right and choose "Delete". For a periodic recurring schedule, the system pops up a confirmation: "This event only", "This and following events", "All events"; choose accurately according to the task instructions.

## Known quirks
- **Multiple accounts and hidden calendars**: if the phone is signed in to multiple Google accounts, events may belong to different work or personal calendars. If a scheduled event is not visible in the main view, expand the side drawer first and make sure the target calendar is ticked and shown.
- **Permission prompt**: first use may request the system "calendar read and write" permission.
