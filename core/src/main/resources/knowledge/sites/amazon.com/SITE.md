---
name: amazon.com
display: Amazon
domains: ["amazon.com", "amazon.sg", "amazon.co.uk", "amazon.de", "amazon.co.jp"]
aliases: ["Amazon"]
apps: ["amazon"]
open: amazon.com
mode: desktop
description: Cross-border e-commerce platform: search products, view prices, variants and inventory, and add to cart.
---
## What it is

A global e-commerce platform. Each country site (.com, .sg, .co.uk, .de, .co.jp) is its own separate shelf, with different prices, inventory, currencies and delivery.

## Pages and URLs

- Search: open `/s?k=<keyword>` on the target country site; the keyword must be URL-encoded.
- Product details: a clean link keyed by ASIN. Cards on the search page may be rewritten/redirected by ads.
- When no region is specified, the site naturally lands on a country site based on the visitor's location.

## Features

- **Search**: publicly viewable. Each result has ASIN, title, price and currency, rating and review count; ad slots are marked.
- **Product details**: the buybox holds the main price, inventory and seller terms; used and third-party seller offers are listed separately. For a product with variants (colour, size, etc.), the initial price corresponds only to the default-selected variant; choosing another variant changes price and inventory.
- **Add to cart**: the Add to Cart button on the details page; on success the page displays an "Added to Cart" notice.

## Known quirks

- Regional redirects can make a page show no price, or show currencies such as SGD or GBP.
- After adding to cart, the badge number and button colour lag and may not update immediately.
- When the page structure is redesigned or a human-verification challenge appears, product information cannot be read.
