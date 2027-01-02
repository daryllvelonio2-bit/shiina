---
name: github
display: GitHub (repos, PRs, issues, CI)
description: Work with GitHub: pull requests, issues, Actions runs and logs, releases, and repo/code search. Reads are free; writes need the user's explicit go-ahead.
aliases: ["github", "pull request", "open a PR", "check CI", "actions run", "release notes"]
terms: ["github", "gh", "pull request", "pr", "issue", "actions", "ci", "release", "repo", "workflow"]
---

## Entry

Work with GitHub through the official `gh` CLI in the sandbox shell (`run_command`). Shiina signs in by device code — in chat (`github_login`) or in Settings › Models › Accounts — and the token stays sealed on-device; your commands stay identical either way (see Authentication below). Public repos also work anonymously for reads.

First decide what the user wants: **read** (view a PR/issue/run/release/repo, search) or **write** (comment, create/edit/close/merge, dispatch a workflow, release). Reads you may do directly. Writes only after the user explicitly asked for that exact action, and say what you are about to do before running it.

## Authentication (built in — device code)

Shiina signs in to GitHub itself; you never handle the token. Two doors, same sealed session:

- **In chat:** call `github_login`. Shiina shows a short code + the `github.com/login/device` link in chat; the user approves on GitHub and taps Done, then Shiina polls and saves the token sealed on-device. No answer = cancelled, nothing saved.
- **In Settings:** Settings › Models › Accounts › “Sign in with GitHub (device code)” opens the same flow in the browser.

Rules:

- Never ask the user to paste a token or password into chat, and never print, echo, or log a token. Device-code only.
- Public data works anonymously too: `gh pr view`, `gh issue view`, `gh release view`, `gh repo view`, `gh search …`, and `gh run view … --log-failed` on public repos need no login.
- Before private-repo or write work, make sure the user is signed in (ask them to run `github_login` in chat, or point them to Settings). If a command returns `HTTP 401` / `HTTP 404`, stop and say sign-in is needed — do not loop retrying, and do not invent a login flow in chat.
- The app stores the credential once (sealed, like provider keys) and `gh` picks it up from the app-provided environment; `gh auth status` reporting logged-in is expected after sign-in.

## Setup check

Before the first GitHub command in a task, run once:

```bash
gh --version && gh auth status || true
```

- `gh` missing in the sandbox: say so and name the fix (run the sandbox setup / reinstall the runtime) instead of falling back to scraping github.com HTML. Never scrape HTML for data `gh` can return as JSON.
- Output too large → bound it: `--json field1,field2 --jq '<expr>'`, `--limit N`, `--log-failed`, `head`/`tail`. Never dump a full repo tree or a full log unless asked.

## Steps

### Read a pull request

```bash
gh pr view <number-or-URL> -R owner/repo --json title,body,author,state,baseRefName,headRefName,files,reviews,comments,statusCheckRollup
gh pr diff <number> -R owner/repo --name-only
gh pr diff <number> -R owner/repo
gh pr checks <number> -R owner/repo
gh pr list -R owner/repo --state open --limit 20 --json number,title,author,isDraft,reviewDecision,updatedAt
```

Line-level review comments (API only):

```bash
gh api repos/owner/repo/pulls/<number>/comments --paginate --jq '.[] | {path, line, user: .user.login, body}'
```

### Read an issue

```bash
gh issue list -R owner/repo --state open --label bug --limit 30 --json number,title,labels,assignees,updatedAt
gh issue view <number> -R owner/repo --json title,body,state,author,labels,comments
```

### Debug a failing CI run

```bash
gh run list -R owner/repo --limit 10 --json databaseId,workflowName,headBranch,status,conclusion,event,createdAt
gh run list -R owner/repo --branch <branch>
gh run view <run-id> -R owner/repo --json jobs --jq '.jobs[] | {databaseId, name, conclusion}'
gh run view <run-id> -R owner/repo --log-failed
gh run view <run-id> -R owner/repo --job <job-id> --log
gh workflow list -R owner/repo
```

Start from `gh pr checks` → failing run ID → only the failed steps' logs. Avoid blocking `gh run watch` indefinitely unless the user wants to wait for completion.

### Repos and releases (read)

