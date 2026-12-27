# Unit 22: side menu, storage, clean up and trash

## Goal

The maintainer asked on 27 December 2026 that the menu icon on the home page opens a menu like the one of their phone's file manager and not the places, with a picture of it "as reference, don't copy paste", and was glad of more ideas for it. The drawing, icons and words are this app's own.

## The menu

It is behind the menu icon of the [home page](21-home-page.md), so only with one pane. It is a sheet of glass that comes in from the side over the dimmed page.

| Line | What it says | What it opens |
| --- | --- | --- |
| Storage | What is free, and a bar of what fills the phone | A page with the size of each kind. Each opens its files, and the rest opens Android's own page |
| Clean up | How much there is to look through | A page with duplicates, large files, old downloads and installers |
| Trash | How many items and how much | What was deleted, to put back or to delete for good |
| PCs and servers | The PC on the cable, or the one that can open this phone, or what is saved | Connections, as the button at the top |
| Background, Settings | The background in use | The same as before |
| Help | | Five short answers, and details of this phone to copy for a report |

- Without access to files, one line asks for it, and Storage and Clean up are away.
- **Back**, a tap beside it and a swipe close it. A finger pulls it out from the home page too, unless it starts where Android's own swipe back does, or on Recents while those can still go that way themselves.
- The places are not in it. All of them are on the home page, and a pane with a folder has them at its top left as before. With two panes nothing changed but one more line, **Trash**, at the end of the places, because a deleted file has to be found there too.

### How it moves

`SideMenu.kt`. The glass is one small blurred picture of the screen, as for a dialog. It stays in its place while the sheet goes over it, so a step of the way is two rectangles and no layout. What a line opens comes when the menu is gone, so two motions never share the screen.

## Trash

**This changes what Delete does.** Until 0.1.88 it deleted at once and for good. Now files of this phone go to the trash, and the question offers **Delete for good** as well.

| | |
| --- | --- |
| Where | `.NX-trash` at the top of the drive that the file is on, and in App files for those. Names with `.NX-` are hidden everywhere in the app, are never copied, and no PC gets them |
| How | A new name on the same drive (`Trash.kt`). Nothing is copied, so it takes no time, needs no space and can't be cut off halfway |
| How long | Until someone empties it. The app never does that by itself, because nothing goes without a yes |
| Put back | To the folder it was in, which is made again if it is gone. It never replaces anything: beside a newer one it gets another name. It goes through `Transfer`, like every move |
| The note | `.NX-trash/<id>.json` says where it was and when it was deleted. It is on the disk before the item moves. An item whose note is lost is still shown, and goes back to the top of its drive |
| A full phone | The trash works without free space, apart from the small note. If that can't be written, the file stays where it was, and the app says to delete it for good instead. A copy that finds no room says how much the trash holds |

What doesn't go there, and the app says so: files of a PC or a server, what a PC deletes on this phone, and a file that is replaced.

Limits: another app that removes hidden folders empties it. Items of a memory card are only there while the card is in. Removing the app leaves the trash on the storage, and a new installation finds it again, but App files go with the app.

## Clean up

- **Duplicates** on the whole phone, by content (`Tools.duplicates`). Hidden folders, `Android/data` and `Android/obb` are left out, because an app may need its copy. **Keep the oldest** ticks the others. At least one copy of each always stays, and both are checked again before one goes.
- **Large files** from 100 MB on, **Old downloads** that didn't change for three months, and **Installers**. They come from Android's index in the same pass as the sizes of the home page, so they cost nothing more.
- Nothing is ticked beforehand. What is deleted goes to the trash.

## Left out

- **How much was saved**, as on the reference: a number about the past that helps nobody decide.
- **Privacy policy and terms**: the app has none.
- **Feedback**: there is no address it could go to. **Copy details for a report** is what can be done.
- **Apps, cache, junk files**: Android doesn't let another app clear them, and an app that promises it would mislead.
- **Emptying the trash after 30 days**: see above.
