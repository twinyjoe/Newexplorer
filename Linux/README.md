# NewExplorer Companion on Linux

The same Companion as on Windows: the engine (`Companion/`) and its window (`Windows/Desktop/`, Tauri 2 on WebKitGTK). It is one `.deb` for 64-bit PCs, made for Linux Lite 6, 7 and 8. Those are based on Ubuntu 22.04, 24.04 and 26.04, so it installs there too.

## Install

```
sudo apt install ./newexplorer-companion_2.0.80+linux3_amd64.deb
```

A browser may save the file without `.deb`, and then `apt` refuses it. Give it that ending first.

It is then in the menu as **NewExplorer Companion**. Closing the window leaves the engine running, so the phone can still connect. To end it, right-click the menu entry and pick **Stop the Companion**, or run `newexplorer-companion --quit`. There is no tray icon.

If the firewall is on, let the phone in once:

```
sudo ufw allow "NewExplorer Companion"
```

## The USB cable of an Android phone

Plug the phone in, unlock it, and press **Switch to USB** on Home. The phone asks whether NewExplorer may open: agree there. Home then says **Connected · USB**. **Switch to Wi-Fi** ends it, and the phone shows its files to the PC's own file manager again. How it works is in `Android/context/specs/10-usb-cable.md`.

If the files don't show, Home says why and what to press. The usual reason is that **Open this phone on a PC** is off on the phone, under **Connections**. Each step is also a line in the log:

```
grep -i "usb cable" ~/.config/newexplorer/companion.log | tail -15
```

 The package brings a rule for udev, so that the person at the PC may use the cable.

## Remove

`sudo apt remove newexplorer-companion` takes it off. Settings and the keys of paired phones stay in `~/.config/newexplorer`.

## Build

On any PC with Docker and Rust, from the root of the repository:

```
docker build -t nxbuild Linux
docker run --rm -v "$PWD":/src -v "$HOME/.cargo":/root/.cargo -v "$HOME/.rustup":/root/.rustup -v "$PWD/output-companion":/target -e CARGO_TARGET_DIR=/target nxbuild bash -c '
  export PATH=/root/.cargo/bin:$PATH
  (cd /src/Companion && cargo build --release --locked) &&
  (cd /src/Windows/Desktop && cargo build --release --locked) &&
  /src/Linux/package.sh /target/release /target/package'
```

Raise `Linux/revision` for a new package of the same Companion version.

## What differs from Windows

| | On Linux |
| --- | --- |
| Delete | Goes to the trash of the desktop, through `gio`. A drive without one says so, and nothing is deleted unless it was asked for with Shift. |
| Drives | The computer, and what is mounted under `/media`, `/run/media` and `/mnt`. |
| Open, show in folder | `xdg-open`, and the desktop's own file manager. |
| Keys of paired phones | In a file that only the user can read. Windows encrypts them with the user's account. |
| Start at sign-in | `~/.config/autostart`. |
| Window | Solid instead of see-through. |

Missing for now: the tray icon, small pictures and previews of the PC's own photos and PDFs, text search in pictures, STEP and OpenSCAD files, opening `.iso` files as a drive, updates sent from the phone, and the PC's battery and time zone in reports. An iPhone on a cable needs `usbmuxd`, which wasn't tried.
