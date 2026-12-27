# Progress tracker

Last change: 27 December 2026.

## Current phase

Version 0.1.89 has the side menu, storage, clean up and the trash of [unit 22](specs/22-side-menu.md), the home page of [unit 21](specs/21-home-page.md) and the backgrounds of [unit 20](specs/20-backgrounds.md) on top of the glass look and motion of [unit 19](specs/19-glass-and-motion.md). It ran on Android 13 in a virtual computer, but not on a phone yet. Version 0.1.84 works on the maintainer's phone, which has Android 13, over Wi-Fi and the USB cable. They got 0.1.86 on 27 December 2026 and liked it, but didn't say how it runs.

## Current goal

0.1.89 on the real phone: is it smooth, and does the live glass stay on?

## Completed

- Branch `Android/new-explorel` from `1ed0ac046f007702933e9fdff9653caa3b70e577`, the tip of `dev/build81-app2` on 26 December 2026.
- Units 01 to 06 of the [build plan](specs/00-build-plan.md).
- Unit 07 in part: 0.1.82 was tried on a phone on 26 December 2026, and it works. The list below wasn't gone through.
- Unit 08, [the PC opens the phone](specs/08-pc-opens-the-phone.md). On 26 December 2026 the maintainer saw the phone's files on the PC. Not tried on Windows.
- Unit 09, [Companion on Linux](specs/09-companion-on-linux.md). It was installed on Linux Lite 7, which is based on Ubuntu 24.04.
- Unit 10, [the USB cable](specs/10-usb-cable.md). The maintainer used it on 26 December 2026. Its speed and a cable pulled out during a copy weren't tried there.
- Unit 19, [glass and motion](specs/19-glass-and-motion.md), version 0.1.86.
- Unit 20, [backgrounds](specs/20-backgrounds.md), version 0.1.87.
- Unit 21, [home page](specs/21-home-page.md), version 0.1.88.
- Unit 22, [side menu, storage, clean up and trash](specs/22-side-menu.md), version 0.1.89. **Delete** on this phone now goes to the trash.

### What was run

| Version 0.1.89 | Result |
| --- | --- |
| The finished APK on Android 13 (`nosdk/phone`) | Installed over 0.1.88. The menu in light and dark, over Aurora and Ribbons, plain, with text at 130 %, turned, and without access to files. It opened with its icon and with a finger. Storage, Clean up and its lists. No crash. |
| The trash there, on Android's own storage | A video of 260 MB and a ZIP went there at once and left Android's index. The ZIP was put back, with its date, and was in the index again. Duplicates were found and moved, and the oldest stayed. Emptying asked first. What is in the trash is no picture or video for Android, so galleries don't show it. |
| Work of the processor for one frame there, the graphics included | Opening the menu 10.0 s, opening a folder 11.1 s. One try each, and only the ratio means something. |
| `:core:test` and `:apk:engineTest`, 140 tests | Passed, 46 of them skipped for want of Companion. 15 are new, for the trash. |
| `:apk:test`, 81 tests | Passed, without real drawing, 6 skipped for want of Companion. 15 are new. |

| Version 0.1.88 | Result |
| --- | --- |
| The finished APK on Android 13 (`nosdk/phone`) | Installed over 0.1.87. The home page in light and dark, over Dunes and Ribbons, plain, turned, and without access to files. Recents, their menu and the viewer, categories, search with the keyboard, the menu of places, Browse, back home, two panes and tabs. A file copied from Recents could be pasted in a folder. No crash. |
| Work for one step of scrolling there, the graphics included | Home page 7.8 s, a folder 7.4 s. Only the ratio means something, because a processor plays the graphics chip there. |
| `:apk:test`, 66 tests | Passed, without real drawing, 6 skipped for want of Companion. |

| Version 0.1.87 | Result |
| --- | --- |
| The finished APK on Android 13 (`nosdk/phone`) | Installed over 0.1.86. All six backgrounds and a photo in light and dark, chosen in the app. A photo picked with Android's own list. A very bright and busy photo stays readable. Plain look, milky look and a turned phone. No crash. |
| The default against 0.1.86 there | The same to the pixel where the background shows. |
| Scrolling there with the default, against 0.1.86 | The same: middle frame 4.1 and 3.9 ms, on average 10.5 and 10.4. With a photo the test was too coarse to tell, because swipes arrive as taps there. The work for each frame is the same by design. |
| `:apk:test`, 56 tests | Passed, without real drawing, 6 skipped for want of Companion. |


