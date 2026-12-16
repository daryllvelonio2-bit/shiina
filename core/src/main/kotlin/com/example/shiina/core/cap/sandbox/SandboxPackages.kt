package com.example.shiina.core.cap.sandbox

/**
 * Packages installed in the runtime, roughly: Python and Node runtimes (with pip, npm, and other packaging tools); document/image packages
 * (everything skill manifests need via `apk:`, e.g. py3-pypdf for PDF text extraction, plus poppler-utils, py3-pillow, and CJK fonts);
 * common command-line tools (curl, zip, git, jq, etc.); and tzdata for following the phone timezone. The list below is the manifest; comments do not enumerate items.
 * All from Alpine 3.22 main/community, installed into the bundled runtime at build time
 * (matching WANT in tools/sandbox/build-runtime.py; BundledRuntimeTest verifies).
 */
val SANDBOX_PACKAGES: List<String> = listOf(
    "python3", "nodejs", "npm", "py3-pillow", "py3-pypdf", "tzdata",
    "py3-pip", "py3-setuptools", "py3-wheel", "py3-packaging",
    "poppler-utils", "font-wqy-zenhei", "fontconfig",
    "curl", "unzip", "zip", "git", "jq",
)
