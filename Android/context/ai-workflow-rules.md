# AI workflow rules

## Approach

Build one unit after the other from [specs/00-build-plan.md](specs/00-build-plan.md). Take behavior from the iPhone app and Companion. Do not invent any.

## Scoping rules

- Work on one unit at a time, and write its spec in `context/specs/NN-name.md` before its code.
- Make small steps that can be checked.
- Do not mix a change of `core` with a change of a screen that doesn't need it.
- Do not change a file outside `Android/`.

## When to split work

- Split a new place from its screens: first the `Backend` with its tests, then the form.
- Split a new format from its viewer: first the reader in `core`, then the drawing.
- Split any change of `Transfer` or `Journal` from everything else.

## Missing requirements

- Look in the iPhone app, then in Companion, then in `HANDOVER.md`.
- If the answer isn't there, write it under Open questions in [progress-tracker.md](progress-tracker.md) and ask.

## What the tests can't show

- The tests run on a computer's Java. `nosdk/phone` runs the app on Android's own, but shows nothing of speed, camera or cable. Do not call something working on a phone before a phone has run it.
- Raise `app/version.properties` with every APK that is handed out, and sign it with the same key, so it installs over the last one.

## Protected files

- `App/`, `Companion/`, `RustSMB/`, `Shared/`, `Windows/`, `Scripts/` and all workflows.
- `gradlew`, `gradlew.bat` and `gradle/wrapper/`. Change them only with Gradle's own `wrapper` task.

## Commits

- Put `[skip ci]` in the message of a commit that changes only `Android/`. The existing workflow builds the iPhone app on every push, on Macs that are scarce.
- Never commit an APK, a key or a password.
- Never force-push. Merging and publishing need the maintainer's word.

## Keeping docs in sync

- Change [architecture.md](architecture.md) with a new library, place or stored file.
- Change [ui-context.md](ui-context.md) with a new color or pattern.
- Change [progress-tracker.md](progress-tracker.md) after every unit. Say plainly what was run and what wasn't.

## Before the next unit

1. The unit works from its button to the disk.
2. No invariant of [architecture.md](architecture.md) is broken.
3. Its tests are written, and all tests pass.
4. `cd nosdk && gradle :desugar:test :core:test :apk:engineTest :apk:test :apk:apk` passes, or `./gradlew :core:test :app:testDebugUnitTest :app:assembleDebug` where the SDK is installed.
5. The progress tracker is up to date.
