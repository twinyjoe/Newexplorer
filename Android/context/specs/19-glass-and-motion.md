# Unit 19: glass and motion

## Goal

The maintainer asked on 26 December 2026 for a liquid glass theme, and for folders, scrolling and all motion to be as smooth as in the Claude app. That app is the measure for the motion only. The look follows the iPhone app (`App/Seaglass.swift`): a landscape, frosted panes on it, floating bars.

## What made it rough before

| Cause | Now |
| --- | --- |
| Each row that came in made its icon from lines, worked out the pattern of its date twice, and asked for a layout | `RowView` draws icon, words and picture itself. Icons and the pattern are made once. |
| Opening a folder emptied the list or left the old rows under the new name, then swapped | The old list stays until the new one is ready. Then both move. |
| Going back started at the top | Each place keeps its row, also over a new look of the screen |
| Sorting and filtering ran on the main thread | With the reading of the folder, or in a `Job` from 400 files on |
| Every small change filled the list and the address again | Only what changed is touched |
| A photo was read at full size before it showed | At the size of the screen, with its neighbours ready. Full size when someone zooms in. |

## Glass

- `Glass.kt` has all of it. Three kinds, each as cheap as it can be:
  1. **Panes** lie still on the landscape, which is drawn and blurred once in a small picture.
  2. **Floating bars** show what passes under them, blurred by the graphics chip and only in the area of the bar, at half size. From Android 13 on a shader bends the edge and splits its colors a little.
  3. **Dialogs** blur one small picture of the screen, once.
- `Stage` records what is under the bars. While a list scrolls, the bars look again without being drawn again.
- Android 8 to 11 have no live blur. There the bars are milky.
- `Pace` watches the graphics chip. When a third of the last 180 frames took longer than there was time, the app takes the milky bars for good. Turning **Plain look without glass** on and off tries the live ones again.
- **Plain look without glass** in Settings gives plain grounds, for people who read better on them. The iPhone app takes that from the phone's own setting, which Android doesn't have.
- `Pace` also asks for the screen's fastest mode at the same size.

## Motion

- `Motion.kt` has the springs, close to the iPhone app's `Motion`. Nothing else in the app decides a speed, apart from the window animations in `res/anim`, which Android runs itself.
- A folder comes from the side where it lies: into one from the right, back from the left. A file opens the same way.
- A picture follows the finger to the next one. Letting go keeps the finger's speed.
- Rows glide when others come or go. Ticks, buttons, bars and tabs move too.
- With animations turned off in Android, everything is at its place at once.

## Not changed

What each button does, the order of the parts, and every file operation. Two small exceptions: **Paste here** makes room for **Delete** while something is ticked and nothing was copied, and menus lie at the foot of the screen.

## Checked

See the tables in [progress-tracker.md](../progress-tracker.md).
