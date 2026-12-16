---
name: zhipin.com
display: BOSS Zhipin
domains: ["zhipin.com"]
aliases: ["BOSS Zhipin", "Boss Zhipin", "boss zhipin", "BOSS Zhipin web version", "Zhipin", "zhipin"]
apps: ["boss-zhipin"]
open: www.zhipin.com
mode: desktop
pace: careful
description: Recruitment and job-search website: search jobs by city, keyword and filters, view job details and salary
---
## What it is
The web version of BOSS Zhipin, where job seekers search jobs and view job details. There is also a same-named mobile app (see `boss-zhipin`).

## Pages and URLs
- Home: opening `https://www.zhipin.com/` redirects to a city home page, such as `/shenzhen/?seoRefer=index`; the top "<city> [switch]" can change city.
- Search: `https://www.zhipin.com/web/geek/jobs?query=<encoded keyword>&city=<city code>`, open directly (writing `/web/geek/job?...` redirects to `/web/geek/jobs`). The page title is like "[Shanghai Recruitment]-..."; the city can be verified from it.
- City codes are 9 digits, such as nationwide 100010000, Beijing 101010100, Shanghai 101020100; for all cities see `references/cities.md`.
- Filters: selecting a filter option on the page adds a parameter to the URL, such as 3-5 years experience `experience=105`, bachelor's degree `degree=203`, salary 20-50K `salary=406`, company size 100-499 people `scale=303`; codes for each item are in `references/filters.md`.
- Recommended jobs: after sign-in, opening `/web/geek/jobs` without a search term is the list recommended by job-seeking preferences; `/web/geek/job-recommend` and "View more" under Home "Featured Jobs" also go here. A row of tabs above the list: "Recommended", one per job-seeking preference (job name plus city), and a "+" at the end to add a job-seeking preference; below the tabs is a filter row (city, job type, salary, experience, education, company industry, company size, "Clear").
- Job details: `/job_detail/<job id>.html`, where the id is a string of twenty-odd alphanumeric characters. Each job's link in the list is this address.

## Features
- **Job list**: sign-in is required to see it in full. Each job has name, salary, location, experience, education, company name and the company's financing stage, size and industry, plus tags, benefits and the recruiter.
- **List data**: the list comes from the page's own `POST /wapi/zpgeek/search/joblist.json`, 15 items at a time, sent twice in a row on first open (items 1-15, items 16-30). The returned `zpData` contains `resCount` (total results), `hasMore`, `lid` and `jobList`; fields for each job are in `references/joblist-fields.md`, and the plain-text salary is in `salaryDesc` (such as "40-70K, 15 pay months"). These responses can be read for body text with web_capture.
- **Job details**: tap a job card in the list and details are shown on the right of the same page, URL unchanged; opening the details-page address shows a whole page. The details page has job name, hiring status, salary, location, experience, education, company (financing stage, size, industry), recruiter (name, title, whether online), benefits, job tags, job description, company introduction, business-registration information, work address and update time; salary in the details body is normal text.
- **Chat now**: start a conversation with this job's recruiter. Job cards have no such button (the only tappable links on a card are the job name and company name; tapping elsewhere on the card shows details on the right); in details on the right of the search and recommendation pages, the button is in the row below the job name (with "Favourite", "Report", "WeChat QR share"); on the job-details page it is at the top of the page, beside "Interested".
- **Sign-in**: `https://www.zhipin.com/web/user/`, usable with phone number plus SMS verification code, WeChat, or app QR-scan sign-in.

## API
- Filter options: `https://www.zhipin.com/wapi/zpgeek/search/job/condition.json`, opening it as a web page gives JSON with `experienceList`, `degreeList`, `salaryList`, `scaleList`, `stageList`, `jobTypeList`, etc., each item being `{code, name}`.
- Cities: `https://www.zhipin.com/wapi/zpgeek/search/job/hot/city.json` (hot cities) and `https://www.zhipin.com/wapi/zpCommon/data/cityGroup.json` (all cities, grouped by pinyin initial), likewise JSON.

## Known quirks
- Salary numbers in the list and right-hand details are drawn in the website's own font, and the text read out is missing the numbers, leaving only characters like "-K" or "yuan"; for the same job it is plain text in `salaryDesc` in `joblist.json`.
- When signed out: at the top is "Sign in / Register", the list releases only the first few items (4 seen), with "Sign in to view more good jobs" below.
- On first opening the search page, the URL may first carry `_security_check=1_<timestamp>`, removed after the page loads a moment.
- Jobs posted by headhunters are marked "Headhunter", and the company name is shown anonymously, such as "a well-known listed manufacturer".
- The recommended list mixes in jobs not very related to job-seeking preferences (such as sales and investment-promotion roles).
- The right-hand details contain guidance such as "Go to the App to chat with BOSS any time" and "Go to App".
- Salary filtering counts overlapping ranges: selecting 20-50K also includes 11-22K jobs in the list.
- After tapping "Chat now" once the day's communicable count is used up: the page pops up a box titled "You have reached the communication limit", below it "You have already communicated with 150 BOSses today, take a rest and come back tomorrow~" (the count seen was 150), with only one "OK" button; the URL is unchanged and the popup covers the original page.
- Too-frequent access or an abnormal environment triggers risk control: the API returns prompts such as "Your environment is abnormal" (risk-control codes seen were 31, 37), and the page may also pop up a verification code.
