# Unit 21: home page

## Goal

The maintainer asked on 27 December 2026 for a more attractive app, with a picture of their phone's file manager as a reference, and said: "This design will be effective only when the app have one tab". The picture is a guide to what is on the page. The drawing, icons and names are this app's own.

## When it shows

- In the view with tabs A and B, where one pane fills the screen, a pane that has nothing open shows the home page. Each tab has its own.
- With two panes, both keep the short list of places from before. The page wouldn't fit there.
- **Show two panes** and **Show tabs** at the top switch between them, as before. The first start still has two panes.

## What is on it

| Part | What it does |
| --- | --- |
| Search your files | Opens All files with the keyboard ready. It looks at names in every folder of the phone |
| Menu button in it | The [menu](22-side-menu.md). In 0.1.88 it opened the places |
| Recents | The 12 newest files, with a picture, or an icon where there is none. A tap opens one, and a swipe there goes on to the next. The dots or a long press have the menu of the file, with **Show in its folder** |
| See all | All files, the newest first |
| Categories | Downloads opens the folder. Images, Videos, Audio, Documents and Archives list what is on the phone, wherever it lies. Each card says how much that is |
| Places | Internal storage with its free space, cards and drives, Photos, App files, the saved PCs and servers, Add a PC or server |
| The two floating buttons | Browse the phone's folders, and scan the code of a PC |

**Back**, or the arrow up from the top folder, leads home again.

## What was left out

Only what works is on the page. From the picture these are missing:

- **Apps.** Android keeps the installed apps from a file manager without a permission of its own, and this app can do nothing with them.
- **Starred.** The app has no stars yet.
- **Safe folder.** It needs a lock and encrypted files. A folder that only looks safe would be worse than none.

## How it works

- `Library.kt` asks Android's index of files (`MediaStore.Files`), in one pass and on another thread. That is one question for the sizes, the newest files and the total. Nothing walks through folders.
- The page opens at once with what it knew last, and the numbers follow. `ContentObserver` tells of new and deleted files, and several changes together are one count.
- Hidden files, and the app's own unfinished copies, don't count.
- `Library` is a `Backend` for reading, like Photos. So its lists have the search, sorting, selecting, copying and sending of every other list, and can't be pasted into.
- `HomePage.kt` is the page, in the same stage as the lists. So the bars bend it like a list, and going into a folder and back is the same motion.
- A preview is made once at the size of its card, on the threads for previews.

## Other cases

- Without access to files: one card that asks for it, App files and the PCs. The rest appears after Android's answer.
- An empty phone has no Recents, and its cards say "Nothing yet".
- Plain and milky look, light and dark, every background, large text, a turned phone with more cards side by side.
- Android decides what is in its index. A folder with a `.nomedia` file may be missing in Images and Videos, and shows with **Browse**.
