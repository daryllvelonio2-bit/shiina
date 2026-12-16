---
name: mail.google.com
display: Gmail
description: Gmail web version: mail search, reading, composing and labels
domains: ["mail.google.com"]
aliases: ["Gmail", "Google Mail"]
apps: ["gmail"]
open: mail.google.com
mode: desktop
---
## What it is
Google's web mailbox; sign-in to a Google account is required.

## Pages and URLs
Entry `https://mail.google.com/`. Interface: at the top is a search box, on the left Compose and Inbox, Sent, Drafts, Spam, Deleted and custom labels, in the middle the mail list. The interface language follows account settings, so button names are not necessarily English. Appending `#search/<encoded query>` after the current account address searches directly; the account number in the address (such as `u/0`) corresponds to the currently signed-in account. For search syntax see `references/gmail-search-syntax.md`.

## Features
- **List and search**: each row has sender, subject, date and whether unread, without body text. The list is virtual-scrolled; scrolling down removes the rows above, so the number of rows scrolled past once is not the total mail in the mailbox.
- **Mail body**: open a mail to see sender, subject, body, time and attachments. Opening a mail may change its unread status.
- **Compose, reply, forward**: use Compose for a new mail; replying and forwarding require opening the corresponding mail first. On reply, recipient and subject are filled automatically. After sending, the mail appears in Sent; closing the compose window does not mean it was sent.

## Known quirks
Signing in to a Google account and "confirm it is you" are two different verifications.
