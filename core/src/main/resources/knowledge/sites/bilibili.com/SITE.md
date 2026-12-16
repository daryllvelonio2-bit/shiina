---
name: bilibili.com
display: Bilibili
domains: ["bilibili.com"]
aliases: ["Bilibili", "bilibili"]
apps: ["bilibili"]
open: bilibili.com
mode: desktop
description: Video website: search hands-on, teardown and review videos and read comment feedback.
---
## What it is

A domestic video community with broad content coverage. There are many 3C/digital teardown, comparison-test and long-term-use videos, and relatively few white-goods, home and baby/maternity videos. Video authors include both independent reviewers and vendor or commercially collaborating accounts. There is also a same-named mobile app.

## Pages and URLs

- Search: `https://search.bilibili.com/all?keyword=<keyword>`, with the keyword URL-encoded. To limit publish time, add `pubtime_begin_s` and `pubtime_end_s`, whose values are Unix second timestamps.
- Video page: `/video/BV...`. Anime and column URLs are not BV videos.

## Features

- **Video search**: results have video link, title and publish date.
- **Video page**: description body text and publish time; the body does not include comments.
- **Comments**: comments are rendered in a separate shadow DOM, and reading the whole page text or scrolling the outer page often fails to get them. What can usually be read is the top part sorted by heat, each with author, body text, like count, floor-reply count, date and whether pinned; the total comment count is also on the page.

## Known quirks

- Comments not being read may mean comments are off, there are none, or loading failed.
- The comments API is signed, so direct requests outside the page are unstable.
