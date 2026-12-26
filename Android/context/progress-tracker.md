# Progress tracker

Last change: 26 December 2026.

## Current phase

Version 0.1.83 works on the maintainer's phone with Companion on Linux Lite: the PC shows the phone's files over Wi-Fi. The USB cable works too, tried with 0.1.84 on 26 December 2026. Version 0.1.85 says what is missing when the cable works and the PC shows no files, and Companion says "phone" for every phone. It hasn't run on a phone yet.

## Current goal

0.1.85 and package `2.0.80+linux3` on the real devices. Then resuming copies that were cut off.

## Completed

- Branch `Android/new-explorel` from `1ed0ac046f007702933e9fdff9653caa3b70e577`, the tip of `dev/build81-app2` on 26 December 2026.
- Units 01 to 06 of the [build plan](specs/00-build-plan.md).
- Unit 07 in part: 0.1.82 was tried on a phone on 26 December 2026, and it works. The list below wasn't gone through.
- Unit 08, [the PC opens the phone](specs/08-pc-opens-the-phone.md). On 26 December 2026 the maintainer saw the phone's files on the PC. Not tried on Windows.
- Unit 09, [Companion on Linux](specs/09-companion-on-linux.md). It was installed on Linux Lite 7, which is based on Ubuntu 24.04.
- Unit 10, [the USB cable](specs/10-usb-cable.md). The maintainer used it on 26 December 2026. Its speed and a cable pulled out during a copy weren't tried there.

### What was run

| Check | Result |
| --- | --- |
| The USB cable, simulated and on the USB system of a virtual PC | Passed. See unit 10 |
| `gradle :core:test`, 125 tests | Passed. Real Samba, an SFTP server, a program built from `Companion/`, damaged and locked archives, copies cut off at three points |
| Companion's package for Linux, in Ubuntu 22.04, 24.04 and 26.04 | Passed: installs, starts, shows its window. Trash, drives, opening files, start at sign-in, stop and update were tried on 24.04. |
| The PC opens the phone, with Companion 2.0.80 of this branch and the published 2.0.71, both built for Linux | Passed. Companion's own window requests listed, searched, previewed, saved to the PC, sent, renamed and deleted. A changed file, a wrong key, a broken connection and turning it off were refused as they should be |
| `gradle :apk:test`, 34 tests | Passed. The real screens on Android 14's framework, on a computer |
| `gradle :apk:engineTest`, the same 125 | Passed, with the rewritten classes of the APK and without the parts of Java that Android lacks |
| `gradle :desugar:test`, 4 tests | Passed. Each kind of lambda gives the same answer before and after |
| All 1,464 rewritten lambdas and their classes | Loaded and verified by Java |
| `gradle :apk:apk` | Built and signed with a debug key. 8 MB |
| The finished APK | No `invoke-custom` left. All 6,211 classes, methods and fields it needs of Android are in Android 8 or behind a check. Android 14's own reader accepts the file. The check refuses 0.1.81 |
| Patterns for Markdown and DXF | Accepted by ICU, the engine that Android uses |
| Calls newer than Android 8 | Compared with the list of Android's public classes. All are behind a check |
| 3D shaders | Compiled by the reference compiler. Never drawn |

### What was not run

- Version 0.1.85 on a phone or an emulator. Also not: how long Android lets the PC reach a phone whose screen is off, and what the open connections cost in battery. Android's runtime can't be had here: Ubuntu has its library but not its Java classes.
- The Android Studio build in `app/build.gradle.kts`. Google's downloads can't be reached from the computer that wrote this.
- The camera, 3D drawing, video, sound, PDF, thumbnails of videos, the notification, and Android's page for file access.
- RAR with a real archive. Only a damaged one was tried.
- Companion on Windows.
- Speed.

## In progress

Nothing.

## Next up

The cable: turn the phone's Wi-Fi off and copy a large file each way. Pull the cable out during a copy, and plug it in again.

