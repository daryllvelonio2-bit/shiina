---
name: content-transcribe
display: Organize content into text
description: Turn videos, podcasts, and articles into text: summaries, chapters, quoted excerpts, or a rewritten article
aliases: ["summarize video", "organize podcast", "article summary", "extract subtitles"]
apps: ["bilibili", "xiaohongshu"]
sites: ["youtube.com", "xiaoyuzhoufm.com"]
terms: ["summary", "summarize", "transcript", "subtitles", "podcast", "chapters", "key points", "quotations", "transcript text"]
---
## Entry

First confirm which result is wanted: a full transcript, a summary, chapters, quotations, or a rewrite as an article. If the user did not say, make a five-to-ten-sentence summary.

Get the text from wherever the content lives: read the webpage body for articles; take subtitles or the transcript in the description for videos; check the episode page for a transcript or show notes for podcasts. With audio only, transcribe first with `audio_transcribe` (files in `/workspace/inbox/` or downloaded); if that tool is not available, the user has not configured a provider transcription model yet, so ask the user for a transcript or subtitle file.

## Steps

1. **Get the full text**: read the page body with `web_read_page`; subtitle or transcript files the user sent are in `/workspace/inbox/`, read them with `read_file`; transcribe audio-only content with `audio_transcribe`.
2. **Read in sections**: for long content, read in several sections with a little overlap between them, remove the duplicates afterwards, and confirm no section was missed from start to finish.
3. **Write in the requested form**: see `references/transcript-output-formats.md` for how each form is written, with examples; read it before writing. A summary skeleton: one or two overview sentences; three to eight topics in order of appearance, each with an approximate start time and two or three sentences of content; finally, notable claims, numbers, and books or works mentioned.
4. **Write in the original content's language**, unless the user asks otherwise.
5. **Re-read**: after writing, check against the original: is the order right, are any topics missing, and can every time and quotation be found in the original?

## Common pitfalls

- Subtitles are text only; charts, demonstrations, and on-screen text in the video cannot be read, so never claim to have seen the visuals.
- Auto-generated subtitles often contain typos and bad sentence breaks; verify proper nouns, names, and numbers against the context or description.
- Times are estimated from subtitle positions, so write 'around minute 23', not a precise-to-the-second time.
- Mark passages that are inaudible or missing from the subtitles; do not fill them in.

## What counts as done (verification evidence)

The result covers every passage of the original content; every quotation and time can be found in the retrieved subtitles or body text.

## When to stop and hand over to the user

When the content needs sign-in or payment to view, or there is only audio and `audio_transcribe` is unavailable or transcription failed, tell the user what is missing and ask them to provide a transcript.
