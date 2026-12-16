---
name: xiaoyuzhoufm.com
display: Xiaoyuzhou
domains: ["xiaoyuzhoufm.com"]
aliases: ["Xiaoyuzhou"]
apps: []
open: xiaoyuzhoufm.com
mode: desktop
description: Chinese podcast platform: episode pages can yield audio URL, title and duration
---
## What it is
A Chinese podcast platform. Each episode has a public episode page containing the audio address and metadata.

## Pages and URLs
Episode page `https://www.xiaoyuzhoufm.com/episode/<id>`, where `<id>` is 20 to 32 lowercase hex characters (`[0-9a-f]{20,32}`).

## API
A whole episode page HTML is about 300KB; only three fields need extracting. In the sandbox, fetch the page with `wget` and filter with `grep -oE`:

```sh
wget -qO- 'https://www.xiaoyuzhoufm.com/episode/<id>' | grep -oE '<meta property="og:audio" content="[^"]+"|"duration":[0-9]+|<meta property="og:title" content="[^"]+"'
```

- `og:audio`: the real address of the audio file, usually under `https://media.xyzcdn.net/`.
- `duration`: episode duration, in seconds.
- `og:title`: episode title.

## Known quirks
After a page redesign `og:audio` may be missing, in which case the audio address cannot be obtained from the page.
