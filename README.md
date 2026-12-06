# Podcast Player

An Android podcast player. Everything stays on the device by default, with no account. Backup to a file and sync with a gPodder server or Nextcloud are optional.

Requirements: [`docs/requirements-v1.md`](docs/requirements-v1.md), [`docs/requirements-v2-sync.md`](docs/requirements-v2-sync.md), [`docs/requirements-v3-ad-skip.md`](docs/requirements-v3-ad-skip.md).

## Features

- **Discover:** Podcast Index search and trending, adding a feed by URL, and a preview before subscribing.
- **Library:** podcast grid with unplayed badges and three sort orders, colour-coded folders to group shows, plus New Releases (last 14 days), In Progress and Downloads views in Profile.
- **Playback:** Media3 background playback with lock-screen, notification, headset and Bluetooth controls. Next/previous buttons act as skip forward/back.
- **Effects:**
  - variable speed (0.5–3x)
  - trim silence
  - volume boost
  - per-podcast overrides of the above
  - configurable skip intervals
  - per-podcast intro/outro skip
- **Commercial skip (per podcast):** off, a Skip ad button, or automatic with Undo. Ads are found from the show's chapters (Podcasting 2.0 JSON chapters and ID3 chapters) and, for downloaded episodes, from audio that repeats across episodes of the same show (on-device fingerprinting, no server). "Not an ad" stops a segment being skipped, here and in other episodes with the same audio. Found ads are marked under the player's scrubber and listed in episode details.
- **Up Next:** its own bottom-nav tab (also in the full player). Drag to reorder, swipe to remove, play next/last, per-podcast auto-add, auto-advance.
- **Downloads:** a custom WorkManager + OkHttp downloader that resumes with HTTP Range, retries 3 times, and runs at most 2 downloads at once. Episodes added to Up Next are downloaded automatically (can be turned off). Auto-downloads can be limited to Wi-Fi only and/or while charging. Played downloads can be auto-deleted.
- **Refresh:** a periodic background refresh (every 3 h by default) using conditional GETs, followed by new-episode notifications.
- **Sleep timer:** presets or end of episode, with a 10 s fade-out and shake to add 5 min.
- **Show notes:** links are clickable and `hh:mm:ss` timestamps seek the player.
- **Episode lists:** swipe actions, and long-press for multi-select.
- **Archive played episodes:** on by default (Settings → Playback); an episode is archived once it's marked played, whether it finished, was marked by hand or was played on a synced device. Its download follows the "Delete played downloads" setting.
- **Auto-archive:** per podcast, new episodes whose title matches a regular expression (case-insensitive) are archived on arrival and skip notifications, Up Next and auto-download. The editor previews matches and can archive existing ones too.
- **Theme:** dark-first, with light and follow-system options. Player and podcast headers take their tint from the artwork.
- **Sentry:** error and performance monitoring, with two separate opt-out toggles in Profile → Privacy.

## Backup & sync (optional)

Profile → Backup & sync. Both are off until set up.

- **Backup file:** a JSON snapshot of subscriptions, folders and each episode's progress, played and **archived** state. Pick any file location in the system picker (Google Drive, Nextcloud, a Syncthing folder, local storage); it's overwritten daily or on demand. Restore merges and never deletes.
- **Sync:** subscriptions, progress and played/unplayed over the gPodder sync API, so it also works with AntennaPod, Kasts and gPodder.
  - *gPodder server:* gpodder.net (free account) or a self-hosted [oPodSync](https://github.com/kd2org/opodsync), goPodder, gpodder2go or rpodder.
  - *Nextcloud:* needs the [GPodder Sync](https://apps.nextcloud.com/apps/gpoddersync) app; sign-in uses Nextcloud's browser login, so the app only ever holds an app password.
  - Archived state isn't part of the gPodder protocol, so it travels in the backup file only.

## Build

Same setup as tvtracker: JDK 17, Android SDK 35.

```sh
./gradlew :app:assembleDebug
./gradlew :app:testDebugUnitTest
```

Build-time values are all optional. For each one, the precedence is `-P` Gradle property > environment variable > `local.properties`:

| Purpose | Gradle property | Env var | local.properties |
|---|---|---|---|
| Podcast Index key | `podcastIndexKey` | `PODCAST_INDEX_KEY` | `podcastindex.key` |
| Podcast Index secret | `podcastIndexSecret` | `PODCAST_INDEX_SECRET` | `podcastindex.secret` |
| Sentry DSN | `sentryDsn` | `SENTRY_DSN` | `sentry.dsn` |
| Sentry auth token (mapping upload) | — | `SENTRY_AUTH_TOKEN` | `sentry.authToken` |

- Discovery uses Podcast Index when both credentials are set (free keys at https://api.podcastindex.org). Without them, search and trending fall back to Apple's keyless iTunes Search API, so discovery always works.
- Without a DSN, Sentry is off.
- With a Sentry auth token, release builds upload their ProGuard/R8 mapping to the `gibert/podcastplayer` Sentry project so crash stack traces are readable. Without a token, the upload is skipped.

### CI and releases

`.github/workflows/build.yml` runs on every pull request and every push to `main`: unit tests, then a debug build, then lint. Pushing a `v*` tag also builds a release APK and publishes a GitHub release.

Repository secrets:

- `PODCAST_INDEX_KEY`, `PODCAST_INDEX_SECRET`, `SENTRY_DSN`, `SENTRY_AUTH_TOKEN`
- `PODCAST_KEYSTORE_BASE64`, `PODCAST_KEYSTORE_PASSWORD`, `PODCAST_KEY_ALIAS`, `PODCAST_KEY_PASSWORD` (release signing; without them the release APK is unsigned)

## Architecture

- `data/db`: Room entities and DAOs (podcasts, podcast settings, episodes, downloads, queue)
- `data/feed`: streaming RSS parser, OPML, date/duration parsing, feed fetcher with conditional GETs
- `data/remote`: `PodcastDirectory` with Podcast Index and Apple (iTunes Search) implementations, used for discovery only
- `data/repo`: subscriptions, refresh/merge, episode actions, and the Up Next queue
- `download`: download front end and the resumable `DownloadWorker`
- `playback`: `PlaybackService` (Media3 session, effects, progress saving, queue advance), `PlayerController` (UI side), and `SleepTimer`
- `adskip`: commercial skip. `AdChapters`/`ChapterJson` (ad chapters), `Fingerprinter` + `RepeatMatcher` (repeated-audio detection), `PcmDecoder`, `AdSkipRepository`, `AdAnalysisWorker`, and `AdSkipper` (skipping during playback)
- `work`: periodic `RefreshWorker`
- `backup`: backup file format (`BackupCodec`), `BackupManager` (snapshot/restore) and the daily `BackupWorker`
- `sync`: gPodder/Nextcloud client, the outbox `SyncRecorder`, `SyncEngine` (one sync run) and `SyncWorker`
- `ui`: Compose screens

Dependencies are hand-wired in `AppContainer`, the same pattern tvtracker uses.
