# Podcast Player — v1 Requirements

**App name:** Podcast Player (project codename: pdcastplayer)

A podcast player for Android, styled after Pocket Casts. It stores everything on the device and has no account or sync backend.

## 1. Scope decisions

| Decision | Choice |
|---|---|
| Name | "Podcast Player" |
| Platform | Android only (phone, portrait-first) |
| Discovery | Podcast Index API when keys are configured; Apple iTunes Search API (keyless) otherwise |
| Sync / accounts | None. Local only; OPML import/export is the only portability |
| Scope | v1 features only (see §10 for deferred items) |
| Downloader | Custom: WorkManager + OkHttp, with state in Room |
| Feed refresh default | Every 3 h |
| Dependency wiring | Hand-wired `AppContainer`, the same pattern as tvtracker (no Hilt) |
| Monitoring | Sentry error + performance monitoring, on by default, user can disable |

## 2. Tech stack

- **Language/UI:** Kotlin 2.0, Jetpack Compose (BOM 2024.12.01), Material 3, custom dark-first theme
- **Playback:** AndroidX Media3 1.5 (ExoPlayer + MediaSessionService, OkHttp data source)
- **Persistence:** Room 2.6 via KSP (podcasts, settings, episodes, queue, downloads); Preferences DataStore (settings)
- **Background work:** WorkManager (feed refresh, downloads, auto-download, cleanup)
- **Downloads:** Custom downloader using OkHttp with HTTP Range resume. It writes to app-specific storage and tracks progress in the Room `downloads` table. No foreground service: on Android 14+ a download the user starts runs as a user-initiated data transfer job (`DownloadJobService`); everything else (older Android, automatic downloads, or when the system won't schedule the job) waits in a lane (automatic or manual) that one ordinary WorkManager job per lane works through, two at a time, resuming where it left off if stopped. (One job per episode made bulk downloads start at once and wait on each other, holding the app's job slots until the system stopped them.) Both show a progress notification with a Cancel action.
- **Networking:** OkHttp + kotlinx.serialization; RSS parsing via a streaming XmlPullParser
- **Images:** Coil 2; Palette for the artwork-tinted player and headers
- **Up Next drag and drop:** sh.calvin.reorderable
- **Monitoring:** Sentry Android SDK + OkHttp, SQLite (Room) and Compose navigation integrations
- **Build:** tvtracker's Gradle setup (AGP 8.7.3, Gradle 8.14.9, JDK 17), CI workflow and release signing pattern
- **Min SDK:** 26 (Android 8.0); target/compile SDK 35

## 3. Functional requirements

### 3.1 Discovery & subscription
- **FR-1** Search podcasts by term via Podcast Index (`/search/byterm`) or, when the build has no Podcast Index keys, Apple's iTunes Search API (`/search?media=podcast`); show artwork, title, author. Trending (Podcast Index `/podcasts/trending`, or Apple's top-podcasts chart for the device's country) shows while the search box is empty.
- **FR-2** Podcast preview page: description, episode list (from feed), Subscribe button.
- **FR-3** Add a podcast by pasting an RSS feed URL; validate and show an error on a bad feed.
- **FR-4** Import subscriptions from an OPML file (Storage Access Framework picker).
- **FR-5** Export subscriptions to an OPML file.
- **FR-6** Unsubscribe (at the bottom of the podcast settings), which removes episodes and downloaded files after a confirmation dialog.
- **AC:** Searching "hardcore history" returns the show within 2 s on a normal connection. Importing a 100-feed OPML completes in the background with progress shown.

### 3.2 Library
- **FR-7** Podcasts tab: grid of subscribed shows, with an unplayed-count badge. Sort by name, date added, latest episode, or a custom order.
- **FR-7a** Hold a tile (show or folder) and drag it to reorder the grid; shows inside a folder reorder the same way on the folder's page. Dropping saves a custom order and, if another sort was selected, switches the library to "Custom" while keeping everything else where it was. Shows and folders added later appear first until moved. Moving a show into or out of a folder puts it first at its new level. With TalkBack, each tile offers "Move earlier" / "Move later" actions.
- **FR-8** Podcast detail: header with artwork-tinted background, description, settings cog, episode list. Played episodes are hidden by default; a "Show/Hide played" toggle (under the header and in the overflow menu) reveals them, remembered per podcast. The podcast settings also hold "Open website" (when the feed has one), "Move to folder…" and "Unsubscribe".
- **FR-9** Episode states: unplayed, in progress (progress bar), played. (An earlier separate "archived" state was merged into played in DB v12.)
- **FR-10** Episode actions: play, add to Up Next (top or bottom), download or delete download, mark played/unplayed. Long-press for multi-select.
- **FR-11** Swipe actions on episode rows. Each direction is configurable: play next / play last / mark played (or unplayed, if it already is) / download / nothing.
- **FR-12** Episode detail: show notes rendered as HTML, links clickable, `hh:mm:ss` timestamps seek the player.
- **FR-13** "New Releases" view: unplayed episodes from the last 14 days across all shows.
- **FR-14** "In Progress" and "Downloads" views.
- **FR-14a** Folders group podcasts in the Podcasts grid. A folder has a name and one of 10 colours, and each podcast is in at most one folder. Folder tiles show a 2×2 mosaic of the first shows inside, the name, and the summed unplayed count. Shows in a folder appear only inside it.
- **FR-14b** Folders sort alongside shows with the library's sort order: by name, by when the folder was created, by the newest episode of any show inside, or by the custom order. Shows inside a folder use the same order.
- **FR-14c** Create a folder from the Podcasts tab (name, colour, pick shows). A folder's page lists its shows and offers edit (rename, recolour, add/remove shows) and delete with confirmation. Deleting a folder keeps its shows subscribed and returns them to the top level. Empty folders are kept.
- **FR-14d** "Move to folder…" in the podcast settings (the cog on the podcast page): choose a folder, "No folder", or create a new folder with the show already ticked.

