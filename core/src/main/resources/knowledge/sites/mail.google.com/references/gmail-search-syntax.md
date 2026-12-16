# Gmail search syntax

Type it into the top search box, or encode it and place it after `#search/` in the address. Multiple conditions are separated by spaces and all must be satisfied.

| What to look up | Syntax |
|---|---|
| Location | `in:inbox`, `in:sent`, `in:drafts`, `in:trash`; `in:anywhere` also searches Spam and Deleted |
| Status | `is:unread`, `is:starred`, `is:important` |
| Labels and categories | `label:work`, `category:promotions`, `category:social` |
| Sender, recipient, Cc | `from:alice@example.com`, `to:`, `cc:` |
| Subject | `subject:invoice` |
| Attachment | `has:attachment`; `filename:pdf` by attachment name or type |
| Size | `larger:5M`, `smaller:1M` |
| Relative time | `newer_than:7d`, `older_than:30d`; units d days, m months, y years |
| Absolute date | `after:2026/02/01`, `before:2026/03/01` |
| Any of | `from:alice OR from:bob` |
| Exclude | `-from:noreply@` |
| Grouping | `(from:alice OR from:bob) subject:meeting` |
| Exact phrase | `"exact phrase"` |

Example: unread mail from the last day, excluding the Promotions category: `is:unread newer_than:1d -category:promotions`
