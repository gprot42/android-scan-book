# Scan Book

Hands-free Android book scanner. It photographs an open book (two pages at a time), notices when
you turn the page, counts "three, two, one", takes the next photo, and builds a PDF at the end.

## Use

1. Fix the phone above the book on a stand, in landscape. The top of the screen is the top of the page.
2. Drag the six dots to the corners of the book and the two ends of the spine. This crops and
   straightens every page, so it only needs doing once per setup.
3. Say "start". Turn the page when you hear the shutter. Once the book is still again it counts down
   and takes the next photo. Moving during the count starts the wait again.
4. Say "finish". The PDF is saved in `Download/ScanBook`.

| Say | Does |
| --- | --- |
| start / resume / continue | starts or carries on scanning |
| pause | pauses |
| scan again | deletes the latest scan and takes it again |
| delete pdf / delete scanned pdf / delete last pdf | deletes the newest PDF, once you say "confirm" (or "yes"); "cancel" or "no" keeps it |
| finish / end / stop | builds the PDF |

"scan" or "scanning" can be added, as in "pause scan" (but not after "end"). Every command also has a button.
Commands are English only.

## Options

- **Detect page turns** (on by default). Off means plain timing: count down, scan, repeat. It
  detects movement, not hands, so a hand resting still on the page will be in the photo. If it misses a
  turn, say "start" or tap "Scan now".
- **Countdown**: 1 to 15 seconds. The last three are spoken.
- **Page look**: "Clean" (default) removes shadows and whitens the paper, "B&W" is pure black and
  white with much smaller files, "Photo" leaves pages alone. It is applied when the PDF is made and the
  original photos are kept until then, so you can finish, change it, and finish again.

Speech is recognised on the phone by [Vosk](https://alphacephei.com/vosk/). The app has no internet
permission. Leaving the app pauses the scan, and pages are kept until you
choose "New book" or "Delete book". "Delete" in the "Book saved" box removes the PDF too.

## Build

`./build.sh` runs the tests and writes `scan-book-<version>.apk`. It needs JDK 17 or 21 and Android
SDK 36. The first build downloads the 40 MB speech model and checks its hash.
The version comes from `version.md`.

## Licence

[MIT](LICENSE). The app also bundles [Vosk](https://github.com/alphacep/vosk-api) and its
`vosk-model-small-en-us-0.15` speech model (Apache 2.0), [JNA](https://github.com/java-native-access/jna)
(Apache 2.0 or LGPL 2.1), and AndroidX and Kotlin libraries (Apache 2.0).
