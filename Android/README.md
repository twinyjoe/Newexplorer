# NewExplorer for Android

A file manager with two panes for Android 8 and later. It copies and moves files between the phone, NewExplorer Companion on a Windows PC, and SMB, SFTP and WebDAV servers. It opens archives, 3D models, toolpaths, drawings, Markdown and code.

This is an early version. It builds, and its automatic tests pass. Version 0.1.81 opened on a phone and crashed when it sorted a folder. Version 0.1.82 fixes that, and **has not run on a phone yet.** What is tested and what is missing is in [context/progress-tracker.md](context/progress-tracker.md).

## Build with Android Studio

Open this `Android` folder. Or, with the Android SDK installed:

```
./gradlew :app:assembleDebug :app:testDebugUnitTest :core:test
```

This build has not been run yet, because the computer that wrote the app can't reach Google's downloads.

## Build without the Android SDK

On Ubuntu 24.04 with JDK 21 and Gradle 8.14. This is the build that was used and tested:

```
sudo apt install aapt dalvik-exchange zipalign apksigner dexdump zip
cd nosdk
gradle :desugar:test :core:test :apk:engineTest :apk:test :apk:apk
```

The app is `nosdk/build/apk/apk/NewExplorer-Android-<version>-debug.apk`. The last step reads the finished APK, and stops if it needs something that Android 8 doesn't have. See [nosdk/api/README.md](nosdk/api/README.md). The tests also draw the screens as pictures into `nosdk/build/apk/screens`.

The SMB tests need `samba`, the disc image test needs `genisoimage`, and the pairing tests need Companion's own program: build `Companion/` and give its path in `NX_COMPANION`. Without these, those tests are skipped.

## Install

Copy the APK to the phone and open it. Android asks once whether that app may install others. An APK from another computer has another signature, so uninstall the old one first. That removes what is in **App files**, so copy it out before.

On the first start, tap **Allow access to your files** and switch it on for NewExplorer. Without it the app sees only its own folder.

## Connect a PC

1. Install NewExplorer Companion on the PC and open its **Home** page.
2. On the phone, tap **Add a PC or server**, then **Scan the code of your PC**.
3. Press **Approve** on the PC if both show the same six digits.

Phone and PC have to be in the same network.
