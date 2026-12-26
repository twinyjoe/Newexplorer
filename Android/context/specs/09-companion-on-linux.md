# Unit 09: Companion on Linux

## Goal

Someone whose PC runs Linux Lite installs one file and pairs the phone with it, as on Windows.

## What was done

- `Companion/src/linux.rs` holds all that is Linux only: trash, drives, opening files, starting at sign-in, stopping, and moving a file into place without ever replacing one.
- The engine keeps its keys on Linux now. Before, a phone had to pair again after each start.
- The window of `Windows/Desktop` builds on Linux too.
- `Linux/` makes the `.deb` and says how. What is missing is listed there.

Windows code paths are behind `cfg` and unchanged. The page is the same file, and only the words Windows and its apps are swapped when the engine runs on Linux.

## Check

- [x] Companion's own tests pass on Linux, and its Windows code compiles.
- [x] The package installs on Ubuntu 22.04, 24.04 and 26.04, starts, and shows its window.
- [x] The Android tests of pairing, transfers and PC access pass with the engine out of the package, with nothing changed for the test.
- [x] Copy, move, replace, delete to the trash, ZIP and rename on an ext4 and an NTFS drive.
- [x] An update ends the running engine, and removing the package keeps the settings.
- [ ] On a real PC with Linux Lite and a real phone.
