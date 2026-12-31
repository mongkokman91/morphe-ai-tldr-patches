## [1.2.1](https://github.com/mongkokman91/morphe-ai-tldr-patches/compare/v1.2.0...v1.2.1) (2026-12-31)

### 🐛 Bug Fixes

* prioritize reliable YouTube TLDR model and test fallback policy ([8326a6b](https://github.com/mongkokman91/morphe-ai-tldr-patches/commit/8326a6bdd10418462c09aeb0dec2a1a61b7601f5))

## [1.2.0](https://github.com/mongkokman91/morphe-ai-tldr-patches/compare/v1.1.5...v1.2.0) (2026-12-25)

### ✨ New Features

* automatic Morphe Home card TLDR and actual comment totals without autoplay ([c9d112d](https://github.com/mongkokman91/morphe-ai-tldr-patches/commit/c9d112de2113bb9cb14fc4282dcdbf553137c088))

## [1.1.5](https://github.com/mongkokman91/morphe-ai-tldr-patches/compare/v1.1.4...v1.1.5) (2026-12-24)

### 🐛 Bug Fixes

* join all non-thought Gemini parts, reject truncated outputs, bump hydrogen timeout to 15s, reset YT cache to v3 ([2571037](https://github.com/mongkokman91/morphe-ai-tldr-patches/commit/2571037a5dee2581c954f399a4c1e1cea4bd58ef))

## [1.1.4](https://github.com/mongkokman91/morphe-ai-tldr-patches/compare/v1.1.3...v1.1.4) (2026-12-24)

### 🐛 Bug Fixes

* enrich Reddit digest with post bodies and live GQL comments, add transparency metadata and Info diagnostics, fix markdown and scrollbar padding ([c39cc2d](https://github.com/mongkokman91/morphe-ai-tldr-patches/commit/c39cc2d5472ea1b624b81e001eeee2ffe8d763b2))

## [1.1.3](https://github.com/mongkokman91/morphe-ai-tldr-patches/compare/v1.1.2...v1.1.3) (2026-12-23)

### 🐛 Bug Fixes

* **reddit:** eliminate OkHttp Proxy crash via RealCall hook and detect active subreddit from header/t5 ([ad37480](https://github.com/mongkokman91/morphe-ai-tldr-patches/commit/ad37480c689c9db9dc9847e52889a3f1594a233a))

## [1.1.2](https://github.com/mongkokman91/morphe-ai-tldr-patches/compare/v1.1.1...v1.1.2) (2026-12-23)

### 🐛 Bug Fixes

* disable YouTube auto-open popup by default and add Reddit Digest Refresh/Home buttons ([1b84eca](https://github.com/mongkokman91/morphe-ai-tldr-patches/commit/1b84eca963a460f1c3475e5e6e81fd5188449301))

## [1.1.1](https://github.com/mongkokman91/morphe-ai-tldr-patches/compare/v1.1.0...v1.1.1) (2026-12-23)

### 🐛 Bug Fixes

* keep YouTube reopen pill visible with auto-open and scope Reddit Digest to active sub ([fc975f6](https://github.com/mongkokman91/morphe-ai-tldr-patches/commit/fc975f6f436743cfb70257977c21b457c3f762c7))

## [1.1.0](https://github.com/mongkokman91/morphe-ai-tldr-patches/compare/v1.0.0...v1.1.0) (2026-12-23)

### ✨ New Features

* full-height dialog, 40-comment YouTube recaps with likes+title, Reddit Home Feed Digest ([b0ff6d5](https://github.com/mongkokman91/morphe-ai-tldr-patches/commit/b0ff6d5b13e1a95ebf8a0f5b67955a9eebd067d3))

## 1.0.0 (2026-12-23)

### ✨ New Features

* add Reddit AI TL;DR v1 custom Morphe patch ([c012793](https://github.com/mongkokman91/morphe-ai-tldr-patches/commit/c012793f9bd3d27c862acb61b58290b942965426))
* add stock com.google.android.youtube target for AutoMorpheBuilder ([0bef11f](https://github.com/mongkokman91/morphe-ai-tldr-patches/commit/0bef11f6e5876d1cdc528200cdca3685caf67249))
* add YouTube AI TL;DR patch (VideoInformation hook + youtubei/v1/next + fast 5-tier chain) ([4842899](https://github.com/mongkokman91/morphe-ai-tldr-patches/commit/48428994f03474a80e3b0ee22b7ccef5e834c97a))
* fast 10s timeouts, gemini-4-hydrogen first, separate ingest pool, floating 1-tap TL;DR pill ([2fcc0f1](https://github.com/mongkokman91/morphe-ai-tldr-patches/commit/2fcc0f126bdf44ee35c2af98687482623b56fe6b))
* peek decompressed cf.gql-fed.reddit.com comment JSON directly from OkHttp ([1a18626](https://github.com/mongkokman91/morphe-ai-tldr-patches/commit/1a18626ad835f3251aced98b82e448d3b09b13f5))
* release Reddit & YouTube AI TL;DR patches ([e618568](https://github.com/mongkokman91/morphe-ai-tldr-patches/commit/e618568f584c668fff86689a2d0a9e2e5940a750))
* tiered fallback chain helium -> hydrogen -> flash-lite -> gemma -> qwen-phone ([36735e1](https://github.com/mongkokman91/morphe-ai-tldr-patches/commit/36735e12d078ab3c624339f0c19759c80d7e138a))

### 🐛 Bug Fixes

* add com.reddit.frontpage.morphe compatibility target ([97149ed](https://github.com/mongkokman91/morphe-ai-tldr-patches/commit/97149ed8014b3a75b2e59b8529d71455780a8855))
* add CookieManager + on-screen View/Accessibility snapshot fallback when Reddit returns 403 ([113c6b6](https://github.com/mongkokman91/morphe-ai-tldr-patches/commit/113c6b63b2e90f90e314967a356b286534897516))
* capture Reddit in-memory OkHttp OAuth Bearer token and fetch via oauth.reddit.com ([c9fa409](https://github.com/mongkokman91/morphe-ai-tldr-patches/commit/c9fa409dd0e2c8f62c48060ebda7d1d13c7f9892))
* reuse Reddit's own OkHttpClient for thread JSON + log 403 body ([7b788a3](https://github.com/mongkokman91/morphe-ai-tldr-patches/commit/7b788a33fd87c28726a61a9388d50ace524af7cf))
* unwrap Intent.ACTION_CHOOSER in onShare and add diagnostics ([189e21f](https://github.com/mongkokman91/morphe-ai-tldr-patches/commit/189e21f0806de99bb1b60da7c89cc99d76457ac5))
* unwrap InvocationTargetException in OkHttp proxy interceptor ([3c19af4](https://github.com/mongkokman91/morphe-ai-tldr-patches/commit/3c19af4fecd54a4db6b6246ee402f94cfa30f914))
* use mutableClassDefBy inside runCatching ([8769395](https://github.com/mongkokman91/morphe-ai-tldr-patches/commit/87693956109f60cf907e7f21fb4dee723858191e))