### 3.3 Playback
- **FR-15** Background playback via MediaSessionService, with notification and lock-screen controls.
- **FR-16** Headset and Bluetooth media buttons (play/pause, skip). Next/previous map to skip forward/back. Pause when headphones are unplugged.
- **FR-17** Correct audio-focus handling: pause on calls, duck or pause for notifications.
- **FR-18** Stream or play local file, preferring the local file when downloaded. Playing an episode that isn't downloaded streams it at once and downloads it alongside; when the download finishes, playback switches to the file at the same position (paused stays paused).
- **FR-19** Resume position saved per episode, at least every 10 s and on pause, stop, or switching episodes.
- **FR-20** Mark played automatically when stopped within N seconds of the end (default 30 s, configurable), or on reaching the end.
- **FR-21** Mini-player bar above bottom nav. Tap expands to the full player.
- **FR-22** Full player: artwork, title, scrubber with elapsed/remaining, play/pause, skip back/forward, speed, effects, sleep timer. The bottom nav stays visible below it, so Up Next is one tap away. Background tinted from the artwork palette.

### 3.4 Playback effects ★
- **FR-23** Variable speed 0.5x–3.0x in 0.1 steps (Media3 `PlaybackParameters`, pitch preserved).
- **FR-24** Trim silence toggle (ExoPlayer skip-silence).
- **FR-25** Volume boost toggle (`LoudnessEnhancer`, +6 dB, on the audio session).
- **FR-26** Effects are global by default and can be overridden per podcast.
- **FR-27** Skip back/forward intervals configurable (defaults 10 s / 45 s).
- **FR-28** Per-podcast "skip first N seconds" and "skip last N seconds".

### 3.5 Up Next queue
- **FR-29** Ordered queue with drag-to-reorder and swipe-to-remove.
- **FR-30** "Play next" inserts at the top. "Play last" appends.
- **FR-31** When an episode finishes, the next item in the queue auto-plays (setting, default on), and the finished episode is removed from the queue.
- **FR-32** Per-podcast "auto-add new episodes to Up Next" (off / top / bottom).
- **FR-33** Clear queue action with confirmation.

### 3.6 Downloads
- **FR-34** Manual download with progress, cancel, and retry.
- **FR-35** Per-podcast auto-download of new episodes.
- **FR-36** Constraints for **automatic** downloads: Wi-Fi only (default on), only while charging (default off), mapped to WorkManager constraints. Manual downloads only need a connection, because the user asked for them explicitly.
- **FR-37** Auto-delete after played (off / immediately / after 24 h / after 7 days).
- **FR-38** Storage usage display, with a "delete all played downloads" action.
- **FR-39** Downloads survive app restart and resume after interruption, using HTTP Range requests (+ If-Range on the stored ETag). Fall back to a full restart when the server ignores the range.
- **FR-39a** Write to a `.part` file and rename on completion. Verify the final size against Content-Length when present. Failed downloads retry with exponential backoff (max 3 attempts), then show FAILED with a manual retry.
- **FR-39b** At most 2 concurrent downloads.

### 3.7 Feed refresh & notifications
- **FR-40** Periodic background refresh (default every **3 h**, options 1/3/6/12 h) via WorkManager.
- **FR-41** Pull-to-refresh on the library, New Releases and podcast detail screens.
- **FR-42** Use conditional GETs (ETag / If-Modified-Since) to avoid re-downloading unchanged feeds.
- **FR-43** New-episode notifications, toggled globally and per podcast. Batch them into a single summary notification when there are more than 3. Only episodes newer than the latest one already seen count as new; back-catalogue additions are stored quietly.
- **FR-44** De-duplicate episodes by GUID, falling back to enclosure URL.

### 3.8 Sleep timer
- **FR-45** Presets of 5/10/15/30/45/60 min, plus "end of episode".
- **FR-46** Fade out over the last 10 s. Shaking the device extends the timer by 5 min (toggle).

