---
name: douyin.com
display: Douyin
description: Douyin web livestream product and price APIs and lucky bags; mobile mall entry
domains: ["douyin.com", "jinritemai.com"]
aliases: ["Douyin", "Douyin Mall", "Douyin e-commerce", "douyin", "douyinshop"]
apps: ["douyin"]
open: douyin.com
mode: desktop
---
## What it is
A short-video platform that also has a mall and livestream selling. Short videos, the mall and livestreams are three different features. On mobile the counterpart is the Douyin app, web livestreams are at `live.douyin.com`, and e-commerce products and stores are at `jinritemai.com`.

## Pages and URLs
Web livestreams are under `live.douyin.com`.

## Features
- **Livestream products**: product data is returned via APIs; the explanation card on the page is not always shown.
  - On a product change a `promotions/pop` response appears; the full product table is in the `promotions/page` response, refreshed by tapping "All Products" on the livestream page. Tapping a single product card leaves the livestream.
  - Each product has two ids: `promotion_id` is the ID of one listing in this stream, and `product_id` is the product itself. The same product may be listed and delisted repeatedly.
  - The price field `min_price` is in cents; values of -1, 0 or a missing field all mean no price was given, not 0 yuan. The same product's price may differ between pop and page responses.
  - Product links follow the redirect URL given in the response.
- **Livestream lucky bags**: sign-in required.
  - The lucky-bag widget is at the top left of the player and shows only a countdown, with no "lucky bag" wording; the countdown redraws constantly, the widget position changes, so locate it by page structure.
  - The lucky-bag details API is requested only once when entering the livestream; refreshing the page does not re-send it; lucky-bag appearance and draws are pushed by the livestream.
  - Whether participation conditions are met is judged from the user's own status in the response; a condition item's own `status` field does not indicate completion. The password condition's password is in the response, verbatim. Some conditions require spending diamonds.
  - Draw results are shown on the page only at the moment of the draw and cannot be looked up afterwards.

## Known quirks
- An empty API response may be risk control, or may simply not have been captured yet; it does not mean the livestream has no products.
- The on-screen product index alone cannot identify a product; when the picture is blurry or obscured, indexes are easily misread.
