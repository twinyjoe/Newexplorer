# Architecture context

## Stack

| Layer | Technology | Role |
| --- | --- | --- |
| Language | Kotlin 2.2, Java 8 bytecode | All code. Android 8 runs it without translation. |
| Screens | Android's own Views, no AndroidX, no Compose | Panes, menus, viewers |
| 3D | OpenGL ES 2.0 | Models and toolpaths |
| File engine | Plain Kotlin module `core` | Places, safe transfers, archives, formats. No Android class in it. |
| Network | OkHttp (WebDAV, Companion), smbj (SMB), sshj (SFTP) | Servers |
| Archives | Commons Compress, XZ, zip4j, junrar, our own ISO 9660 reader | Archives as folders |
| QR code | Android's Camera2 and ZXing | Pairing |
| Tests | JUnit, Robolectric, MockWebServer, Apache SSHD, Samba, Companion | See Testing in [code-standards.md](code-standards.md) |
| Build | Gradle, twice: `Android/` with Google's plugin, `Android/nosdk` with Ubuntu's Android tools | The second exists for computers that can't reach Google's downloads |

## System boundaries

- `core/`: everything that touches a file or a server. It knows nothing of Android.
- `core/…/Model.kt`: `Backend`, the one interface every place implements.
- `core/…/Transfer.kt`: the only code that copies, moves or replaces.
- `core/…/Trash.kt`: what was deleted on this phone. It moves an item by a new name on its own drive, and back through `Transfer`.
- `core/…/PhoneServer.kt`: answers the requests of a paired PC for this phone's files and photos. `PhoneLink.kt`: the connections that the phone leaves at the PC for them.
- `app/…/PcAccess.kt`: which PCs may open this phone, and the service that keeps it reachable.
- `app/…/Pane.kt`: what a pane shows. `PaneView.kt` only draws it. `HomePage.kt`: what it shows with nothing open when it fills the screen. `Library.kt`: the files of the whole phone by kind, from Android's index.
- `app/…/SideMenu.kt`: the menu of the home page. `Overview.kt`: pages of a pane that are no list, **Storage** and **Clean up**. `Tidy.kt`, `Bin.kt`: those places and the trash, as a pane opens them. `Cleaning.kt`: deleting, the trash, duplicates. `Help.kt`: short answers.
- `app/…/Glass.kt`, `Motion.kt`, `Pace.kt`: the look of the glass, the springs, and the watch over both. `Background.kt`, `Backgrounds.kt`, `Tone.kt`: the backgrounds, the list to choose one, and reading on them. `RowView.kt` draws a row, `Leaf.kt` turns the pages of the viewer, `Panes.kt` holds the two panes.
- `app/…/Actions.kt`: what buttons and menus do. `Connections.kt`: PCs and servers.
- `app/…/Work.kt`: one long operation at a time, its questions, and the service that keeps Android from ending it.
- `app/…/ViewerActivity.kt`: one file on the screen. `PanZoomView.kt` and `ModelView.kt` draw.
- `nosdk/`: the build without Google's tools. It holds no code of the app.
- `nosdk/phone/`: Android 13 in a virtual computer, to run the finished APK.
- `nosdk/desugar/`: turns every lambda of the app and its libraries into a plain class, puts our own exceptions in the place of `java.rmi`, and checks the finished APK.
- `nosdk/api/`: the list of what Android has, and the reasons for each exception.

## Storage model

- `files/operations.journal`: each step of a running transfer, so the next start can finish or undo it.
- `files/Documents`: the place **App files**.
- `files/background.jpg`: the person's own photo behind the glass.
- `.NX-trash` at the top of the phone's storage, of each card and drive, and of `files/Documents`: one folder for each deleted item, and beside it a note of where it was. See [unit 22](specs/22-side-menu.md).
- Preferences `settings`: look, background, plain look, whether live glass was too slow, hidden files, tabs, this phone's ID.
- Preferences `servers`: saved PCs and servers, encrypted with a key in the Android Keystore.
- `cache/opened`: files from servers and archives that were opened. Emptied at every start.
- Hidden `.NX-put-…` and `.NX-old-…` next to a target: a copy that isn't proved yet, and the old version until it is.

## Auth and access model

- The phone's files need Android's "all files" access. Without it the app has only its own folder.
- Companion: the code gives the address and the certificate's fingerprint. The PC approves the phone after both show the same six digits. The phone then has a grant of its own, and the code's password is forgotten.
- Companion before Build 76 approves nobody and gives no grant. For it the phone keeps the password of the code.
- A PC opens this phone only while that is turned on for it, and only with the key of its pairing. Nothing listens on the phone: it calls the PC, at the certificate it saved.
- WebDAV and Companion trust exactly one certificate if Android doesn't trust it: the one the person accepted.
- SFTP asks about the host key before it sends a password. A changed key is shown as a warning.
- Other apps get a single file through `FilesProvider`, only for reading, and only when the person shares or opens it.

## Invariants

1. A target gets its name only after its bytes were compared with the source.
2. The source of a move is deleted last, and only after that comparison.
3. The old version of a replaced file stays aside until the new one has its name.
4. A replacement carries the revision the person was asked about. If the file changed since, it is kept.
5. No password or grant is sent before the server's certificate or host key was checked.
6. Passwords, grants and keys are stored only through `Servers`, and never reach a message, a log or a backup.
7. A cancelled or interrupted operation leaves nothing half-done under a file's own name.
8. Links are never followed by a deletion or a recursive copy.
9. No file or network access runs on the main thread.
10. `core` has no Android class.
11. The APK names nothing that Android 8 lacks, unless the code asks for it only where it exists.
12. A PC reaches only the places that are shared with it, and never leaves them by a path or a link. Turning it off ends what runs.
13. A PC replaces or deletes only the version of an item that it was shown.
14. An item goes to the trash and back only by a new name on its own drive, never by a copy. When that fails it is still where it was.
15. The app deletes nothing from the trash without a yes, and never lets something from it replace a file.
