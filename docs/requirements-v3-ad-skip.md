# Podcast Player — v3: Commercial skip

Skips ads, per podcast. Off by default; with it off the app behaves exactly as before.

There is no SponsorBlock-style shared database for RSS podcasts: SponsorBlock covers YouTube, Spot SponsorBlock covers Spotify, and most RSS shows insert ads dynamically, so crowd-submitted timestamps would often be wrong. Ads are found on the device instead, two ways.

## 1. Decisions

| Decision | Choice |
|---|---|
| Setting | Global (Profile › Playback, default Off), overridable per podcast: Default / Off / Show a Skip button / Skip automatically |
| Detection | (a) ad chapters; (b) audio repeated across episodes of the same podcast |
| Server | None. Fingerprints and segments stay on the device |
| Repeated-audio scope | Downloaded episodes only (the audio must be decoded) |
| Licensing | Own implementation; no GPL code (e.g. TrimPlayer) copied |
| Monitoring | Failures go through `ErrorReports.handled` with `feature` = `ad_analysis` or `ad_chapters` |

## 2. Requirements

### 2.1 Setting
- **AD-1** Profile › Playback › "Skip ads" sets the global mode: Off (default) / Show a Skip button / Skip automatically (DataStore `ad_skip_mode`).
- **AD-1a** Podcast settings › Commercials › "Skip ads": Default (follow the global mode, shown as e.g. "Default (skip automatically)") / Off / Show a Skip button / Skip automatically. Stored as `adSkipMode` on `podcast_settings` (default `DEFAULT`) and carried in the backup file.
- **AD-1b** The backup file carries the global mode (`adSkipMode`) as well as each podcast's. Restore applies the global mode only when the install is still on Off, so it never undoes a local choice.
- **AD-1c** The backup file carries the ad catalog (`adCatalog`, fingerprints as Base64): every "Not an ad" entry, then known ads most recently heard first up to 2 MB of fingerprints. Restore merges: an entry matching half or more of an existing one's audio updates it (rejected if either is, later last-heard, larger match count); new entries are added with their dates unless expired (90 days) or of another fingerprint version, then searched for in downloads; nothing is deleted; the 2000-entry cap applies after. Detected segments and episode fingerprints are not backed up: dynamically inserted ads can sit at different times in a new download, and episodes are re-checked when downloaded.
- **AD-2** Turning skipping on (globally, or for a podcast) queues analysis of the affected podcasts' unchecked downloads.

### 2.2 Ad chapters
- **AD-3** The RSS parser reads `<podcast:chapters url type>` (Podcasting 2.0) into `episodes.chaptersUrl`.
- **AD-4** When an episode of an ad-skipping podcast loads, and when it is analysed, the chapters JSON is fetched and parsed.
- **AD-5** ID3 `CHAP` frames in MP3s (streamed or downloaded) are read from the track metadata during playback.
- **AD-6** A chapter is an ad when its title has a whole-word match for ad/ads/advert(isement)/sponsor(ed)/commercial/promo/mid-roll/pre-roll/post-roll/"brought to you by" (not "ad-free"). It ends at its end time, else the next chapter, else the episode end; ad chapters shorter than 5 s or longer than 15 min are ignored.

### 2.3 Repeated audio
- **AD-7** After a download completes (podcast not Off), `AdAnalysisWorker` decodes it with `MediaExtractor`/`MediaCodec`, downmixes to mono 8 kHz and fingerprints it: one 32-bit hash per 64 ms from 33 log-spaced bands between 300 and 2000 Hz (Haitsma–Kalker style). Quiet frames hash to 0 and never match. One analysis at a time; battery-not-low.
- **AD-8** The fingerprint is compared with the podcast's 12 most recent other fingerprints. Offsets are found by voting on matching 16-bit hash halves, then verified frame by frame: audio matches where a 2 s window differs in ≤ 30 % of bits. Shared stretches of 20 s to 10 min (and at most half the shorter episode) become segments on **both** episodes. Shorter shared stretches, down to 10 s, count too when they are within 2 s of an ad (found now, by the catalog, by a chapter or by an earlier check), or of another such stretch, so short spots in a break of several ads are caught; on their own they are jingles and are ignored.
- **AD-9** Fingerprints (~225 KB per hour) are kept for every downloaded episode, plus the newest 15 per podcast after their downloads are deleted.
- **AD-9a** Ad catalog: every ad found (repeats and ad chapters of fingerprinted episodes, at least 15 s) not already known is stored as the fingerprint of just its audio (~4 KB per minute). Each checked episode, from any podcast, is first searched for every catalog entry (one index per episode, reused for all entries); a match of at least 15 s marks that stretch. Entries record when they were last heard; ones not heard for 90 days are dropped, and at most 2000 are kept.
- **AD-9b** "Not an ad" marks catalog entries for the same audio rejected (or adds the stretch as a rejected entry), so it is never skipped in any podcast; Restore clears that. Profile › Ad detection shows the catalog's size and can clear it.
- **AD-9c** When a check adds new ads to the catalog, or "Not an ad" marks catalog audio, every other downloaded, unplayed, fingerprinted episode (any podcast) is searched for just those entries, from its stored fingerprint, so earlier checks never need re-running.

