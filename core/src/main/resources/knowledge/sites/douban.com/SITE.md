---
name: douban.com
display: Douban
description: Rating distributions and short reviews for book/film/music entries, and group discussion posts
domains: ["douban.com"]
aliases: ["Douban"]
apps: []
open: douban.com
mode: desktop
---
## What it is
A rating and review community for books, films and music, plus interest-based group discussions (such as rental groups for each city).

## Pages and URLs
- Category search: `https://search.douban.com/<book|movie|music>/subject_search?search_text=<encoded name>`. The old site-wide search paths cannot read ordinary links, so use category search.
- Group discussion search: `https://www.douban.com/group/search?cat=1013&q=<encoded keyword>`. Search results are visible without signing in.
- Group posts: `https://www.douban.com/group/topic/<post id>/`. When signed out it shows "You do not have permission to access this page. Please sign in and try again.".

## Features
- **Entry search**: book, film/TV and music entries. Same-named works are common: films/TV are distinguished by year between the main film and sequels, books by author and edition, music by creator and album.
- **Ratings and short reviews**: overall rating, number of raters, 1-5 star distribution, and for hot short reviews the author, date, useful count and body text. Works with the same total score may have a one-sided or a polarised distribution.
- **Group posts**: title, publish time, body text, reply count. Post content is the poster's own account; rental posts go stale very quickly, and sublets, rental-wanted posts and agents impersonating individuals all exist.

## Known quirks
- Choosing the wrong category yields empty results.
- Group search results mix in unrelated discussions that only brush against the keyword (emotions, buying houses, etc.); filter by title and owning group.
- To find personal rental listings, search for "<city> rental" groups; when several same-named groups exist, the one with more members is more active.
