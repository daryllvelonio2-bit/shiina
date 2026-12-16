---
name: gmail
display: Gmail
packages: ["com.google.android.gm"]
aliases: ["Gmail", "Google Mail", "gmail"]
sites: ["mail.google.com"]
open: Gmail
description: Google's mail app: send and receive mail, organise by category and label, plus meetings
---
## What it is
Gmail is Google's mail app, package name `com.google.android.gm`. It can also add other mail accounts to manage together.

## Interface
Two bottom tabs: "Mail" and "Meet".
- **Mail**: at the top left is the menu button ("Open navigation drawer"), in the middle the search box "Search mail", and on the right the avatar ("Account and settings"). At the start of the list is the current inbox name (such as "Primary"), then summary rows for categories such as "Updates" and "Promotions" (with new-mail counts), then the mail; at the bottom right is the "Compose" button.
- **Drawer**: inbox categories (Primary, Promotions, Social, Updates); under "All labels" are Starred, Snoozed, Important, Sent, Scheduled, Outbox, Drafts, All Mail, Spam, Deleted Mail, Manage subscriptions, Create label, and custom labels; under "Google apps" are Calendar and Contacts; at the very bottom are "Settings" and "Help and feedback", visible only after scrolling down.
- **Meet**: has "New meeting" and "Join meeting".

## Features
- **Mail list**: one row per mail; the element name joins "Unread", sender, subject and snippet together; date and star are separate elements. Tapping a sender's avatar selects the mail, it does not open it.
- **Search**: enter via the search box at the top; there are a back button, input box and filter buttons: labels, sender, recipient, attachment.
- **Account**: tapping the avatar pops up the account page: manage Google Account, switch account, add another account, manage accounts on this device, storage usage.
- **Settings**: enter from the very bottom of the drawer; the first level is "General settings", one row per account, and "Add account".

## Known quirks
- On first open or after an update, the following appear in sequence: the "Gmail gets a fresh look" intro page ("Got it"), a page for managing all email addresses ("Go to GMAIL"), the system notification-permission prompt ("Don't allow", "Always allow"), a card introducing Meet features ("Learn more", "Got it"), and a hint card at the top of the list ("Dismiss").
- The system notification-permission prompt exposes no readable elements and cannot be dismissed with Back; tap the buttons on screen.
- Entering the "Meet" tab for the first time pops up "Allow Gmail to access phone state" ("Cancel", "Grant permission"), with no readable elements.
- The account page exposes no readable elements; look at the screen.
- When the drawer or search page is open, the mail list behind it is still in the element list, with drawer items after the mail.
- Pressing Back in the mail list exits the app.
