# NewExplorer for Android

## Overview

NewExplorer is a file manager with two panes for iPhone, with a companion app for Windows. This is its Android version, for people who want the same way of working on an Android phone: two folders on one screen, safe copies between phone, PC and servers, and viewers for technical files.

## Goals

1. Copy and move between any two places without ever losing the only copy of a file.
2. Pair with the same NewExplorer Companion that the iPhone app uses, with no change to Companion.
3. Look and read like the iPhone app, so a person who knows one finds their way in the other.
4. Run on Android 8 and later.

## Core user flow

1. The person opens the app and allows access to the phone's files.
2. They choose a place in each pane: a folder of the phone, a PC or a server.
3. They tick files in one pane and press **Send**, or **Copy** and then **Paste here** in the other.
4. If a name is already there, the app shows both files and asks: replace, keep both or skip.
5. The bar at the bottom shows progress and can pause or cancel. A notification keeps the copy going in the background.

## Features

### Files
- Two panes, or one at a time with tabs. Side by side when the phone is turned.
- Copy, cut, paste, send, rename, rename many, new folder, delete.
- Search with subfolders, seven ways to sort, hidden files.
- A trash for files of this phone, and what fills the phone and can go.
- Duplicate files, folder comparison, checksum, size of a folder.
- Compress to ZIP, extract, share, open with another app.

### Places
- Internal storage, memory cards and USB drives, photos by album, the app's own folder.
- NewExplorer Companion over Wi-Fi, SMB, SFTP, WebDAV.
- ZIP, 7z, RAR (up to version 4), TAR, TGZ, BZ2, XZ and ISO as folders, with passwords for ZIP and 7z.

### Viewers
- Pictures, video, sound, PDF.
- Text and code with find and edit, Markdown.
- STL, OBJ and 3MF models, G-code toolpaths with layers, DXF drawings with layers.

## Scope

### In scope
- What the list above names, and the units in [specs/00-build-plan.md](specs/00-build-plan.md).

### Out of scope
- Any change to the iPhone app, Companion or their protocol.
- Accounts, advertising, analytics, and any server of our own.
- Publishing in an app store. That is the maintainer's decision.

## Success criteria

1. `gradle :core:test :apk:test` passes with no failure.
2. A copy that is cancelled, or whose app is ended halfway, leaves the source and the old version of the target whole.
3. A move deletes the source only after the copy was compared with it.
4. The phone pairs with an unchanged Companion, and Companion can remove it again.
5. A file that changed since the question about it is never replaced.
6. The APK installs and opens on a phone with Android 8 and on one with Android 14.
7. A 1 GB file reaches the PC with the same SHA-256.
