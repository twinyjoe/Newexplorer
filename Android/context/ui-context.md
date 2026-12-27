# UI context

## Theme

The iPhone app's look, from `App/Seaglass.swift`: glass over a soft landscape, blue for what can be tapped. It has a light and a dark version and follows the phone unless the person chooses in Settings. **Plain look without glass** gives plain grounds instead. How the glass works is in [unit 19](specs/19-glass-and-motion.md).

## Colors

The values are in `app/src/main/res/values/colors.xml` and `values-night/colors.xml`. No other file has a color, apart from the paper of a PDF page and the 3D shaders.

| Role | Token | Light | Dark |
| --- | --- | --- | --- |
| Pane over the blurred landscape | `pane` | white at 77 % | `#15181E` at 72 % |
| Floating bar with live blur | `glass` | white at 70 % | `#262B34` at 60 % |
| Floating bar without live blur | `glass_still` | `#F8FBFF` at 97 % | `#272C35` at 97 % |
| Dialog and menu | `sheet` | white at 75 % | `#1D2128` at 72 % |
| Open tab, and its words | `blob`, `on_blob` | white at 80 %, `#005AC6` | white at 19 %, `#F2F3F5` |
| Light on an edge of glass | `rim_high`, `rim_low`, `rim_foot` | white at 95, 25, 65 % | white at 45, 8, 22 % |
| Landscape | `sky_…`, `sun`, `hill_…` | a morning, as on the iPhone | the same place at night |
| Pane over a chosen background | `pane_clear` | white at 62 % | `#121519` at 60 % |
| Name of the app, clock and buttons on a chosen background | `ink_dark`, `ink_bright` | `#111418`, `#F2F3F5` | the same, whichever suits |
| What dims a photo | `dusk` | nothing | black at 30 % |
| The six backgrounds | arrays `bloom`, `lagoon`, … | | |
| Images, videos, audio, documents, archives, trash, the rest | `kind_…` | blue, orange, green, yellow, pink, violet, gray | the same hues for dark |
| Empty part of the bar of the storage | `gauge` | black at 14 % | white at 19 % |
| What dims the page behind the menu | `dim` | black at 32 % | black at 40 % |
| Page ground of the plain look | `canvas` | `#EDF2FA` | `#1A1A1A` |
| Pane of the plain look | `panel` | `#FFFFFF` | `#262626` |
| Bar of the plain look | `bar` | `#F6F9FD` | `#202226` |
| Main text | `words` | `#111418` | `#F2F3F5` |
| Second line, unchosen icons | `quiet` | `#565D69` | `#B0B7C2` |
| What can be tapped, chosen | `accent` | `#005AC6` | `#6BAAFF` |
| Text on accent | `on_accent` | `#FFFFFF` | `#0F0F0F` |
| Touched or ticked row | `pressed` | blue at 12 % | blue at 20 % |
| Lines | `hairline` | black at 10 % | white at 15 % |
| Delete, replace, errors | `danger` | `#C40016` | `#FF9A9A` |
| Folders | `folder` | `#0A84C6` | `#58B6EA` |

Words have at least 4.5 to 1 on every piece of glass, over every part of the landscape. `MotionTest` works it out, so a new color has to pass there. Over a chosen background or a photo `Tone` sees to it, see [unit 20](specs/20-backgrounds.md).

The `kind_…` colors are only for that bar and the icons that explain it. Each has its name beside it, and their order never changes, because neighbors were chosen to be told apart by color-blind people too.

There is no color for success. It is said in words.

## Typography

- The phone's own font. Its medium weight marks a title or the open folder.
- 18 title of the app, 16 rows and menus, 15 buttons and notes, 13 second lines.
- The monospace font at 13 for code.
- All sizes are in sp, and every screen has to work with the font size at 130 %.

## Corners

- 30 panes and menus, 26 questions, 24 floating bars, 22 the search and round buttons, 14 rows, 10 thumbnails, 8 code blocks. All in dp. A bar lies 6 from the edge of its pane, so both curves have one middle.

## Component library

`Look.kt` has all building blocks: `iconButton`, `wordButton`, `label`, `field`, `check`, `dialog`, `tell`, `confirm`, `ask`, `choices`. A screen uses these and builds no button of its own. `Glass.kt` has `Board` (a pane), `Stage` (what moves in it) and `GlassBar` (what floats over it).

## Layout patterns

- Every page: the landscape from edge to edge, also behind Android's own bars.
- Main screen: top bar, two panes, progress bar when something runs, tabs when one pane is shown.
- Lists fill their pane and pass under its bars. They fade at the edges. The search goes away with the first rows.
- A menu comes up from the foot of the screen. A question grows in the middle.
- A pane, from top: place, address, select, back, up, more. Then search. Then the list. Then Copy, Cut, Send, Delete, Paste.
- Panes lie under each other on an upright phone, and side by side on a turned one.
- Rows are 56 dp high, and everything that takes a tap is at least 40 dp, 44 where there is room.
- A long press on a row opens its menu. A tap opens the file, or ticks it while selecting.
- A viewer: name and tools on top, the file, then previous, position and next.
- The menu of the home page comes in from the side, over the dimmed page, and follows a finger. See [unit 22](specs/22-side-menu.md).
- Deleting on this phone asks first and goes to the trash. **Delete for good** is the red third choice, and asks again.
- Something that can't be undone is asked with a red button, and the question says what is lost.

## Motion

- Only the springs of `Motion.kt`: `travel` for folders, pages and panes, `quick` for ticks, bars and rows, `lively` for the drop of the tabs and for buttons.
- Into something comes from the right, back out from the left.
- Nothing is empty in between: what was there stays until the next is ready. A wheel shows only after 180 ms.
- A finger is followed at once, and its speed goes on when it lets go.
- A list that scrolls does no layout and makes nothing new.

## Icons

- Line icons on a 24 grid with a 1.8 line, in `res/drawable/ic_*.xml`, white, colored by `icon()`.
- Every icon that is a button has words for a screen reader.

## Words

- The iPhone app's words: Paste here, Send, Places, App files, Keep both.
- One pane with nothing open has the [home page](specs/21-home-page.md), two have the list of places. A card on it (`card`) is a plate of glass on the pane and keeps 4.5 to 1 too.
- Sentence case. An error says what happened and what to do, with no code and no blame.
