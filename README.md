# Photo Frame Slideshow

Turns an Android tablet (11 or newer) into a digital photo frame. Choose an album once, and from then on opening the app starts a shuffled slideshow right away, even without internet.

No ads, no tracking, no server.

## Install
1. In the tablet's browser, open the [latest release](https://github.com/yayaya142/photo-frame-app/releases/latest) and download the APK.
2. Open the file and allow installing from an unknown source.

To update later, tap **Check for updates** at the bottom of the settings. Your settings and saved photos stay.

## First setup
**My Google Photos** (private, no link):
1. Sign in to the Google Photos app on the tablet, with backup turned on.
2. In Photo Frame choose "My Google Photos", tap "Choose photos", open Albums and select photos. The cloud needs Android 12 or newer.
3. On any version you can also select photos inside Google Photos, tap Share, and choose "Show in Photo Frame".

The app keeps its own copies, only on the tablet. New photos do not arrive by themselves: use Settings → "Add photos".

**Sign in with Google** (private, updates by itself): scan one QR code, sign in and choose albums. Google opens this only to projects it has approved, so it needs a free Google project of your own and Google's acceptance. See [the guide](docs/google-account.md). It has not been tested against a real approved project yet.

**Shared album link** (updates by itself):
1. In Google Photos, open the album, tap Share and choose "Create link".
2. Paste the link in the app, or share it straight to the app.

Anyone who has the link can see the album. The app keeps the link only on the tablet.

**Network folder** (private, updates by itself, no Google): a shared folder on a computer or network drive (NAS) at home.
1. Share the folder and give one user permission to read it. SMB 2 or newer is needed; folders open to everyone are not supported.
2. In the app choose "Network folder" and enter the folder, such as `192.168.1.20/Photos`, with that user's name and password.

Folders inside it are included. The app looks for new, changed and deleted photos every hour, also when it is not open (Settings → "Look for new photos": every hour, 6 hours, once a day, or by hand). It reads the list and downloads only what is new. It never writes to the folder, and keeps screen-size copies for when the network is off. It does not need the internet. JPEG, PNG, WebP, HEIC and BMP are shown.

**Album on this tablet:** allow access to photos and choose an album or a folder.

## Use
- The first time, Android shows a "Viewing full screen" message. Tap "Got it" and it will not come back.
- Swipe for the next or previous photo.
- Tap for pause, favorite, hide this photo, and settings.
- When two photos share the screen, a tap also opens the one you touched, whole and large. Hold any other photo to open it. Zoom with two fingers or a double tap; tap to close.
- **Order:** shuffle, shuffle with new photos more often, newest first, oldest first, or by name. While shuffling, favorites and photos taken on this day in earlier years come up more often.
- **Transitions:** choose one, several or all of eleven, and they take turns. The same goes for seven kinds of gentle motion.
- **Looks:** borders, color tones, clock, date, and the name of the folder.
- Screen saver: Settings → "Use as screen saver".
- Start by itself: Settings → "Start when the tablet turns on", then allow "Display over other apps".

## With Office Panel Kiosk
Photo Frame works as the photo mode of [Office Panel Kiosk](https://github.com/yayaya142/office-panel-kiosk) and leaves the screen, brightness and startup to it. See [the guide](docs/office-panel-kiosk.md).

## Start from Tasker
Use the action **App → Launch App** and choose Photo Frame Slideshow. No parameters are needed. It works when the app is closed, in the background, or showing its settings.

## If Google changes the album page
The app reads Google's public album page, which is not an official interface and may change. If that happens the slideshow continues with the saved photos, nothing is deleted, and the settings say that the page has changed. Then:
1. Check for an app update.
2. If there is none, one file needs fixing: [`AlbumParser.kt`](app/src/main/java/io/github/yayaya142/photoframe/google/AlbumParser.kt). You can ask Claude: "Google changed the album page, fix AlbumParser and add a test for the new format".
3. Until then, you can switch to an album on the tablet.

## Development
- Tests: `./gradlew testDebugUnitTest`
- Test against real albums, with a list of links kept outside the repository: `ALBUM_LINKS=/path/links.txt ./gradlew testDebugUnitTest --tests '*LiveAlbumTest'`
- New version: raise `appVersion` in `app/build.gradle.kts`, push, then Actions → Release → Run workflow. With the signing key in the secrets, GitHub Actions builds, signs and publishes it.
- Signing: the key is **not** in this repository. It belongs in the Actions secrets `KEYSTORE_BASE64` and `KEYSTORE_PASSWORD`. Keep a copy: without it, updating means uninstalling the app first.

- Test against a real Samba server (Linux, root): `tools/samba.sh /tmp/photos`, then `LC_ALL=C.UTF-8 SMB_TEST=/tmp/photos ./gradlew testDebugUnitTest --tests '*NetworkTest*'`. The folder is emptied.
- Libraries: every file is pinned by SHA-256. After changing a version, run `./gradlew --write-verification-metadata sha256 testDebugUnitTest lintRelease assembleRelease assembleDebug` on Linux and review the difference.

Design decisions are explained in [DECISIONS.md](DECISIONS.md). Interface icons: Google's Material Icons, Apache License 2.0. Headings: Marcellus by Astigmatic, [SIL Open Font License](licenses/Marcellus-OFL.txt). The licences of all libraries are in [licenses.txt](app/src/main/assets/licenses.txt), also inside the APK.