| Version 0.1.86 | Result |
| --- | --- |
| The finished APK on Android 13 (`nosdk/phone`), 720 × 1650 at 320 dpi | Installed over 0.1.85 with its files and settings. Lists, folders, ticking, menus, settings, tabs, search with the keyboard, turned, light, dark, plain and milky look, photos with a finger, Markdown, copying a folder. No crash. |
| Work of the app for each frame while scrolling there, against 0.1.85, two runs each | Slowest frame 20 and 46 ms, before 100 and 105. On average 6 and 7 ms, before 9. The middle frame 4 and 5 ms, before 2 and 3: that is the glass. Only the ratio means something, a phone is much faster. |
| `:core:test`, `:apk:engineTest`, `:desugar:test` | Passed |
| `:apk:test`, 48 tests | Passed, without real drawing. See below. |

### What was run before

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

- The trash on a real memory card or USB drive, on a phone that is full to the last byte, and on Android 8 to 12. The tests use folders in place of drives.
- Looking for duplicates on a phone with tens of thousands of files: how long it takes.
- Versions 0.1.86 to 0.1.89 on a phone: how smooth it is there, what the glass costs the graphics chip, and whether `Pace` judges it right.
- The home page on a phone with tens of thousands of files: how long the first count takes there. The page shows without waiting for it.
- Previews of videos on the home page, a memory card as a place, and a real PC opened from it.
- `:apk:test` with real drawing, and so its pictures. It needs `nativeruntime-dist-compat`, and Maven Central sent no more of that file to this computer that day. The tests ran in Robolectric's older mode. The pictures came from Android 13 itself.
- How a file opens and closes over the list. In the virtual computer the first picture of the viewer takes longer than Android waits, so the screen is black in between. A phone has to show whether it is smooth there.
- Zooming a picture with two taps or two fingers, and video, sound, PDF and 3D in the new viewer.
- The live glass on Android 12, and the milky one on a real Android 8 to 11. The milky one was seen on 13.
- How long Android lets the PC reach a phone whose screen is off, and what the open connections cost in battery.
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
- **Glass without a library.** Blur and shaders are Android's own from 12 and 13 on. What moves is drawn by `ListView` and one view for each row, because that needs no layout while scrolling.
- **A trash of our own and not Android's.** Android 11 has one for media, but it deletes after 30 days by itself, takes no folders, and Android 8 to 10 have none.
- **No emptying by itself.** Nothing goes without a yes. The menu says how much the trash holds.
- **No PIN.** The iPhone app has one for PCs that aren't paired. Here only a paired PC gets in, with the key of its pairing.

## Session notes

- 26 December 2026, version 0.1.85 and package `+linux3`: over the cable the PC said **Not connected**, though the cable was up. **Open this phone on a PC** was off, and neither side said so. Now both do, and the phone offers once to turn it on. Looking for what can turn it off found one way besides the person: pairing again with the same PC made a new entry with it off. That keeps it now. An update, a restart and a new name never changed it. The log also showed the phone's app silent after 5 minutes with the cable in. With sharing off no service keeps the app running, so Android may stop it; the log can't prove that. The link comes back when the app is opened, and with sharing on Android starts the service again. A window left open during an update kept its old page; the update closes it now. The PC finds phones that are set to charge only.
- Words: Companion says "phone" where it said "iPhone", on every system, because an Android phone can use the Windows one over Wi-Fi too. Names in the code, addresses, saved settings and what the two sides send each other are unchanged. A connected phone goes by its own name, and an iPhone keeps its picture and its text.

- 26 December 2026, version 0.1.84: the USB cable. A browser on Linux Lite saved the package without its `.deb` ending, and `apt` refused it. The steps now make a copy with a fixed name first.
- 26 December 2026, Companion for Linux: the PC that this app is tried with runs Linux Lite, and Companion was only for Windows. The engine built on Linux before, but it lost its keys at each start, deleted for good and saw one drive. Now it has a package of its own, in `Linux/`. All 130 Android tests of `core` and `app` pass with the engine out of that package.
- 26 December 2026, version 0.1.83: the app said that the pairing code is on Home in Companion, but it is in Settings under Connections. Corrected. Also, the published Companion, 2.0.71, pairs without asking anyone and gives no grant, and 0.1.82 couldn't add it. Now it can. That Companion also doesn't say which version of a file it replaces or deletes, so the phone refuses both from it. A service that stops before its notification shows makes Android end the app, which a very short copy could do. Fixed for both services.
- 26 December 2026, version 0.1.82: 0.1.81 crashed on a phone with `NoSuchMethodError: LambdaMetafactory.metafactory`. dx leaves lambdas as `invokedynamic`, and Android can't run that. There were 1,484 such calls, 70 of them in `core`. The build now rewrites all of them. Looking for more of the kind found two: `ByteBuffer.position` in the 3D viewer, missing on older phones, and `java.rmi` behind **Show shared folders**.
- 26 December 2026: units 01 to 06. A program that reads real files found two faults of the first draft before any phone did: Companion's revision holds the path, so a replacement needs its own request, and a wrong 7z password can look like damage.
