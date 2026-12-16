---
name: alipay
display: Alipay
packages: ["com.eg.android.AlipayGphone"]
aliases: ["Alipay"]
open: Alipay
description: Payment codes, paying and receiving, bills and balance, and other money and local-life services
---
## What it is
Alibaba's payment and lifestyle-services app, Android package `com.eg.android.AlipayGphone`. Under the signed-in account are balance, Yu'e Bao, bank cards, bills and membership information, plus entry to food delivery, travel, bill payment and other local-life services.

## Interface
Shortcuts such as "Scan", "Pay/Receive", "Travel" and "Card wallet" sit at the top of Home, with an app grid and recommendations below; bottom tabs are usually Home, Wealth, Life, Messages and Me. The search box is at the top of Home and searches by service or merchant name.

## Features
- **Pay/Receive**: entered from "Pay/Receive" on Home; inside are a payment code and a receive code; the payment-code page shows a barcode, a QR code and the preferred payment method.
- **Scan**: entered from "Scan" on Home; scans QR codes, and can also pick a QR-code image from the photo album.
- **Bills**: "Bills" under "Me" lists pay/receive records by time; opening one shows amount, status, merchant, order number and payment method; filter by month at the top, or search merchant names.
- **Balance and Yu'e Bao**: balance is visible under "Me"; the "Yu'e Bao" page shows amount, earnings and transfer-in/transfer-out entries.
- **Card wallet**: "Card wallet" on Home holds coupons, membership cards, documents and tickets.
- **Transfer**: "Transfer" on Home or under "More"; can transfer to an Alipay account or bank card, or find a person by phone number.

## Known quirks
Grid entries and bottom tabs on Home sometimes share a name but land on different channels. Returning to the payment-code page from the background refreshes its barcode and QR code. Bills are shown per transaction; after a refund the same transaction gains a separate refund record.
