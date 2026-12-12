# SkillShelf: technical notes

A private, offline-first Android library of AI "skills" (markdown instruction files). Tap ⚡ on a skill,
type a task, tap **Fire**, and one self-contained markdown bundle goes to the Android share sheet.
Nothing is installed into other apps.

## Build and run

JDK 17 and Android SDK platform 36. Put `sdk.dir=/path/to/Sdk` in `local.properties`.

```sh
export JAVA_HOME=/path/to/jdk17
./gradlew testDebugUnitTest          # unit tests, no network
./gradlew testDebugUnitTest -Plive   # also installs from real GitHub
./gradlew assembleRelease            # app/build/outputs/apk/release/app-release.apk
```

Use the release build to judge smoothness; debug Compose builds stutter. The release build is signed with
this machine's debug key so it can be sideloaded. Use your own key before publishing. Android 8.0+.

## Test with ADB

```sh
adb devices
adb install -r app/build/outputs/apk/release/app-release.apk
adb shell am start -n com.skillshelf.app/.MainActivity
adb shell am start -a com.skillshelf.app.FIRE    -n com.skillshelf.app/.MainActivity   # also INSTALL, HISTORY
adb shell dumpsys shortcut | grep -A3 com.skillshelf.app
adb shell cmd statusbar add-tile com.skillshelf.app/.FireTile
adb shell cmd statusbar click-tile com.skillshelf.app/.FireTile
adb shell cmd statusbar remove-tile com.skillshelf.app/.FireTile
adb shell am start -a android.intent.action.SEND -t text/plain -n com.skillshelf.app/.MainActivity \
    --es android.intent.extra.TEXT https://github.com/blader/humanizer
adb logcat --pid=$(adb shell pidof com.skillshelf.app)
```

Checklist: the guide shows once · 8 skills are listed · add `blader/humanizer` and save · ⚡, type, Fire opens
the share sheet · copy icon then paste elsewhere · History lists the fire · Settings → Add widget ·
long-press the app icon for shortcuts.

`adb shell pm clear com.skillshelf.app` resets to first launch and deletes all app data.

## Using it

- **3 taps:** ⚡ on a card → type → **Fire** → pick the app.
- Tap the circle on several cards, then the button that reads **Fire N**.
- Long-press a card for pin, edit, disable, delete. Long-press **Fire** to send straight to one AI app.
- Add a skill: paste `owner/repo` or a link, share a link or `.md` file into SkillShelf, open a file, or paste
  markdown. A repo with several `SKILL.md` files lets you pick.

## Installing from the web

| Link | What is fetched |
|---|---|
| `github.com/o/r` or `.../tree/ref/folder` | every `SKILL.md` under it (you choose if more than one, up to 100) |
| `.../blob/ref/file.md`, `raw.githubusercontent.com/...` | that file |
| any other `https://…/file.md` | that file, unpinned |

GitHub refs are resolved to a commit SHA and that commit is downloaded. Unauthenticated GitHub allows 60
API requests an hour (about 3 per install); beyond that, common paths are tried and the skill is marked
`unpinned`. Limit 256 KB per skill, public repositories only, and only the markdown file is saved.

**Safety:** hidden characters are stripped from everything that comes in; HTML comments are shown
literally; phrases typical of prompt injection raise a warning. The warning is a heuristic and its absence
proves nothing. Read a skill before using it. Updates are never applied without showing you the diff.

## Bundle format

```
# Task

<your task>

# How to use the skills

<short instruction to the AI>

===== BEGIN SKILL 1/2: Summarization =====

- Description: ...
- Author: ...
- Source: https://github.com/o/r/blob/HEAD/SKILL.md
- Version/commit: <sha>
- License: MIT

<skill body, frontmatter removed>

===== END SKILL 1/2: Summarization =====
```

Metadata lines can be turned off. Body lines starting with `=====` get a leading `\` so a skill cannot
forge a delimiter.

## Implemented

- **Install:** link, `owner/repo`, clipboard offer, share-to-app, `.md` file, paste, batch with progress,
  duplicate and update detection.
- **Library:** fuzzy search over name, tag, author and source; tag chips; pinning; long-press actions;
  enable/disable; undo delete; edit with "modified" flag.
- **Fire:** one-tap, multi-select, drag to reorder, skill suggestions, recent tasks, saved tasks, sample first
  task, voice input, token estimate, preview, autosaved draft.
- **Share:** `.md`, `.txt`, copy, share sheet, direct send to an installed AI app, optional auto-copy.
- **History:** search (task or skill), star, fire again, edit and re-fire, swipe to delete with undo,
  auto-clear, weekly chart and top skills, export.
- **Other:** animated guide, widget, Quick Settings tile, app shortcuts, light/dark/dynamic colour, haptics,
  JSON backup and import, auto-backup to a chosen file, self-update from GitHub releases, premium.

## Deferred

| Feature | Why |
|---|---|
| Silent auto-update | It would change what your AI is told without you seeing it. Use "Check for update". |
| Collections/folders | Tags and pins cover it with less to manage. |
| Encryption | Data is app-private and Android encrypts storage; a passcode adds friction. |
| Zip backup | A single JSON file holds everything. |
| Coach marks, tips carousel | One dismissible tip and the guide are enough. |
| Pull-to-refresh | History is local and install has nothing to refresh. |
| Restore deleted built-ins | Undo covers mistakes; later, import a backup or clear app data. |

## Layout

`Core.kt` (model, sanitising, bundle, search, diff) and `GitHub.kt` (fetching) are pure Kotlin with tests.
`Store.kt` holds state and storage. `MainActivity.kt`, `Library.kt`, `Fire.kt`, `Skills.kt`, `History.kt`
and `Ui.kt` are the Compose UI. `Integrations.kt` is the widget and tile. Preloaded skills are in
`app/src/main/assets/skills/`.

## Decisions

Kotlin, Compose Material 3, Markwon for markdown. Two atomically written JSON files and SharedPreferences,
no database. `HttpURLConnection` and `org.json`, no networking or serialisation libraries. An unreadable data
file is renamed aside, never overwritten. A fire is recorded when the share sheet opens. History keeps 200
unstarred entries.

## Releasing

`./release.sh 3.1 "What changed"` bumps the version, tests, builds, pushes and publishes a GitHub release
with `SkillShelf.apk`. Installed apps check at launch (at most every 6 hours) and install it. Android asks
for permission the first time.

Releases must be signed with `~/.android/skillshelf-release.jks`. **Back it up.** If it is lost, installed
apps can no longer update; if it leaks, others can sign updates.

## Premium

A licence is an RSA-2048 signature over one phone's device code, checked at every start against the
public key in `Core.kt`. To sell one: confirm in your UPI app that the money with the buyer's UTR arrived,
then run `./license.sh <device code> <UTR>` and send back what it prints.

The private key is `~/.android/skillshelf-license.pem`. **Back it up and never share it.** Sales are logged
in `~/.android/skillshelf-sales.txt`. Because this source is public, someone who can build Android apps
can still compile a copy with the check removed.

### Automatic unlocking

`tools/mailer.gs` confirms payments from FamApp's emails and returns the licence. Setup, once:

1. script.google.com (the Gmail that gets FamApp's emails) → New project → paste `tools/mailer.gs`.
2. Project Settings → Script properties → add `PRIVATE_KEY` = the contents of `~/.android/skillshelf-license.pem`.
3. Run `setup`, allow access, and check the log.
4. Deploy → New deployment → Web app (Execute as: Me, access: Anyone). Put the URL in `KEY_SERVICE_URL` in `Core.kt` and release.

Test the script with `node tools/mailer.test.js`.
