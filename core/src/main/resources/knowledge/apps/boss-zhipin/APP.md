---
name: boss-zhipin
display: BOSS Zhipin
packages: ["com.hpbr.bosszhipin"]
aliases: ["BOSS Zhipin", "Boss Zhipin", "bosszhipin", "BOSS"]
sites: ["zhipin.com"]
open: BOSS Zhipin
pace: careful
description: Job-hunting app: search jobs, view details, talk directly with recruiters, send resumes
---
## What it is
BOSS Zhipin is a job-hunting app, package `com.hpbr.bosszhipin`. Job seekers search jobs and view job details here, greeting and chatting with recruiters directly so recruiters can see their online resume. Web version: see `zhipin.com`.

## Interface
The main structure is usually bottom tabs such as "Jobs", "Messages" and "Me"; the exact layout varies slightly by version.
- Jobs page: search box at the top, job cards below (one job per card: name, salary, location, experience, education, company). Tap Filters, or tap a job card for details.
- Job details: job name, salary, location, experience, education, company (funding stage, size, industry), recruiter (name, title, online or not), benefits, job tags, job description, company introduction, work address.
- Messages page: conversation list with recruiters; after "Chat now" the conversation with a recruiter lives here.
- Me: online resume, job expectations, and entries such as "Who viewed me" and "Saved jobs".

## Features
- **Search jobs / filter**: keyword + city, then filter by salary, experience, education, company size, industry, etc., the same conditions as the web version.
- **Job details**: view salary, requirements, company, recruiter and job description.
- **Chat now**: greet a job's recruiter and enter a chat with them.
- **Chat**: exchange text messages back and forth with the recruiter; the recruiter can view your online resume. Sending images/file attachments varies by version.
- **Online resume**: maintained under "Me"; after Chat now or "Interested" the recruiter can see this resume directly, with no separate file upload.
- **Sign in**: phone number + SMS verification code, WeChat, or one-tap sign-in.

## Known quirks
- Signed out, opening lands straight on the sign-in page: "WeChat sign-in", "One-tap sign-in" and "Other sign-in methods", with an agreement checkbox for the user agreement and privacy policy below. The back button at the top left of the sign-in page enters the phone-number sign-in page (phone number, "Next", "Did not receive the SMS", plus WeChat, QQ and other sign-in methods), and pressing back again exits the app. There is no browse-without-signing-in entry.
- Too-frequent access triggers risk control: a verification code pops up, or a warning such as "Too many accesses" or "Your environment looks abnormal"; wait a while or switch networks and retry.
- The number of people you can contact per day is capped (seen 150); when used up, "Chat now" pops up "You have reached the contact limit".

## Common flows
- **Find a job**: search jobs -> filter -> view details -> greet with "Chat now" -> chat and let the recruiter view the resume. Steps in detail: see `references/job-application.md`.
