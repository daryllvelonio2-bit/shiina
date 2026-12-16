---
name: reddit
display: Reddit
packages: ["com.reddit.frontpage"]
aliases: ["Reddit", "reddit"]
open: Reddit
description: Community forum: subreddits, posting, voting, commenting/replying and direct messages
---
## What it is
Reddit is a global community-forum and content-aggregation app, package name `com.reddit.frontpage`. Content is organised by subreddits (prefix `r/`), and users build community reputation (Karma) through posting, upvote/downvote voting, commenting/replying and following interactions.

## Interface
The bottom navigation contains five tabs: "Home", "Communities", "+ (Create Post)", "Chat", "Inbox".
- **Home**: at the top left you can switch "Home (followed)", "Popular", "Watch (video feed)"; on the right are a search magnifier and personal avatar. Post cards show subreddit name (`r/...`), poster, publish time, title, body text or image/video, upvote/downvote buttons, total comments and share.
- **Communities list**: view "Recently visited", "Joined communities" and "Custom Feeds". Entering a specific subreddit, the top has a subreddit banner, description, member count and a "Join" button.
- **Post details page**: tap a card to enter; above is the full post body or full-width media, below a sort switch (Best, Top, New, Controversial), and the lower half is a multi-level nested comment tree. Each comment has a collapse vertical line on its left, and below it upvote/downvote, Reply and share.
- **Post editor**: tap "+" in the bottom bar to enter. At the top is the subreddit selector "Select a community", below the post-type selector (Text, Images, Video, Link, Poll), in the middle title and body boxes, below "Add tags and flair" and NSFW/Spoiler switches, and at the top right the "Next / Post" publish button.

## Features
- **Browse and vote (Upvote/Downvote)**:
  - Posts and comments both have up/down arrows: tap the up arrow (Upvote) and it turns orange for agreement; tap the down arrow (Downvote) and it turns purple for disagreement; tap a lit arrow again to undo the vote.
- **Full posting flow (Create a Post)**:
  - Tap "+" in the bottom bar and search for and select the target subreddit in "Select a community" at the top.
  - Enter the required "Title"; type body text, add images or paste external links according to the chosen type.
  - **Add the required Flair tag**: many subreddits force a tag; if "Next" or "Post" at the top right is greyed out and unclickable, first tap "Add tags and flair", select one (such as Discussion, News) in the tag list sliding up at the bottom and tap "Apply"; only then does the button light up.
  - Tap "Post" at the top right to publish.
- **Comment on the main post and reply in levels (Comment & Reply)**:
  - **Comment on a post**: type in the always-present "Add a comment" text box at the bottom of the post details page and tap the blue paper plane/arrow on the right to send.
  - **Reply to someone else's comment**: below a specific comment card, tap the arrowed "Reply" button, write and send in the reply box that pops up, generating tree-nested replies.
  - **Collapse the comment tree**: tap the comment body or long-press to collapse that comment and all its subordinate replies into one line, making it easy to skip quickly to the next independent top-level comment.
- **Ways to earn Karma**:
  - Reddit points are split into Post Karma and Comment Karma.
  - For a new account, the first choice for earning points is joining large, low-threshold public subreddits (such as `r/AskReddit`, `r/casualiama`, `r/aww`). Write constructive, highly resonant comments under active discussion posts (sorted by Rising or Hot) to earn Upvotes, or share quality image/text content in subreddits that allow new users.
- **Search scope**:
  - Home search is site-wide global search; after entering a specific subreddit, the search-bar prefix shows `r/<subreddit name>` and search is limited to that community's historical posts and comments.

## Known quirks
- **Leftover state**: if when you last quit you stopped at a post or deep comment area, reopening returns directly to that post. Press the top-left "back arrow" to return to the upper-level subreddit or Home.
- **Adult and spoiler content masking (NSFW / Spoiler)**: sensitive or spoiler content is Gaussian-blurred by default, cards carry an "18+" or "Spoiler" mark, and tapping "Yes / View" in the middle is required to unblur.
- **New accounts and Karma thresholds**: strict subreddits (such as specific trading, question or technical ones) have account-age or minimum-Karma filter rules. Below the threshold, posting is automatically removed by the AutoModerator bot, which sends a DM in the Inbox explaining why.
- **Rating and notification popups**: in-app guidance cards such as "Rate Reddit" and "Enable notifications" pop up frequently; tap "Not now" or "No thanks" to close them.
