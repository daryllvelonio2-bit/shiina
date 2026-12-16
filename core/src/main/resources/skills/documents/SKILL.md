---
name: documents
display: Work with PDF documents
description: Read PDF text, extract by page, inspect document info, split and merge, then hand the file to the user
aliases: ["read PDF", "PDF to text", "merge PDF"]
terms: ["PDF", "document", "extract text", "by page", "merge", "split", "scanned document"]
---
## Entry

First see where the document is:
- A public link online: open it with `web_navigate`; if the built-in browser can display it directly, reading the page is enough.
- An attachment the user sent: in `/workspace/inbox/`.
- A file downloaded from a webpage: in `/workspace/downloads/`; use `web_downloads` to check download history.

## Steps

1. For a text-based PDF, run `scripts/extract_pdf.py` with `run_bundled_script`, `source` set to `skills/documents`, and the file path written relative to `/workspace`:
   - Full text: `args: ["inbox/a.pdf"]`
   - Specific pages (1-based; `3`, `1-5`, `1,4,7-9` all work): `args: ["inbox/a.pdf", "--pages", "1-5"]`
   - Title, author, page count, and other info (JSON): `args: ["inbox/a.pdf", "--metadata"]`
   - For long documents, save to text first: `args: ["inbox/a.pdf", "--out", "a.txt"]`, then read it in sections with `read_file`, or search keywords with `search_files`.
   - Password-protected: add `--password` and the password.
2. Each page in the output starts with `--- page N ---`; cite that page number.
3. To split, merge, or extract pages, write a small Python snippet with `run_command` calling pypdf; put new files under `/workspace`.
4. Hand the finished file to the user with `share_file`.

## Common pitfalls

- Exit code 3 with no extractable text means an image-only scanned PDF; there is no OCR on this device, so view the page images or tell the user. When only some pages have no text, the script reports those pages separately.
- Tables and multi-column layouts often come out in scrambled order; check numbers against the original page before quoting them.
- A page range beyond the document's page count makes the script error out; check the page count with `--metadata` first.

## What counts as done (verification evidence)

The quoted text matches the script output for the original page, with the page number cited; the delivered file's `share_file` succeeded and its page count and content match expectations (re-run `--metadata` on the new file to verify the page count).

## When to stop and hand over to the user

When the document is password-protected and the user has not given the password, or the user must decide which pages to keep or in what order to merge, ask the user first.
