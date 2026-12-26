# Progress tracker

Last change: 26 December 2026.

## Current phase

A first version that builds. Version 0.1.81 opened on a phone and crashed when it sorted a folder. Version 0.1.82 fixes that. No phone has run it yet.

## Current goal

Unit 07: run it on a real phone and fix what turns up.

## Completed

- Branch `Android/new-explorel` from `1ed0ac046f007702933e9fdff9653caa3b70e577`, the tip of `dev/build81-app2` on 26 December 2026.
- Units 01 to 06 of the [build plan](specs/00-build-plan.md).

### What was run

| Check | Result |
| --- | --- |
| `gradle :core:test`, 78 tests | Passed. Real Samba, an SFTP server, a program built from `Companion/`, damaged and locked archives, copies cut off at three points |
| `gradle :apk:test`, 25 tests | Passed. The real screens on Android 14's framework, on a computer |
| `gradle :apk:engineTest`, the same 78 | Passed, with the rewritten classes of the APK and without the parts of Java that Android lacks |
| `gradle :desugar:test`, 4 tests | Passed. Each kind of lambda gives the same answer before and after |
| All 1,447 rewritten lambdas and their classes | Loaded and verified by Java |
| `gradle :apk:apk` | Built and signed with a debug key. 8 MB |
| The finished APK | No `invoke-custom` left. All 6,160 classes, methods and fields it needs of Android are in Android 8 or behind a check. Android 14's own reader accepts the file. The check refuses 0.1.81 |
| Patterns for Markdown and DXF | Accepted by ICU, the engine that Android uses |
| Calls newer than Android 8 | Compared with the list of Android's public classes. All are behind a check |
| 3D shaders | Compiled by the reference compiler. Never drawn |

### What was not run

- Version 0.1.82 on a phone or an emulator. Android's runtime can't be had here: Ubuntu has its library but not its Java classes.
- The Android Studio build in `app/build.gradle.kts`. Google's downloads can't be reached from the computer that wrote this.
- The camera, 3D drawing, video, sound, PDF, thumbnails of videos, the notification, and Android's page for file access.
- RAR with a real archive. Only a damaged one was tried.
- An unchanged Companion on Windows. The pairing tests used it on Linux, with a small change that makes it keep its keys there.
- Speed.

## In progress

Nothing.

## Next up

Unit 07. To check by hand, best on Android 8 and on 14 or later:

1. Install, open, allow access to files, and open Internal storage and Photos.
2. Copy, move, replace, cancel and delete in a test folder.
3. Pair with Companion by QR code. Copy 1 GB each way and compare the checksum in **Info**.
4. Turn the screen off during a copy.
5. Open one file of each kind that the viewers know.
6. Remove the phone in Companion, and see that the app says so.

## Open questions

1. Does the maintainer want Android in the main repository? Its rules ask for a separate decision on a new platform.
2. Which key signs releases, and who keeps it?
3. How is it published? Google Play allows access to all files only after a review.
4. The version is 0.1.81 now. Should it follow the builds of the other two apps?

## Architecture decisions

- **Kotlin and not the Swift code or one shared framework.** The iPhone app is SwiftUI on Apple's frameworks, so little of it runs elsewhere. Kotlin has every Android function at hand.
- **Views and no AndroidX or Compose.** The tools that build here can't get them, and an app that was built and tested is worth more. The lists and menus need nothing from them.
- **A second build in `nosdk/`.** It makes and tests the app without Google's tools.
- **`core` without Android.** The dangerous part, the file engine, is tested on any computer against real servers.
- **Java libraries for the servers and not `RustSMB/`.** They need no native build for each kind of processor.
- **All-files access.** A file manager that sees only picked folders can't show two whole trees. Folders from Android's picker come with unit 12.
- **`targetSdk` 34.** It is the newest version that the tests run on.

## Session notes

- 26 December 2026, version 0.1.82: 0.1.81 crashed on a phone with `NoSuchMethodError: LambdaMetafactory.metafactory`. dx leaves lambdas as `invokedynamic`, and Android can't run that. There were 1,484 such calls, 70 of them in `core`. The build now rewrites all of them. Looking for more of the kind found two: `ByteBuffer.position` in the 3D viewer, missing on older phones, and `java.rmi` behind **Show shared folders**.
- 26 December 2026: units 01 to 06. A program that reads real files found two faults of the first draft before any phone did: Companion's revision holds the path, so a replacement needs its own request, and a wrong 7z password can look like damage.
