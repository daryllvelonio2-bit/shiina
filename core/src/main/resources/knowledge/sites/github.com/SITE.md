---
name: github.com
display: GitHub
description: Code-hosting and collaboration website: browse repositories, code, issues and pull requests
domains: ["github.com"]
aliases: ["GitHub", "github"]
apps: ["github-app"]
open: github.com
mode: desktop
---
## What it is
A code-hosting and collaboration website; repositories contain code, documentation, Issues and Pull Requests.

## Pages and URLs
- Repository: `https://github.com/<owner>/<repo name>`.
- A repository's issues and pull requests are at `/issues` and `/pulls` after the repository address.
- Search: `https://github.com/search?q=<encoded term>&type=repositories`; code, issues and other types can also be searched.

## Features
- **Repositories**: public repositories usually need no sign-in to view files, README, commits, branches, issues and pull requests; private repositories require an authorised account.
- **Star**: the Star button at the top right of a repository page, used to favourite and show support, requires sign-in. When the current account has already starred, the button shows Starred; the button state distinguishes whether it is starred.
- **Accounts**: visible content and actions after sign-in depend on account permissions; UI button text varies with the interface language.

## Known quirks
- When a repository does not exist, is private, or the current account has no access, the page may show only a not-found page.
- Star counts may use abbreviations such as `1.2k`.
