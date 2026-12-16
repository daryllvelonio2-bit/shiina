---
name: xiaohongshu.com
display: Xiaohongshu
domains: ["xiaohongshu.com", "xhslink.com"]
aliases: ["Xiaohongshu", "XHS", "xiaohongshu", "xhs"]
apps: ["xiaohongshu"]
open: xiaohongshu.com
mode: desktop
description: Photo/video note community: search notes and read body text, engagement counts and comments
---
## What it is
A content community centred on user notes, which are photos/text or videos, including ads and recommendation-request posts.

## Pages and URLs
- Search: `https://www.xiaohongshu.com/search_result?keyword=<encoded keyword>&source=web_explore_feed`, open directly.
- Note details: `/explore/<note ID>` with an `xsec_token` parameter; without a token it will not open.
- `xhslink.com` is a sharing short link.

## Features
- **Search**: results are cards with title, author, like count, cover, photo/text or video type and link. The first screen has about 20 items, scrolling down two or three times reaches fifty or sixty. A valid sign-in session is usually required.
- **Note details**: body text, publish time, IP region, likes, favourites, comment count, and comments (author, original wording, like count). Tapping a card in search results pops up a details layer, and the card link carries its own `xsec_token`.
- **Mobile app**: see `xiaohongshu` for the corresponding notes.

## Known quirks
- Some cards have no title and instead show a passage from the start of the body text.
- Comments initially load only the first page; a comment count displayed as 0 means there are no comments.
- Abbreviated counts such as "12.8K" are shown as-is.
- Publish time and update time are two fields; some notes show only the latter.
- Ad cards are mixed into search results and are not notes.
- When the service is busy it prompts that the network is busy; retrying after a few seconds usually recovers.
