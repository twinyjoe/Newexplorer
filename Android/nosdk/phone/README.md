# A phone without a phone

Android 13 at 720 × 1650 and 320 dpi, for a computer that can't reach Google's downloads and has no `/dev/kvm`. The app runs on Android's own runtime there and is drawn by Android's own code, with blur and shaders.

It needs `docker`, `qemu-system-x86_64` and `adb`. Android comes from the image `redroid/redroid:13.0.0_64only-latest` on Docker Hub.

```
./run.sh /tmp/phone &
adb connect 127.0.0.1:5555
```

It starts in about two minutes. Then give it more patience, because everything is worked out by the processor. Without this, Android ends the app for being slow:

```
adb root && adb connect 127.0.0.1:5555
adb shell 'setprop ro.hw_timeout_multiplier 60; stop; start'
```

Install and allow access to files:

```
adb install -r --no-incremental ../build/apk/apk/NewExplorer-Android-<version>-debug.apk
adb shell appops set com.newexplorer.android MANAGE_EXTERNAL_STORAGE allow
```

`drive.py` does steps, waits until the screen is still, and takes pictures into `/tmp`:

```
python3 drive.py start tap:300:450 shot:1 key:4
```

One picture takes a second or more. `adb shell settings put global animator_duration_scale 0` makes the steps quicker.

**What it can't show:** how smooth the app is on a phone, the graphics chip's share of a frame, the camera, the USB cable, and how a maker changed Android. What the app itself does for a frame can be compared between two versions: `adb shell dumpsys gfxinfo com.newexplorer.android framestats`, from `HandleInputStart` to `SyncQueued`.

It is about a hundred times slower than a phone. A quick swipe arrives as a tap there and a slow one as a long press, and a screen that is still black may only be late.