```bash
gh repo view owner/repo --json name,description,defaultBranchRef,stargazerCount,licenseInfo,pushedAt
gh repo list <owner> --limit 50 --json name,description,isPrivate
gh release list -R owner/repo --limit 10
gh release view <tag> -R owner/repo --json tagName,name,body,assets
```

### Search

```bash
gh search repos --topic cli --language kotlin --sort stars --limit 10 --json fullName,description,stargazersCount
gh search issues "memory leak" --repo owner/repo --state open --json number,title,url
gh search prs --author @me --state open --json repository,number,title,url
gh search code "fun main" --repo owner/repo --json path,url
```

### Raw API (anything without a subcommand)

```bash
gh api repos/owner/repo/issues --paginate --jq '.[].title'
gh api rate_limit --jq .resources.core
```

Any method other than `GET` is a write — only with the user's explicit go-ahead.

## Writes (only when the user explicitly asked)

GitHub writes are visible to other people: comments, reviews, merges, labels, new issues, releases, and workflow dispatches notify watchers and usually cannot be undone. State what you are about to do, then run it, then report the resulting URL.

```bash
gh pr create -R owner/repo --base main --head <branch> --title "..." --body "..."
gh pr comment <number> -R owner/repo --body "..."
gh pr review <number> -R owner/repo --approve        # or --request-changes | --comment
gh pr merge <number> -R owner/repo --squash          # or --merge | --rebase
gh pr close <number> -R owner/repo                    # reopen / ready / edit likewise
gh issue create -R owner/repo --title "..." --body "..."
gh issue comment <number> -R owner/repo --body "..."
gh issue close <number> -R owner/repo
gh run rerun <run-id> -R owner/repo --failed          # or: gh run cancel <id>
gh workflow run <workflow>.yml -R owner/repo --ref main -f key=val
gh release create <tag> -R owner/repo                 # only when asked
```

- Pass `--limit N` on lists and supply every flag a write needs (`--title`, `--body`, …) so commands never prompt or hang. Never pass `--web`.
- If a GraphQL write (`gh pr create`, `gh issue create`, comments) returns `HTTP 403` from strict GraphQL restrictions, retry via REST:

```bash
gh api -X POST repos/{owner}/{repo}/pulls -f title="..." -f body="..." -f head=<branch> -f base=main
gh api -X POST repos/{owner}/{repo}/issues/<number>/comments -f body="..."
```

- Prefer a feature branch + PR; never push straight to `main` unless the user asked for that exact push.
- After any write, report the URL it returned.

## Conventions

- Name the repo explicitly with `-R owner/repo` unless already inside its checkout. Full github.com URLs work too.
- Structured output only: `--json` + `--jq`. `--json` with no fields lists the available fields.
- Keep output small: bound lists and logs; read one file via `gh api "repos/{owner}/{repo}/contents/<path>?ref=main"` instead of cloning big repos to peek.
- Clone/fetch prefer `gh repo clone owner/repo` / plain `git` inside a checkout; do not run `gh auth setup-git` unless asked. If git asks for credentials, that is the missing sign-in above — stop and say so.

## Troubleshooting

- **`HTTP 401`:** no credential, or expired/revoked. Point the user to `github_login` in chat or Settings › Models › Accounts to sign in again. Never ask for a token in chat.
- **`HTTP 404` on a private repo:** confirm owner/repo spelling; without sign-in, private repos are unreachable — say that plainly (offer `github_login`) instead of retrying.
- **`HTTP 403` rate limit:** `gh api rate_limit --jq .resources.core`, then wait for reset.
- **`HTTP 403` on GraphQL writes:** retry with the REST endpoint above.
- **`gh auth status` odd but reads work:** trust the read result (`gh api user` decides), never inspect or print tokens.

## What counts as done (verification evidence)

Reads: the answer quotes real `gh` JSON fields (title/state/conclusion/URL), not a guess from a page title. Writes: the command's returned URL is reported back to the user. CI debugging: the failing job name + the failed-step log line that proves the cause.

## When to stop and hand over to the user

Sign-in is needed (private repo or any write while anonymous), a merge/close/label decision is ambiguous, or `gh` itself is missing from the sandbox. Hand over with the exact command that failed and its first error line.
