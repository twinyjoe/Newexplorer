# Unit 20: backgrounds

## Goal

The maintainer asked on 27 December 2026 for an option to change the background of the app or to keep the default, to make the glass more attractive.

## What there is

- **Settings > Background** opens a list at the foot of the screen. The app stays bright above it and shows each choice at once.
- **Default**, the landscape of [unit 19](19-glass-and-motion.md). It stays until someone picks another one, and its pixels are the same as before.
- Six more that the app draws itself, in a light and a dark version: Bloom, Lagoon, Dunes, Aurora, Ribbons and Petals. They are made up for this app. No picture is in the APK, so they are sharp at every size.
- **Choose a photo** takes one from the phone's own list of photos, which needs no permission. The app keeps a copy of its own with a shorter side of 1200 pixels, so it stays when the photo is moved or deleted.

## How it works

- `Background.kt` has the list, the drawing (`Art`) and the copy of the photo (`OwnPhoto`). `Backgrounds.kt` is the list to choose from. The choice is saved by name, and a name that this version doesn't know counts as the default.
- `Glass.ground` makes two pictures of a background for the size of the window, a sharp and a blurred one, and keeps them. Everything after that is as for the default, so **a background costs nothing while something moves.**
- Choosing one makes both pictures on another thread. Then the old look fades into the new one.

## Reading on it

A photo can be anything, so `Tone.kt` looks after the words:

- Panes over a chosen background are clearer (`pane_clear`), to show more of it. In return its blurred picture is made lighter in the light look, or darker in the dark one, where words would have less than 4.6 to 1 on it. Only those places, and only as far as needed. Dialogs do the same with the picture behind them.
- What stands directly on the background, the app's name and Android's clock and buttons, is black or white, whichever suits the place. When neither does, a veil lies under it.
- In the dark look a photo is dimmed by 30 %.

`BackgroundTest` goes through 5,832 colors in both looks.

## With other settings

- **Plain look without glass** has no background. Settings says so, and the choice comes back with the glass.
- Phones without live glass get the background too. Only their bars stay milky.
- A photo that can't be read is refused with a reason, and the one before stays. If the copy is lost, the default is shown.
