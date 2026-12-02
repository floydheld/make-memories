# make memories

An Android app for sorting photos and videos into albums. Browse a folder on the phone or on a network share (SMB), and for each photo decide where it belongs: swipe up to mark it for an event folder like `2024/2024.05.01 Rome`, swipe down to mark it for deletion. The marks are applied together at the end, so nothing is touched until you say so.

<img src="docs/screenshot.jpg" alt="A photo of Neuschwanstein Castle in the app: its folder, file name, date and place above it, the folder it may go to below, the previous photo (marked) and the next one at the bottom" width="270">

- Photos and videos (JPEG, HEIC, PNG, WebP, GIF, MP4, MOV) from folders on the phone and on SMB shares
- Fast browsing: tap the sides to step, hold to fly through, pinch and double tap to zoom
- Destination folders by year and event date; folders whose date fits the photo are offered first, recent ones a tap away
- Moves related files along (RAW files, sidecars), renames on name clashes, renames event folders to the right date
- Date and place above each photo, from its metadata, file name or file dates; set a missing date, rotate losslessly
- Optional [Immich](https://immich.app) jobs: rescans, descriptions from folder names, albums
- A home screen widget with memories from Immich

Needs Android 16 or newer and access to all files (to move photos between folders).

## Install

With [Obtainium](https://obtainium.imranr.dev): add `https://github.com/floydheld/make-memories`. It installs the APK from the [releases](https://github.com/floydheld/make-memories/releases) and keeps it up to date.

The APKs are signed with the app's own key, SHA-256 fingerprint:
`53:0D:54:35:89:33:69:A6:79:65:2A:73:D5:24:EC:6F:7D:2A:15:0C:FB:64:35:79:EB:D1:55:89:F8:1A:E0:4E`

## Build

`./gradlew assembleRelease` builds an unsigned APK, `./gradlew assembleDebug` one signed with your debug key.

## Licence

[GPL-3.0](LICENSE). The photos in the screenshot are from Wikimedia Commons, CC0 (main photo: [Neuschwanstein 130713](https://commons.wikimedia.org/wiki/File:Neuschwanstein_130713.JPG) by Angela Huster).
