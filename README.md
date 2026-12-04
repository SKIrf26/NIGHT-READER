# 🌙 Night Reader

An Android audiobook + ebook player for phone and Wear OS, built for falling asleep to a good book.

## What it does

**Reads almost any book format**
| Kind | Formats |
|---|---|
| Ebooks (read aloud or read on screen) | EPUB 2/3, PDF (text + original page view), MOBI, AZW, AZW3/KF8, PRC/PDB, FB2 / FB2.ZIP, DOCX, ODT, RTF, HTML/XHTML, Markdown, TXT |
| Comics | CBZ, CBR (pinch-to-zoom) |
| Audiobooks | MP3, M4A, M4B, AAC, OGG/Opus, FLAC, WAV, WMA, WebM |
| Split audiobooks | Pick several MP3s at once, a **whole folder**, or a **ZIP of MP3s**. They become one book played in order (natural sort: `part 2` before `part 10`) |

Not supported: DRM-protected Kindle/Adobe/Apple books (no app can legally open these), and HUFF/CDIC-compressed old MOBIs (convert those with Calibre).

**Read-aloud with natural voices**
- Uses every text-to-speech engine on the phone. The Voices screen lists them all, filters to **Natural** (neural) voices, previews each one, and lets you set favorites and a per-book voice.
- One-tap links to install the best free natural voices: *VoxSherpa TTS* (offline Kokoro neural voices, best quality on fast phones) and *Speech Services by Google*.
- The spoken sentence and word are highlighted, and the reader auto-scrolls with the voice.
- Speed, pitch, pause between sentences, skipping footnote numbers and web addresses.
- A pronunciation-fix list teaches the voice how to say names it gets wrong.
- Double-tap any paragraph, or long-press it and choose "Read from here", to start reading there.

**Sleep features**
- Sleep timer: 5 min–3 h, custom, or *end of chapter*.
- Volume fades out gently over the last seconds.
- **Shake to restart the timer** without opening your eyes.
- When playback resumes it rewinds automatically, and a *"Fell asleep here"* bookmark is saved.
- Bedtime mode can start the timer automatically during night hours.
- Smart rewind after long pauses.

**Premium reader features**
- Library with covers, progress bars, filters (Reading, Audiobooks, Favorites, Finished…), sort, search, and grid or list view.
- Themes: Light, Sepia, Dark, AMOLED Black. Adjustable font, size, line spacing, margins, justification and brightness.
- Table of contents, full-text search, bookmarks, 4-colour highlights, copy, share, and translate/look-up.
- Keep-screen-on, volume-key page scrolling, listening-time stats.
- Audiobooks: speed 0.5–3.5×, skip silence, volume boost, configurable skip intervals, part list.
- Notification, lock screen and Bluetooth/headset controls, plus "Open with Night Reader" from file managers.

**Chromecast / Google Cast speakers**
- Tap the Cast icon to play on any Cast speaker, Nest speaker, smart display or speaker group in your house. Audiobooks stream directly; ebooks are turned into audio on the phone a few minutes ahead and streamed. Sleep timer, bookmarks and progress keep working, and you can control it from the notification or lock screen.

**Wear OS**
- *Passthrough:* anything playing on the phone automatically shows in the watch's media controls.
- *Watch app:* a full remote for the phone (play/pause, skip, chapters, speed, sleep timer, choose a book, bookmark).
- *Standalone:* "Send to watch" on any book copies it to the watch. You can then listen there with Bluetooth headphones, with no phone needed, including the sleep timer.

---

## Getting the app

Every push to `main` builds automatically (**Actions** tab → latest run → *Artifacts* → `NightReader-build-N`):

| File | Use |
|---|---|
| `NightReader-phone.apk` | Install directly on a phone (sideload) |
| `NightReader-watch.apk` | Install directly on a watch (`adb install`, or a sideload app such as *Easy Fire Tools* / *Wear Installer*) |
| `NightReader-phone-playstore.aab` | Upload to Play Console, phone |
| `NightReader-watch-playstore.aab` | Upload to Play Console, **Wear OS** form factor |

Push a tag like `v1.0.1` and the files are also attached to a GitHub Release.

## One-time setup: signing key (needed for Play Store)

In the repo, go to **Settings → Secrets and variables → Actions → New repository secret** and add these four:

| Secret | Value |
|---|---|
| `NIGHTOWL_KEYSTORE_BASE64` | contents of `keystore-base64.txt` |
| `NIGHTOWL_KEYSTORE_PASSWORD` | from `secrets.txt` |
| `NIGHTOWL_KEY_ALIAS` | `nightreader` |
| `NIGHTOWL_KEY_PASSWORD` | from `secrets.txt` |

Then re-run the build. Until these are set, builds are signed with a throwaway debug key. That's fine for sideloading but Play will reject it. **Back up `night-reader-upload.jks` and its password somewhere safe.** You need it for every future update.

## Publishing to friends on Google Play

1. **Play Console → Create app** → name *Night Reader*, App, Free.
2. Accept **Play App Signing** when asked (Google holds the real signing key; your file is the *upload* key).
3. **Testing → Internal testing → Create release** → upload `NightReader-phone-playstore.aab`.
4. **Advanced settings → Form factors → Add Wear OS**, then upload `NightReader-watch-playstore.aab` to the Wear OS internal-testing track.
5. **Testers:** create an email list of your friends (up to 100). Copy the opt-in link and send it to them.
6. Complete the required forms: *App content* (no ads; data safety: **no data collected or shared**; target audience 13+), store listing (use the files in `store/`), and content rating questionnaire.
7. Friends open the opt-in link, then install from Play on the phone. On the watch, the Play Store shows Night Reader under *Apps on your phone*, or they can search for it.

Internal testing doesn't need Google's full review, and updates reach testers within minutes. (Personal developer accounts created after Nov 2023 need a 14-day closed test with 12 testers before they can go to *Production*. You don't need Production to share with friends.)

## Building locally (optional)

Android Studio (Ladybug or newer) → *Open* this folder → Run `app` on a phone or `wear` on a watch/emulator.
Command line: `./gradlew :app:assembleRelease :wear:assembleRelease`.

## Project layout

```
core/   shared: book models, library storage, settings, TTS player (Media3), playback hub, sleep timer, media service
app/    phone app: importers for every format, Compose UI, Wear sync
wear/   watch app: phone remote + standalone player, receives books from the phone
tools/  sample-book generator + emulator smoke test (runs in CI)
```
