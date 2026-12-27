# Code standards

## General

- Read the code that a change touches, and its callers, before you write.
- Use what the module, Kotlin or Android has before you add a class or a library. A new library needs the maintainer's yes.
- One function does one thing. Write no comment that repeats the code. Write one where the reason isn't plain.
- A problem the person can act on is an `ExplorerError` with a whole sentence. Never show an exception's own text.

## Language

- Kotlin, compiled with warnings as errors in both builds.
- Java 8 bytecode. `core` may use only what Java 8 has. The build checks it.
- `val` before `var`, sealed types and `when` without `else` where all cases are known.
- No coroutines, no reflection, no annotation processing.

## Framework

- Android's own classes only. A call newer than Android 8 (API 26) stands behind a check of `SDK_INT`.
- `compileSdk` and `targetSdk` are the version the tests run on, now 34. Raise all together.
- Work off the main thread goes through `Job.start`, long operations through `Work`.
- State that has to survive a turn of the phone lives in `App` or `Pane`, never in a view.
- An activity cancels its job when it closes.

## Styling

- Colors, corners and sizes come from [ui-context.md](ui-context.md) and `Look.kt`. No color in Kotlin code.

## Protocols

- WebDAV and Companion requests are only in `WebDavBackend` and `CompanionBackend`. They follow Companion's code in `Companion/src`, which is never changed for Android. Companion itself was made to run on Linux in unit 09, with the same protocol.
- Every request has a time limit and can be cancelled.
- An answer of a server is checked before it is used: names, sizes, addresses.

## Data and storage

- Only `Transfer` publishes a copy. A new place implements `Backend` and passes the same tests as the others.
- Names from a server or an archive go through `Names` and `Paths`, so none leaves its folder.
- What a program must finish after a crash is written to `Journal` before it is done.

## Testing

- `core`: JUnit against real partners. Samba for SMB, Apache SSHD for SFTP, Companion's own program for pairing, MockWebServer for faults.
- `app`: Robolectric on Android 14's own framework. Tests use the screen by its words and then look at the disk.
- Test every refusal too: wrong password, changed file, full disk, broken archive, cancelled copy.
- A bug fix comes with a test that fails without it.
- Run the finished APK on Android 13 as in `nosdk/phone/README.md` after a change to a screen. It has found what no test did.
- Look at the pictures in `nosdk/build/apk/screens` after a change to a screen: light, dark, turned, small with large text.
- `:apk:engineTest` runs the engine's tests on the rewritten classes that go into the APK, with a Java that lacks RMI, LDAP and Kerberos, as Android does.
- `:apk:apk` ends with a check of the finished APK. A new line in `nosdk/api/exceptions.txt` needs a look at the code that makes the call.
- A test that needs a program which isn't installed is skipped, never passed.

## File organization

- One file for one subject, named after it. A file of the app stays under about 650 lines.
- Tests are in `src/test` of the same module. Shared helpers are `Fixtures.kt` (`core`) and `Screen.kt` (`app`).
- Everything of the Android version is in `Android/`.
