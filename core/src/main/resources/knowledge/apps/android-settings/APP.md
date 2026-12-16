---
name: android-settings
display: Android Settings
packages: ["com.android.settings"]
aliases: ["System Settings", "Phone Settings", "Android Settings", "Settings"]
sites: []
open: Settings
description: Android system settings for managing network, display, permissions, accounts and system information
---
## What it is
Android's built-in Settings, package `com.android.settings`.

## Interface
Home is a category list with a search box at the top; entering a category leads through layered sub-pages to detail pages. Setting names, categories and nesting vary by Android version and phone vendor, and some vendors add their own entries. The back button's label and appearance vary by page; judge a return to Home by the page title and structure.

## Features
- **Search settings**: the search box at the top finds a setting by name directly.
- **Toggle settings**: Wi-Fi, Bluetooth, airplane mode, location, etc. A toggle's state is sometimes shown only by color and position, and the accessibility tree may carry no explicit "on/off" text.
- **About phone**: model, system version, etc., possibly with identifiers such as serial number, IMEI and device name on the same page.
- **Permissions, developer options, accounts, security, system update, install sources, reset**: changes here really alter device state.

## Known quirks
Tapping a toggle switches it immediately, so to learn the current state read accessibility attributes or look at a screenshot; never tap to find out.

On Shiina's task screen, on some phones tapping Home list entries does nothing: measured on a Huawei Mate X2 (HarmonyOS 4.2), rows such as "About phone", "Battery" and "System & updates" cannot be entered by tapping the element or coordinates; the search box at the top does open, and typing an entry's name then tapping the search result enters it.
