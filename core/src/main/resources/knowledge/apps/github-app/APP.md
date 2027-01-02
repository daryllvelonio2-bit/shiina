---
name: github-app
display: GitHub
packages: ["com.github.android"]
aliases: ["GitHub", "github"]
sites: ["github.com"]
open: GitHub
description: Code hosting and open-source collaboration: repositories, issues, pull requests and notifications
---
## What it is
GitHub is a developer code-hosting and project-collaboration platform app, package name `com.github.android`. See `github.com` for website knowledge.

## Interface
The bottom navigation contains four tabs: "Home", "Notifications", "Explore", "Profile".
- **Home**: shows "My Work" quick entries: Issues, Pull Requests, Discussions, Repositories, Organizations, Starred. Below are pinned repositories.
- **Repository page**: the top shows the repository owner/name and the branch selector; below are tabs for "Code", "Issues", "Pull Requests", "Discussions".
- **Notifications page**: categorised by Inbox, Saved and Done; you can quickly swipe to mark a notification Done or view it later.
- **Pull Request (PR) and Issue details**: shows the title, status badges (Open, Merged, Closed), sender and timestamp, timeline conversation, review status (Reviewers), and checks. The PR details page contains "Files Changed" and "Commits".

## Features
- **Browse code and branches**:
  - After entering a repository, tap the branch dropdown to switch to a specific development branch or tag. Tap folders in the file tree to drill down step by step, and tap a source file to read the rendered code or Markdown notes.
- **Handle and reply to Issues/PRs**:
  - Type reply text in the comment box at the bottom of an Issue or PR and tap "Comment" to submit.
  - A maintainer taps "Close issue" at the bottom to close an issue; on the PR screen, when merge conditions are met and CI is all green, they can tap "Merge pull request" and confirm the merge.
- **Two-factor authentication (2FA / GitHub Mobile)**:
  - When signing in to GitHub on a computer, the phone often pops up a full-screen "Is this you trying to sign in?" with a two-digit number-matching verification; tap the number on the phone screen that matches the computer to complete authorisation.

## Known quirks
- **Leftover state**: quitting and reopening often stays in the specific Issue or code-line Diff view last viewed; tapping the top-left "back arrow" returns level by level to the repository home.
- **Collapsed CI checks**: if a PR's Checks module contains multiple automated workflows, only the summary status is shown (such as "13/14 passed"); tap the whole row to enter a second-level page to see which one failed.
- **Merge method selection**: tapping Merge pull request in a repository that supports multiple merge strategies pops up a "Create a merge commit", "Squash and merge", "Rebase and merge" menu; take care to choose the target mode.
