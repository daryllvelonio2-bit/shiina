# Design references for the upstream delta

Delta items live in `docs/shiina-delta-todo.md`; this index says which upstream design prototype or
plan a given item should point at when someone plans it (delta item M42).

## Why these are indexed, not vendored

The prototypes are single-file HTML mockups whose visible copy is Chinese: every one of them carries
hundreds to thousands of CJK characters. Shiina is English-only, and this repo forbids CJK in files it
writes, so the files are not copied in. Read them from the read-only upstream worktree instead:

```
/home/janelle/Documents/GitHub/Mika-0165      # Mika 0.1.65, commit 63f9853b4
```

A plan that needs a visual source names the upstream path below plus the Shiina screen it replaces; it
does not paste the mockup markup into Shiina.

## Prototypes added by the 0.1.61 → 0.1.65 delta

| Upstream path (under the worktree above) | Item | What the mockup shows |
|---|---|---|
| `docs/design/prototypes/2026-12-16-chat-start-quiet.html` | M13 | Empty chat as a quiet start: centred two-line greeting, three thin-outline example chips, curated featured list, no animated nebula. |
| `docs/design/prototypes/2026-12-15-direct-task-card.html` | M10 | One task card for every origin, attribution line above the bubble, collapsed "check/cross, name, outcome, see process" result. |
| `docs/design/prototypes/2026-12-14-add-provider-entries.html` | M15 | Single searchable add-provider catalog with "other ways" first. |
| `docs/design/prototypes/2026-12-14-directory-other-ways.html` | M15 | Vendor directory reordered so custom endpoints are the top entry. |
| `docs/design/prototypes/2026-12-14-provider-detail.html` | M15 | Per-vendor detail page: capability list, which need a separate account, base-URL capsules. |
| `docs/design/prototypes/2026-12-14-image-video-model-pages.html` | M16 | Grouped image/video model lists with per-model try actions. |
| `docs/design/prototypes/2026-12-14-onboarding-now.html` | M18 | Model-setup step before the change (for contrast). |
| `docs/design/prototypes/2026-12-14-onboarding-skip.html` | M18 | Model setup with the "later" action that lets a keyless user into chat. |
| `docs/design/prototypes/2026-12-14-onboarding-main-model.html` | M18 | Main-model card only once a provider exists. |
| `docs/design/prototypes/2026-12-14-read-aloud-page.html` | M19 | Read-aloud page: full text, play/pause/stop, no character cap, no streaming/save toggles. |
| `docs/design/prototypes/2026-12-14-voice-input-page.html` | M20 | Speech input cut to off / this phone / one group per provider. |
| `docs/design/prototypes/2026-12-14-phone-setup-redesign.html` | M28 | Phone setup as one thing per screen with per-item ticks and the manual list behind overflow. |
| `docs/design/prototypes/2026-12-16-drawer-connect.html` | M24 | Drawer order after the reorder, AI-access entry at the top. |
| `docs/design/prototypes/2026-12-15-builtin-tailscale.html` | M1 | Built-in Tailscale node page: login state, funnel address, the one-step-left row. |
| `docs/design/prototypes/2026-12-14-relay-oauth.html` | M2 | On-phone OAuth consent page with the 6-digit code and the grant list. |
| `docs/design/prototypes/2026-12-15-connect-ai.html` | M5 | "Connect a new AI" page split by product, three connection ways. |
| `docs/design/prototypes/2026-12-15-connect-ai-remote-first.html` | M6 | Same page with remote (Tailscale) as the main path and USB/Wi-Fi under "at hand". |
| `docs/design/prototypes/2026-12-15-via-other-ai.html` | M3, M5 | The external-AI entry seen from the phone side; copied instructions carry the address and token. |
| `docs/design/prototypes/2026-12-16-add-ai.html` | M4, M5 | "Connected AIs" list with one removable row per client that authenticated. |
| `docs/design/prototypes/2026-12-15-summary-and-document.html` | M3 | Long external-AI results as a short conclusion plus a document, progress behind a cursor. |

## Plans added by the same delta

| Upstream path | Item | What it covers |
|---|---|---|
| `docs/design/plans/2026-12-14-architecture-cleanup-analysis.md` | M32, M34–M39 | The architecture-cleanup analysis behind the engineering cleanup: one logger for warnings/errors, the app-host split, a single run-record store, learning off the run stream, one pairing-code module, guard/export enums, dead flags and accessors. Each finding is numbered (`BUG-n`, `ARCH-n`, `CLEAN-n`, `PATCH-n`) and the commits reference those numbers. |
| `docs/design/plans/2026-12-15-external-ai-front-desk.md` | M3, M4 | The external-AI front desk: three tools over the chat's own path, cursor protocol, document policy for long results, connected-client registry, what stays frozen (CLI and HTTP surface). |

## Shiina's own design notes

Shiina has no `docs/design/prototypes/` yet: its UI decisions are recorded in `docs/shiina-parity-todo.md`
(per-screen items) and `docs/polish-todo.md` (residual gaps). When one of the visual items above is
planned, add the English mockup or the decision note here so the next plan has a local source too.