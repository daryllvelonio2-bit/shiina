---
name: info-research
display: Research a question thoroughly
description: Research a topic online: find the direction, read primary sources, cross-check multiple sources, and cite sources and dates
aliases: ["research", "look into", "help me understand"]
apps: ["xiaohongshu", "zhihu", "bilibili", "weibo"]
sites: ["zhihu.com", "tieba.baidu.com", "weibo.com", "douban.com"]
terms: ["research", "look into", "understand", "background", "compare", "reliable", "source", "latest"]
---
## Entry

First pin down the subject: full name, region, time period, version or model. If names collide or wording is ambiguous, ask the user once, and while waiting research the parts unaffected by that question. For conditions the user did not give (such as a time range), pick a common set yourself and state at the start of the conclusion which set you used.

Start with `web_navigate` to a search page (Baidu, Bing), or use in-app search in the relevant app.

## Steps

1. **Find the direction**: run two or three broad searches first to see what is being said, which sites cover it, and whether there is an authoritative publisher. For in-app search, use two to four keywords, not a full-sentence question.
2. **Find the primary source**: trace the fact the user asked about to where it was first published: the publisher's own site, official announcements, original documents, the paper itself, or the product or service's own page. Treat news and reposts only as leads, and follow their links or names to the original.
3. **Add firsthand experience and the opposing view**: look at communities and video platforms (Xiaohongshu, Zhihu, Tieba, Weibo, Bilibili, Douban) for real usage experience, and complaint platforms for problems. Do one dedicated search with negative terms ('problem', 'complaint', 'drawback').
4. **Cross-check**: read key conclusions in the original in at least two independent sources. When sources disagree, compare publication times and which side is closer to the matter, and write up the disagreement itself.
5. **Write conclusions**: after each conclusion, give its source (site or publisher) and that content's date; keep what the original says separate from your own inferences; for things searched but not found, state where you looked and what is still missing.

## Common pitfalls

- Search-result snippets are not the original and are often truncated or stale; open the page with `web_read_page` and read the body, and confirm which site it actually lands on.
- The same press release reposted by many sites looks like many sources but is really just one.
- Sponsored posts, reviews with purchase links, and anonymous tip-offs are low-credibility; flag them when used.
- A page date may be the repost or update date, not necessarily when the event happened.
- Finding nothing, a page failing to open, or a sign-in wall only means you did not read it this time; never conclude 'it does not exist'.

## What counts as done (verification evidence)

Every conclusion points back to a page actually read this time, with source and date; key conclusions have two independent sources; weak or conflicting spots explain why.

## When to stop and hand over to the user

When the material to read requires sign-in, or the next step becomes something only the user can decide or pay for -- reserving, buying, signing up, and the like -- hand the findings to the user.
