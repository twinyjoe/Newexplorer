# UI context

## Theme

The iPhone app's look, from `App/Seaglass.swift`: light ground, white panes, blue for what can be tapped. It has a light and a dark version and follows the phone unless the person chooses in Settings.

## Colors

The values are in `app/src/main/res/values/colors.xml` and `values-night/colors.xml`. No other file has a color, apart from the paper of a PDF page and the 3D shaders.

| Role | Token | Light | Dark |
| --- | --- | --- | --- |
| Page ground, status bar | `canvas` | `#EDF2FA` | `#1A1A1A` |
| Pane, dialog, viewer | `panel` | `#FFFFFF` | `#262626` |
| Head and foot of a pane, progress bar | `bar` | `#F6F9FD` | `#202226` |
| Main text | `words` | `#111418` | `#F2F3F5` |
| Second line, unchosen icons | `quiet` | `#5F6672` | `#A6ADB8` |
| What can be tapped, chosen | `accent` | `#0065DC` | `#5CA1FF` |
| Text on accent | `on_accent` | `#FFFFFF` | `#0F0F0F` |
| Touched or ticked row | `pressed` | accent at 12 % | accent at 20 % |
| Lines | `hairline` | black at 10 % | white at 15 % |
| Delete, replace, errors | `danger` | `#CC0017` | `#FF8A8A` |
| Folders | `folder` | `#0A84C6` | `#58B6EA` |

There is no color for success. It is said in words.

## Typography

- The phone's own font. Its medium weight marks a title or the open folder.
- 18 title of the app, 16 rows and menus, 15 buttons and notes, 13 second lines.
- The monospace font at 13 for code.
- All sizes are in sp, and every screen has to work with the font size at 130 %.

## Corners

- 14 panes, 16 dialogs, 10 buttons, 8 code blocks and thumbnails. All in dp.

## Component library

`Look.kt` has all building blocks: `iconButton`, `wordButton`, `label`, `field`, `check`, `dialog`, `tell`, `confirm`, `ask`, `choices`. A screen uses these and builds no button of its own.

## Layout patterns

- Main screen: top bar, two panes, progress bar when something runs, tabs when one pane is shown.
- A pane, from top: place, address, select, back, up, more. Then search. Then the list. Then Copy, Cut, Send, Delete, Paste.
- Panes lie under each other on an upright phone, and side by side on a turned one.
- Rows are 56 dp high, and everything that takes a tap is at least 40 dp, 44 where there is room.
- A long press on a row opens its menu. A tap opens the file, or ticks it while selecting.
- A viewer: name and tools on top, the file, then previous, position and next.
- Something that can't be undone is asked with a red button, and the question says what is lost.

## Icons

- Line icons on a 24 grid with a 1.8 line, in `res/drawable/ic_*.xml`, white, colored by `icon()`.
- Every icon that is a button has words for a screen reader.

## Words

- The iPhone app's words: Paste here, Send, Places, App files, Keep both.
- Sentence case. An error says what happened and what to do, with no code and no blame.
