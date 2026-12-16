---
name: amazon
display: Amazon
packages: ["com.amazon.mShop.android.shopping"]
aliases: ["Amazon", "amazon"]
sites: ["amazon.com"]
open: Amazon
description: Global e-commerce shopping: product search, price comparison, cart and order tracking
---
## What it is
Amazon is a global cross-border e-commerce shopping app, package `com.amazon.mShop.android.shopping`. Website knowledge: see `amazon.com`. Search products across different country stores, place orders and check out, and track logistics.

## Interface
Bottom navigation has four tabs: "Home", "Your Account (You)", "Cart", and "Menu (three horizontal lines)".
- **Home**: a full-width search bar at the top, with camera scan (recognizing barcodes or physical objects) and a microphone icon; below the search bar, a persistent delivery-address pill "Deliver to..."; the body shows promotional flash sales, browsing-history-based recommendations and category guides.
- **Search results page**: filters at the top (Filters: brand, Prime-member-only, price range, ratings, seller credentials) and sorting (Featured, Price low to high, Avg. customer review); sponsored promotional cards marked "Sponsored" are mixed into the product feed.
- **Product details page**: a multi-image carousel above, the full product name, total star rating, price and discount in the middle, and below them a variant selector (size, color, capacity), seller information (Ships from / Sold by), a yellow "Add to Cart" button and an orange "Buy Now" button.
- **Your Account page**: "Your Orders", "Buy Again", "Your Account" and "Your Lists" are persistently pinned at the top.

## Features
- **Search while avoiding ad interference**:
  - Type the full product name or model number into the top search bar. In the results, identify organically ranked products first, and watch for ad slots marked with small "Sponsored" labels.
- **Add to cart and safe price comparison**:
  - After tapping a product, first confirm the correct color or size variant is selected and check stock status (In Stock / only X left).
  - When price-comparing for a purchase, prefer the yellow "Add to Cart"; **do not tap the orange "Buy Now" lightly**, as the latter may trigger one-tap ordering and charge the default credit card directly.
- **Order tracking**:
  - Enter the bottom "Your Account" tab and tap "Your Orders" to see recent order details and live delivery progress (Track Package).

## Known quirks
- **Country and store switching change the shelves**: Amazon's global stores are independent. If currency or product stock looks wrong, check the country/region setting (Country & Language) in the menu; different countries pair with different delivery addresses and shipping fees.
- **One-click purchase trap**: with 1-Click enabled, tapping "Buy Now" completes payment and creates the order directly, so stay highly cautious during automated tasks.
- **Membership offer pop-ups**: Prime monthly-membership or free-trial recommendations often pop up at checkout or while browsing; tap "No, thanks" to decline.
