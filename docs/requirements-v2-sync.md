# Podcast Player — v2: Backup & Sync

Adds an **optional** way to back up and sync listening progress. Both features are off by default; with neither set up the app behaves exactly as v1 (local only).

This revises the v1 scope decision "Sync / accounts: None". Everything still works without an account; sync is opt-in and uses free, open backends rather than a server of our own.

## 1. Decisions

| Decision | Choice |
|---|---|
| Phase A | Automatic JSON backup to a file the user picks (Storage Access Framework). No server. |
| Phase B | Live sync over the gPodder sync API: any gPodder-compatible server, or Nextcloud with the GPodder Sync app |
| Archived state | Not in the gPodder protocol. It is kept in the Phase A backup file only |
| Conflicts | Newest change wins, per episode, compared at second precision |
| Credentials | Private SharedPreferences (`android:allowBackup="false"` keeps them on the device). Never logged or sent to Sentry |
| Monitoring | Failures go through `ErrorReports.handled` with `feature` = `backup` or `sync`; host only, no URLs or usernames |

## 2. Phase A — backup file

- **BK-1** Settings › Backup & sync › "Backup file": the user creates a file with the system picker (`ACTION_CREATE_DOCUMENT`, default name `podcast-player-backup.json`). A single file, not a folder tree, so it works with Google Drive, Nextcloud, Syncthing folders and local storage alike. The app keeps a persistable read/write grant.
- **BK-2** Automatic backup: daily WorkManager job (battery-not-low), overwriting the chosen file, plus a one-off backup a minute after episodes are archived or unarchived (by hand or by auto-archive), since that state isn't synced. Off until a file is chosen; can be turned off.
- **BK-3** "Back up now" action. Shows the time of the last successful backup, or the last error.
- **BK-4** "Restore from file" (`ACTION_OPEN_DOCUMENT`). Restore **merges**; it never deletes local subscriptions or episodes.
- **BK-5** Backup contents (JSON, `formatVersion` 1):
  - subscriptions: feed URL, title, subscribed-at, per-podcast settings
  - folders and folder membership (by feed URL)
  - episode state for every episode that isn't untouched: feed URL, GUID, enclosure URL, played state, position, last-played-at, played-at, **archived**
  - not Up Next: the queue is listening-in-progress state and isn't backed up (older files' `upNext` is ignored)
  - the global Skip ads setting (see v3), restored only onto an install still on Off
  - the ad catalog (see v3): "Not an ad" entries and up to 2 MB of known ads, merged on restore
  - library: the Podcasts grid's sort and its custom (drag to reorder) order, with shows keyed by feed URL and folders by name (optional; older files lack it)
- **BK-6** Restore rules:
  - Missing subscriptions are subscribed (feed fetched); failures are listed afterwards, like OPML import.
  - Episodes match by (feed URL, GUID), falling back to enclosure URL. Episodes not in the current feed are skipped.
  - The backup's episode state replaces the local one when the backup is newer, or the local episode is untouched. Archived is OR-ed.
  - Folders match by name; missing ones are created. Per-podcast settings are applied only to podcasts the restore subscribed.
  - The custom library order is restored only when the backup used it and the local library has no custom order of its own (a new install, or one never reordered); the sort then switches to Custom. Shows and folders the backup doesn't place show first. Otherwise the local order and sort are kept.
- **BK-7** When sync (Phase B) is on, subscriptions added by a restore are synced like any other subscribe. Restored episode state is **not** synced, so an old backup can't overwrite newer progress on the server.

## 3. Phase B — gPodder sync

### 3.1 Providers
- **SY-1** Settings › Backup & sync › "Sync service": None (default) / gPodder server / Nextcloud.
- **SY-2** gPodder server: server URL (default `https://gpodder.net`), username, password. Works with gpodder.net, oPodSync, goPodder, gpodder2go, rpodder and other implementations of the gPodder API v2. HTTP Basic auth on each request. The app registers a device id (`podcastplayer-<random>`, stored) on first sync.
- **SY-3** Nextcloud: server URL, then sign-in with **Nextcloud Login Flow v2** (opens the browser, polls for an app password). Manual username + app password is the fallback. Uses the GPodder Sync app endpoints under `/index.php/apps/gpoddersync/`.
- **SY-3a** Plain `http://` server addresses are allowed (for self-hosted servers on a home network without a reverse proxy). The sign-in dialog warns that the password and listening history are sent unencrypted. A typed address without a scheme defaults to `https://`. Because Android's cleartext policy is app-wide, `http://` feeds and episode files also load.
- **SY-4** "Test connection" verifies credentials before saving. "Sign out" clears credentials, sync timestamps and the outbox.

### 3.2 What syncs
| Local change | gPodder action |
|---|---|
| Subscribe / unsubscribe | subscription `add` / `remove` |
| Pause, stop or switch episode with progress | `play` with `started`, `position`, `total` (seconds) |
| Mark played (manually or by finishing) | `play` with `position` = `total` |
| Mark unplayed | `new` |
| Archive / unarchive | not synced (backup file only) |

- **SY-5** Local changes are recorded in an outbox table, coalesced to the latest change per episode and per feed. Recording happens only while a sync service is configured.
- **SY-6** Periodic progress saves during playback (every 10 s) are **not** recorded; only pause/stop/switch and played/unplayed are.

### 3.3 Sync run
- **SY-7** Order: upload subscription changes → download subscription changes since the last run and apply them → download episode actions since the last run and apply them → upload pending episode actions. Each `since` timestamp is stored per provider.
- **SY-8** Applying remote subscriptions: `add` subscribes (feed fetched), `remove` unsubscribes. Feeds that fail to load are retried next run.
- **SY-9** Applying remote episode actions: matched by (podcast URL, GUID), falling back to enclosure URL. Applied only when newer than the local episode's last change and than any pending outbox entry for it. `play` with `position` ≥ `total` − played threshold marks played (and runs the usual played side-effects: leave Up Next, auto-delete download); otherwise it sets the position and IN_PROGRESS. `new` marks unplayed. `download`/`delete` are ignored.
- **SY-10** Applying remote changes never re-records them in the outbox.
- **SY-11** Triggers: after each periodic feed refresh, when playback pauses (debounced 30 s, network required), on app start, and via "Sync now". A failed run is retried by WorkManager with backoff; the outbox is kept until the server accepts it.
- **SY-12** The settings screen shows the last successful sync time and the last error.

## 4. Data model (DB v4)

- **sync_episode_actions**: podcastUrl, episodeUrl (PK pair), guid?, action (PLAY/NEW), timestamp (ms), startedSec?, positionSec?, totalSec?
- **sync_subscription_changes**: feedUrl (PK), subscribed, timestamp (ms)

Migration 3→4 creates both tables. Sync settings, credentials, device id and `since` timestamps live in SharedPreferences (`sync`). Backup file URI and status live there too.

## 5. Out of scope

Syncing archived state, Up Next or per-podcast settings over gPodder; our own sync server; end-to-end encryption of the backup file; multiple backup generations (rely on the storage provider's versioning).
