# Unit 10: the USB cable

## Goal

Someone who doesn't want to depend on the Wi-Fi plugs the phone into the PC, presses **Switch to USB** in Companion and copies over the cable, both ways, with the pairing they have.

## The way

An iPhone is reached through Apple's USB service, which Android doesn't have. These were compared:

| Way | What someone has to do | Why not, or why |
| --- | --- | --- |
| Android's accessory mode (AOA) | Press a button on the PC and agree on the phone | **Chosen.** No developer options, no phone setting, nothing to install on the PC but a rule for the device. Any connection can go through it. |
| USB tethering | Turn it on in the phone's settings after each plugging in | Linux then sends the PC's own internet traffic through the phone, so it can use up mobile data. |
| Port forwarding with adb | Turn on developer options and USB debugging, install adb, agree on the phone | Too much for most people, and debugging left on opens the phone to any PC they agree to. |

## How it works

1. `Companion/src/cable_usb.rs` finds the phone through Linux's own USB files. Once **Switch to USB** is pressed, it asks the phone for accessory mode. It remembers the phone and asks again whenever it is plugged in, until **Switch to Wi-Fi** is pressed.
2. Android asks the person, and gives the app one stream each way (`UsbCable.kt`).
3. `CableLink.kt` and `Companion/src/cable.rs` carry many connections over it. The phone opens them all. Each ends at Companion's HTTPS server on the PC's own loopback.
4. `Cable` picks the way for each new connection to a PC: the cable while the PC with that certificate is on it, else the network.

## Rules

- The cable replaces only the network. Certificate, pairing, grant, Disconnect and Revoke count as over Wi-Fi. Plain HTTP doesn't get through.
- What the PC says about itself on the cable only picks the way. A wrong one fails at the certificate.
- Pulling the cable out ends its connections. A copy then fails or goes on over Wi-Fi as after any lost connection. A move deletes the source only after the copy was checked.
- Each side may have 1 MB on its way for each connection, so a slow reader never fills the memory.
- No packet is a multiple of 64 bytes, because some phones take one for unfinished.
- When the PC says nothing for 15 seconds, the phone goes back to the network, and takes the cable again once the PC speaks.
- An app or a PC program that was started again takes up the same cable: a new session number, and what is left of the old one is dropped.

- The phone's HELLO also says how its files stand: `share` is `on`, `off`, `unpaired` or `refused`, and it is sent again when that changes. While none of the phone's connections is there, Home shows what that means and what to press. Without the word (0.1.84) the note is a general one after 5 seconds. Both sides leave out what they don't know, so each version works with the one before.
- Over the cable the phone offers once for each PC to turn on **Open this phone on a PC**. It never turns it on by itself.

iPhones, Wi-Fi and the Companion for Windows work as before. The Companion for Windows can't use an Android phone's cable yet.

## Check

- [x] Every test of the PC opening the phone, once more over a simulated cable with no network: browse, search, photos, save, send, replace, rename, delete, wrong key, Disconnect, Revoke.
- [x] The phone's own copies to and from the PC over it, with checksums.
- [x] Pulled out in the middle of saving, sending and moving 60 MB: no source lost, nothing half under a real name. A save goes on over Wi-Fi, or waits and goes on where it was when the cable is back. A send ends with a message and has to be started again.
- [x] Plugged in again, the app ended and started, Companion ended and started.
- [x] The Linux package on Ubuntu 24.04 in a virtual PC, with a pretend phone on the kernel's own USB system (USB/IP): found, asked, back as an accessory, copies both ways, unplugged, plugged in, switched back.
- [x] The app's screens say which way is used.
- [x] A real phone and a real cable, on 26 December 2026: the maintainer's phone on Linux Lite with 0.1.84 and `+linux2`. The cable came up at once. The PC showed no files until sharing was turned on in the phone.
- [ ] Speed with a real phone, and pulling a real cable out during a copy.
