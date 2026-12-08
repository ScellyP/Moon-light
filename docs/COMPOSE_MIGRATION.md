# Compose migration (Spotui-style native UI)

Goal: replace the WebView UI (app/src/main/assets/*.js, index.html) with native Jetpack Compose screens
structured like Spotui, keeping every existing Moonlight feature and data format. No new features.

| Stage | Scope | Status |
| :-- | :-- | :-- |
| 0 | Compose build setup, theme, edge-to-edge activity, nav host, bottom nav, placeholder tabs | done |
| 1 | State layer: Track, PlayQueue, LibraryScanner, PlayerController, PlayerViewModel over PlaybackService | written, needs device test |
| 2 | Shell: mini-player, dock icons as vectors, back handling | written, needs device test |
| 3 | Now Playing: cover pager, seek bar with scrub guard, cover-art tint | written, needs device test |
| 4a | Songs list: rows, swipe to queue, song sheet, find box | written, needs device test |
| 4b | Home: greeting, moon, scan, stats, quick tiles, playlist shelves | written, needs device test |
| 5a | Search tab: library search, chips, browse pages, recent searches | written, needs device test |
| 5b | Search: "@" YouTube Music search, artist pages, downloads | written, needs device test |
| 5c | Download tab: search-download list, paste-link wizard (download, name, playlist, place) | written, needs device test |
| 4 | Home / Songs / album lists, swipe-to-queue, song menu as ModalBottomSheet | |
| 5 | Search and Download tabs | |
| 6 | Podcasts, settings drawer, dialogs, fonts, moon theme, core-splashscreen | |
| 7 | Remove WebView, JS bridge and assets | |

Stage 7 is done: the old WebView UI (MainActivity, the JS bridge and the page assets) is removed. Only `assets/whats-new.txt` remains, and the YouTube sign-in still uses a WebView (YouTubeSignIn.kt) because Google's login page needs one.
Hilt/KSP is deliberately left out of Stage 0 and is added in Stage 1 together with the first ViewModel.

## Licensing approach
Moonlight stays MIT. Spotui (GPL-3.0) is used only as a behavioural reference: its screens are studied for
how they feel and are re-implemented independently, and no Spotui code, fonts or assets are copied.
Keep it that way: do not paste Spotui source into this repo.
