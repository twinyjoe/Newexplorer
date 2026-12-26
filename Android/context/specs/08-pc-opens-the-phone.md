# 08 The PC opens the phone

## Goal

Someone who paired the phone with NewExplorer Companion can open the phone's files and photos in Companion's window on the PC,
over Wi-Fi, as with an iPhone. Companion stays as it is.

## How it works

- The phone calls the PC. It leaves a few HTTPS connections there (`POST /_nx/v1/phone-tunnel`), only to the certificate that
  was saved when the PC was added. The PC sends `G` on one of them, the phone answers `K`, and then one plain HTTP request of
  the PC and its answer go through it. Nothing on the phone listens on the network.
- The PC proves itself with the key of the pairing (`X-NX-Pin`). There is no PIN on Android: a PC without the key gets nothing.
- `core/PhoneServer` answers the requests that `App/USBBridge.swift` answers on an iPhone. `core/PhoneLink` keeps the
  connections. `app/PcAccess` turns them on and off and keeps Android from ending them.

## Rules

- Off for each PC until the person turns it on, and it says what the PC can do then.
- A PC gets the photos, the files, or both, as the person chose. Only the phone's own places are shared, never saved servers.
- Off, Forget, and a removal on the PC end a running copy too. What was half-copied goes.
- A path never leaves its place. Hidden `.NX-` items are neither shown nor taken.
- A file from the PC goes through `Transfer`: hidden copy, digest, then its name. An existing file is only replaced, and an
  item is only deleted, with the version the PC showed when the person agreed. Companion before Build 74 doesn't send one, so
  it can add files but not replace or delete.
- The phone only names features it has: `photo-preview`. So Companion sends each file whole (no `upload-v2`), and doesn't
  switch between cable and Wi-Fi (no `resumable-switch`).

## Not in this unit

The USB cable, uploads in pieces, the transfer tests, WebDAV on the phone, and progress of a PC's copy on the phone.

## Done when

- The tests of `PhoneTest` pass against the published Companion 2.0.71 and against the one of this branch: roots, lists,
  search, photos, previews, saving to the PC, sending, replacing, renaming, deleting, a changed file, a wrong key, turning off.
- The screens were looked at, and the finished APK passes `checkApk`.
- On a phone and a Windows PC: not possible here. It is the first thing to try.
