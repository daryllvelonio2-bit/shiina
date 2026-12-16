---
name: baijiahao
display: Baijiahao
packages: ["com.baidu.baijia"]
aliases: ["Baijiahao", "baijiahao", "Baidu Baijiahao"]
sites: []
open: Baijiahao
description: Baidu's creator app: publish articles and videos, manage works, and view statistics and earnings
---
## What it is
Baijiahao is Baidu's creator app, package `com.baidu.baijia`. It publishes and manages your own content, shows reading, follower and earnings figures, and handles comments and notifications.

## Interface
Bottom tabs: Home, Manage, a central "+" (publish), Messages, Me.
- **Home**: the "Baijiahao" title, with "Hot events" below, switchable by channel such as all-web, city, entertainment and sports (the right-hand button changes channel).
- **Manage**: data cards on top (total reads, this month's earnings, total followers, message analytics); below, your own works listed under All, Posts, Articles, Videos, Short videos and Live tabs, each with title, publish time, status (such as "Published"), interaction counts and a "..." actions menu, with a search button at the top right of the list.
- **Messages**: Interactions, Notifications and Announcements up top, message settings at the top right; "Interactions" groups comments, follows, likes, favorites and shares above the message list.
- **Me**: profile card (followers, following, vitality value, credit score), with scan and QR code at the top right; "Common features": My benefits, My verification, My information, Comment management, Material management, Topic management, Showcase management, Blocklist management, My favorites, Broadcaster center, Bai+; "More features": Post settings, Message settings, System settings, Help & feedback.

## Features
- **Publish**: the bottom "+" pops up a publish panel showing how many more posts fit today; choose article, post, live, photo set, shoot video, upload video, video collection or draft, with "Recommended activities" below; a close button at the bottom.
- **System settings**: clear cache, About (version number), Collected personal-information list, Third-party information-sharing list, Sign out.

## Known quirks
- Opening may pop up "Notification permission is not enabled yet...", with "Cancel" and "Go enable" buttons.
- Many buttons have no name, only a resource id: back button (`left_button`), scan (`scan_it`), QR code (`qr_code`), a work's actions menu (`operation_menu_layout`).
- The numbers under a work on the Manage page carry no label in the element tree, only the count; look at the icons on screen to tell which item each is.
