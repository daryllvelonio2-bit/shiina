---
name: weixin.sogou.com
display: Sogou Weixin
domains: ["weixin.sogou.com"]
aliases: ["Sogou Weixin"]
apps: []
open: weixin.sogou.com
mode: desktop
description: Search official-account articles and official accounts, with summary cards and redirect links in results
---
## What it is
Sogou's search of WeChat official-account content. Results are article summary cards without full text.

## Pages and URLs
- Article search: `https://weixin.sogou.com/weixin?type=2&query=<encoded keyword>`.
- Use full names or core terms qualified by business area for keywords; common short words are very noisy.

## Features
- **Official-account article search**: each card has an article snippet, official-account name and a redirect link.

## Known quirks
- Links in cards are encrypted redirect addresses that expire, and multiple cards may point to the same address; they are not stable article URLs.
- For how to distinguish cards, see `references/article-links.md`.
