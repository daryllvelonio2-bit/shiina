---
name: uber
display: Uber
packages: ["com.ubercab"]
aliases: ["Uber", "uber"]
sites: []
open: Uber
description: Ride types, prices and trips
---
## What it is
Uber is a ride-hailing app, package name `com.ubercab`.

## Interface
Bottom entries are Home, Services, Activity and Account. In Home, "Where to?" fills in the trip; entries such as Later are used to reserve a trip for a specified time.

## Features
- **Estimates**: after filling in pickup point and destination you get a ride-type list, with type name, estimate in the original currency, estimated arrival time, capacity and surge pricing. Prices usually require sign-in to display.
- **Trips**: Activity holds historical and current trips; for a booked trip you can see the driver, licence plate and arrival time.

## Known quirks
- The default pickup point is the device GPS, but it can be changed to an address in another city; the screen has a "Search another city" entry.
- The address input box has a clear X button; after typing, choose a match from the suggestion list.
- An airport address will ask Which airline etc.; there is Skip to bypass it.
- Input-box contents may change while typing; re-read after typing.