### 2.4 Playback
- **AD-10** While playing, the position is checked every 250 ms. In automatic mode an ad is skipped when playback enters its first 3 s, once per load; a snackbar and the player show "Skipped m:ss ad · Undo". Ads that overlap it or start within 3 s of its end (and those after them, from any source) are one break, skipped in the same jump, and the time shown is the whole break's. Undo goes back to the break's start and plays all of it.
- **AD-11** In button mode (and inside an ad that wasn't auto-skipped, e.g. after scrubbing into it) the player and mini player show "Skip ad".
- **AD-12** Skip forward (button, notification, headset, Bluetooth next) and "Skip ad" inside an ad jump to the end of its break.
- **AD-13** "Not an ad" marks the segment rejected: it is never skipped again, and the same audio found later in other episodes is created rejected. Rejected and accepted segments are never merged.

### 2.4a Marking an ad by hand
- **AD-19** While an episode of an ad-skipping podcast is loaded and no known ad is playing, the full player shows "This is an ad". A tap marks the ad around the play head (source `MANUAL`) and jumps to its end. Edges are guessed: a known segment within 60 s, else the longest pause in the stored fingerprint within 60 s, else 30 s from the tap.
- **AD-20** For 60 s after that the player shows "Marked m:ss ad" with Undo (removes it and returns to the tap) and Adjust. "Still an ad", tapped within 30 s of a marked ad's end, makes that ad longer. Tapping inside audio marked "Not an ad" restores it instead.
- **AD-21** Marks made in a downloaded episode go into the ad catalog 60 s after their last change (or once the episode is fingerprinted, or at the next catch-up), and downloads are searched for them. Parts already in the catalog are left out. Marks made while streaming stay in that episode only.
- **AD-22** Marked ads can be adjusted or removed later in the episode's Ads section. Audio no longer marked is taken out of the catalog and out of the segments it gave other downloads. "Not an ad" on a marked ad removes the mark without rejecting its audio.

### 2.5 Seeing what was found
- **AD-14** The full player marks ad segments (not rejected ones) under the scrubber.
- **AD-15** Episode details has an "Ads" section, shown when the podcast skips ads or the episode already has segments: how many ads and their total length; whether repeated-audio analysis is running, done, not yet run, or needs a download; and each segment with its times, length and source for chapter ads ("Chapter: <title>"; matched audio has no label). Tapping a segment plays from its start; "Not an ad" / "Restore" toggles it.

### 2.6 Running and watching detection
- **AD-16** Episode details › Ads has "Check for ads" (unchecked downloads) or "Check again" (re-compares with the newest episodes, reusing the stored fingerprint). A manual check runs even if the podcast's ad skipping is off. The status line shows waiting, running with %, failed with the reason, or done.
- **AD-17** Profile › Data › "Ad detection" shows checks in progress from WorkManager (Checking with a progress bar, Waiting, Failed with reason + Retry), then downloads from the database: "Not checked" as a flat list with Check, and "Checked" as one collapsible row per podcast (episodes, ads found, Skip ads off), collapsed by default, expanding to its episodes with Recheck. Tapping a row opens the episode. The episode's Ads section also shows for any downloaded episode, so it can be checked with skipping off.
- **AD-17a** Catch-up instead of a "Check all" button: at app start and after each periodic feed refresh, every unchecked download of podcasts with skipping on is queued (also when skipping is turned on). Queued checks are left alone; failed ones are not re-queued while WorkManager still remembers them (about a day), so an undecodable file isn't retried on every start; they keep their Retry button.
- **AD-18** A running check shows an ongoing, silent notification ("Ad detection" channel) with progress and Cancel. It is a plain notification, not a foreground service: the app declares none for background work. Progress is the share of the file decoded, reported every second.

## 3. Data model (DB v8 and v9)

- `podcast_settings.adSkipMode` TEXT NOT NULL DEFAULT 'DEFAULT'
- `episodes.chaptersUrl` TEXT
- **episode_segments**: id, episodeId (FK, cascade), startMs, endMs, source (CHAPTER_FEED / CHAPTER_ID3 / REPEAT / MANUAL), label?, rejected, catalogPending (DB v14)
- **episode_fingerprints**: episodeId (PK/FK, cascade), podcastId (indexed), version, hashes (BLOB), createdAt
- **ad_catalog** (DB v9): id, version, hashes (BLOB), lengthMs, rejected, sourcePodcastId?, firstSeenAt, lastSeenAt (indexed), matchCount

Migration 7→8 adds the columns and tables; 8→9 adds `ad_catalog`. Both skip any step already done (and add main's v6/v7 columns if missing), because test builds of this branch used v6–v8 for them before main took v6 for episode numbers and v7 for auto-archive.

## 4. Out of scope

Repeated-audio detection for streamed episodes; sharing segments between users; transcript/AI-based detection.
