---
name: qqmail
display: QQ Mail
packages: ["com.tencent.androidqqmail"]
aliases: ["QQ Mail", "QQMail", "qqmail"]
sites: []
open: QQ Mail
description: Send and receive mail, sign in to several mail accounts at once, plus notes, calendar and file cloud drive
---
## What it is
QQ Mail is a mail app, package name `com.tencent.androidqqmail`. It can sign in to several mail accounts at once and send/receive together; it also brings contacts, notes, calendar, file cloud drive and attachment management.

## Interface
There are no bottom tabs. The home page after opening is the "Mail" folders page:
- At the top left is the avatar button (element name "Back"), entering the "My Mailboxes" page: account profile card (with "Edit"), "My Accounts" list, "Add Account", "Settings".
- At the top right is "+" (element name "Compose mail and other features such as settings"), bringing up a menu: compose mail, write a note, scan files, settings, Time Messenger.
- Below the title is a search box.
- The list is split into groups: "Common Folders" (all inboxes, all unread mail, all sent mail, all starred mail), "To Send", "My Mailboxes" (one row per signed-in account), "My Apps" (contacts, file cloud drive, attachment management, etc.). Unread counts are shown at the right of each row.

## Features
- **Mail list**: tap a folder on Home to enter it. At the top are back, the title "All Accounts" (with a dropdown to switch which account to view) and a compose button; below, a row with the folder dropdown (such as "All Inboxes"), "Unread", "Manage". Each row has sender, date, subject and snippet, with a blue dot for unread.
- **Search**: enter via the search box on Home; at the top are an input box and "Cancel"; below, "Search specific content" can limit searching to mail, contacts, notes, calendar, file cloud drive and documents.
- **Settings**: enter from the "+" menu or the "My Mailboxes" page. Above are signed-in accounts (each with "Upgrade") and "Add Account"; below are new-mail alerts, General, Mail, Storage, a "Privacy" group (personal information and permissions, personal-information collection list, third-party information-sharing list), gesture password and fingerprint, help and feedback.

## Known quirks
- After a version update, the first open shows a few feature-introduction pages first, with "Skip" at the top right.
- When an account sign-in has expired, opening it pops up "Sign-in expired, please re-verify your account", with buttons "Cancel" and "Settings".
- Tapping the Home search box by element may do nothing; tapping the position of the "Search" text in the box enters the search page.
- The element list contains text not visible on screen: each folder row on Home carries "Mark all read" and "Hide from Home", and each mail-list row carries "Mark as read/unread", "Block", "Delete" (buttons revealed only by swiping left).
- At the very top of the inbox list there may be a promotional item marked "Ad", which is not mail.