### 3.9 Settings (Profile tab)
- **FR-47** Appearance: dark (default), light, or follow system.
- **FR-48** Playback: skip intervals, default effects, auto-play the Up Next queue, played threshold, shake-to-extend, swipe actions.
- **FR-49** Storage: download constraints, auto-delete, storage used (internal storage only in v1).
- **FR-50** Refresh: interval, notifications.
- **FR-51** Privacy: Sentry crash reporting toggle and Sentry performance monitoring toggle, both on by default. Changes apply on next launch.
- **FR-52** Import/export OPML. App version and licences.

## 4. Non-functional requirements

- **NFR-1 Performance:** cold start to an interactive library in under 1.5 s on a mid-range device. Scrolling at 60 fps with 1,000+ episodes.
- **NFR-2 Battery:** no wake locks outside active playback or downloads. Refresh respects Doze via WorkManager, and requires battery-not-low.
- **NFR-3 Reliability:** playback position is never lost on process death. DB migrations are tested, with schema exported to `app/schemas`.
- **NFR-4 Offline:** everything except search and refresh works with no network.
- **NFR-5 Accessibility:** TalkBack labels on all controls, 48 dp touch targets, dynamic font scaling.
- **NFR-6 Privacy:** no analytics beyond Sentry. Sentry sends no PII (`sendDefaultPii=false`). Podcast Index credentials are not logged.
- **NFR-7 Security:** API key and secret are kept out of VCS (`local.properties` / CI secrets) and injected via BuildConfig.

## 5. Podcast Index integration

- Auth headers on every request: `User-Agent`, `X-Auth-Key`, `X-Auth-Date` (unix seconds), and `Authorization` = SHA-1(key + secret + date).
- Endpoints for v1: `/search/byterm` and `/podcasts/trending`.
- The app parses episodes from the RSS feed itself, which is the source of truth. The podcast directory (Podcast Index or Apple) is used for discovery only.

## 6. Data model (Room)

**Podcast**: id, feedUrl (unique), title, author, description, artworkUrl, website, subscribedAt, lastRefreshedAt, etag, lastModified, latestEpisodeAt

**PodcastSettings**: podcastId (PK/FK), effectsOverride, speed, trimSilence, volumeBoost, skipIntroSec, skipOutroSec, autoDownload, autoAddToQueue (OFF/TOP/BOTTOM), notifyNewEpisodes, episodeSort, showPlayed (column `showArchived`)

**Episode**: id, podcastId (FK), guid, title, description (HTML), pubDate, durationSec, enclosureUrl, enclosureType, enclosureLength, imageUrl?, playedState (UNPLAYED/IN_PROGRESS/PLAYED), positionMs, lastPlayedAt, playedAt?

**Download**: episodeId (PK/FK), status (QUEUED/RUNNING/DONE/FAILED/CANCELLED), localPath, bytesDownloaded, totalBytes, etag?, attempts, errorMessage?, workId, completedAt

**QueueItem**: episodeId (PK/FK), position (double, so inserts never renumber)

**Folder** (DB v3): id, name, color (palette index), createdAt

**PodcastFolder** (DB v3): podcastId (PK/FK → podcasts, cascade), folderId (FK → folders, cascade, indexed)

**LibraryOrder** (DB v5): itemKey (PK: `p<podcastId>` or `f<folderId>`), position (within its level: top of the library, or inside one folder)

Unique index on (podcastId, guid). Global settings live in DataStore. Sentry toggles live in SharedPreferences, because they are read synchronously at startup.

## 7. Navigation

Bottom nav: **Podcasts** · **Up Next** · **Discover** · **Profile**. New Releases, In Progress and Downloads open from Profile.
Persistent mini-player above the bottom nav. The full player slides up over everything except the bottom nav, with Playing and Details tabs; swipe sideways to move between them. Up Next is reached from the bottom nav.

## 8. Sentry

- DSN injected via BuildConfig. Environment and release are set from the build variant and versionName.
- Integrations: Android SDK, OkHttp (network spans), Room/SQLite (DB spans), Compose navigation (screen transactions).
- `tracesSampleRate` 1.0 in debug and 0.2 in release; null when performance monitoring is off. Profiling off.
- Settings toggles (FR-51) gate `SentryAndroid.init` at startup.

## 9. Branding

- **Label:** `Podcast Player`
- **Icon:** adaptive icon. A white play triangle flanked by two pairs of broadcast arcs, on a diagonal teal→indigo gradient (`#14B8A6` → `#4338CA`). It includes a monochrome layer for Android 13+ themed icons.
- Assets: vector `ic_launcher_background/foreground/monochrome`, `mipmap-anydpi-v26` adaptive XML, legacy PNG mipmaps (mdpi–xxxhdpi, square + round), a 512×512 Play Store icon, and a notification glyph.
- Theme accent colours come from the icon gradient (teal primary, indigo secondary).

## 10. Out of scope for v1 (deferred)

Filters/smart playlists · chapters & transcripts · Android Auto · home-screen widget · Wear OS · listening stats · bookmarks · cloud sync/backup · Chromecast · video podcasts · year-in-review · tablet layout · SD-card storage

## 11. Status

v1 is implemented (see README). Feed, OPML, date and show-notes parsing are covered by unit tests. The first full Android build and lint run happen in CI.