Then unit 07. To check by hand, best on Android 8 and on 14 or later:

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
4. The version is 0.1.85 now. Should it follow the builds of the other two apps?

## Architecture decisions

- **Kotlin and not the Swift code or one shared framework.** The iPhone app is SwiftUI on Apple's frameworks, so little of it runs elsewhere. Kotlin has every Android function at hand.
- **Views and no AndroidX or Compose.** The tools that build here can't get them, and an app that was built and tested is worth more. The lists and menus need nothing from them.
- **A second build in `nosdk/`.** It makes and tests the app without Google's tools.
- **`core` without Android.** The dangerous part, the file engine, is tested on any computer against real servers.
- **Java libraries for the servers and not `RustSMB/`.** They need no native build for each kind of processor.
- **All-files access.** A file manager that sees only picked folders can't show two whole trees. Folders from Android's picker come with unit 12.
- **`targetSdk` 34.** It is the newest version that the tests run on.

- **The PC gets a phone only when it is turned on for that PC.** The iPhone app starts the link to a trusted PC by itself. Phones that were paired with 0.1.82 agreed only to the other direction, so here someone has to say yes.
- **Accessory mode for the cable.** Unit 10 compares it with USB tethering and adb.
- **No PIN.** The iPhone app has one for PCs that aren't paired. Here only a paired PC gets in, with the key of its pairing.

## Session notes

- 26 December 2026, version 0.1.85 and package `+linux3`: over the cable the PC said **Not connected**, though the cable was up. **Open this phone on a PC** was off, and neither side said so. Now both do, and the phone offers once to turn it on. Looking for what can turn it off found one way besides the person: pairing again with the same PC made a new entry with it off. That keeps it now. An update, a restart and a new name never changed it. The log also showed the phone's app silent after 5 minutes with the cable in. With sharing off no service keeps the app running, so Android may stop it; the log can't prove that. The link comes back when the app is opened, and with sharing on Android starts the service again. A window left open during an update kept its old page; the update closes it now. The PC finds phones that are set to charge only.
- Words: Companion says "phone" where it said "iPhone", on every system, because an Android phone can use the Windows one over Wi-Fi too. Names in the code, addresses, saved settings and what the two sides send each other are unchanged. A connected phone goes by its own name, and an iPhone keeps its picture and its text.

- 26 December 2026, version 0.1.84: the USB cable. A browser on Linux Lite saved the package without its `.deb` ending, and `apt` refused it. The steps now make a copy with a fixed name first.
- 26 December 2026, Companion for Linux: the PC that this app is tried with runs Linux Lite, and Companion was only for Windows. The engine built on Linux before, but it lost its keys at each start, deleted for good and saw one drive. Now it has a package of its own, in `Linux/`. All 130 Android tests of `core` and `app` pass with the engine out of that package.
- 26 December 2026, version 0.1.83: the app said that the pairing code is on Home in Companion, but it is in Settings under Connections. Corrected. Also, the published Companion, 2.0.71, pairs without asking anyone and gives no grant, and 0.1.82 couldn't add it. Now it can. That Companion also doesn't say which version of a file it replaces or deletes, so the phone refuses both from it. A service that stops before its notification shows makes Android end the app, which a very short copy could do. Fixed for both services.
- 26 December 2026, version 0.1.82: 0.1.81 crashed on a phone with `NoSuchMethodError: LambdaMetafactory.metafactory`. dx leaves lambdas as `invokedynamic`, and Android can't run that. There were 1,484 such calls, 70 of them in `core`. The build now rewrites all of them. Looking for more of the kind found two: `ByteBuffer.position` in the 3D viewer, missing on older phones, and `java.rmi` behind **Show shared folders**.
- 26 December 2026: units 01 to 06. A program that reads real files found two faults of the first draft before any phone did: Companion's revision holds the path, so a replacement needs its own request, and a wrong 7z password can look like damage.
