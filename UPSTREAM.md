# Keeping Nilak in sync with Telegram

Nilak is built on Telegram for Android (DrKLO/Telegram). Each Telegram release is merged into `tigi-cards`.

## How to update

```bash
git fetch https://github.com/DrKLO/Telegram.git master:refs/remotes/upstream/master
git merge --no-ff upstream/master
```

Resolve the conflicts (see below), keep `APP_PACKAGE=com.nilak.app` in `gradle.properties` and take Telegram's
`APP_VERSION_CODE` / `APP_VERSION_NAME` when they are higher than the last Play upload.

## Rules that keep merges small

1. **New Nilak work goes in Nilak files**, not in Telegram's: `org/nilak/**`, `org/telegram/ui/Tigi*.java`,
   `org/telegram/ui/Nilak*.java`, `TigiLilac`, `TigiFeedBase`, the `Nilak*` / `Tigi*` strings.
2. **In Telegram's files, only small hooks**: one `if (BuildVars.NILAK_…)` line or a call into a Nilak class,
   with a `// Nilak:` comment, close to Telegram's code and never reformatting it.
3. **Every feature has a flag** in `BuildVars` (`NILAK_*` / `TIGI_*`), so a conflict can be resolved by taking
   Telegram's side and re-adding the hook.
4. **New strings go at the end of the Nilak block** in `strings.xml`; Telegram's own strings are not edited
   (the word Telegram becomes Nilak at runtime in `TigiBranding`; texts that must say Telegram are listed there).
5. When Telegram removes or rewrites something Nilak patched, prefer Telegram's new code and drop the patch
   unless the feature still needs it.

## Where conflicts usually happen

| File | Nilak hook |
| --- | --- |
| `ChatMessageCell` | smart fold (`nilakFold`), Barruu card (`nilakBarruu`), album card (`isTigiCardMedia`) |
| `MessageObject` | `nilakSmartFold`, `tigiStack` albums |
| `ChatActivity` | compose screen background (`nilakFeedLook`), `tigi_action`, Barruu tap opens the reader |
| `Theme` | `selectedAutoNightType` defaults to `AUTO_NIGHT_TYPE_NONE`: light until the person picks a night mode |
| `StoryRecorder`, `StoryModeTabs` | `selectLiveMode()` / `selectMode()`: Go live opens the camera on its Live tab |
| `ChatAttachAlert` | Barruu button next to Article (`LAYOUT_TYPE_BARRUU`) |
| `Theme`, `ThemeColors`, `darkblue.attheme` | lilac colours, lilac night (`TigiLilac.tintNight`); the lilac day and night wallpapers are built in `TigiLilac.createDayWallpaper` / `createNightWallpaper`, called by one hook line in `createDefaultWallpaper` and one in the night theme |
| `SettingsActivity` | lilac page, hidden version line; Premium, Stars, Gram and gift rows gated by `TIGI_PAID_FEATURES` |
| `AndroidManifest.xml` | removed permissions (background location, call log) for Google Play |
| `MainTabsActivity` | Nilak bottom bar: Home, Reels, Communities (`TIGI_COMMUNITIES_TAB`), Read, Create, Chats, Profile. The layout is built in the static block (`POSITION_*` / `INDEX_*`, -1 = not in this bar); Telegram's slots (`POSITION_NEWS_OR_CONTACTS`, `POSITION_CALLS_OR_SETTINGS`) exist only in the older bar. Telegram's optional-tab code (`checkOptionalTabs`, `checkUi_optionalTabsVisible`) returns at once with `NEW_NAV`; `tab(index)` guards tab views the bar lacks |
| `GlassTabView` | `HOME`, `REELS`, `COMMUNITIES` tab icons |
| `BuildVars` | Telegram's lines stay as Telegram writes them; every Nilak flag, link and override (passkeys and SIM login off) is in the Nilak block at the end of the class |
| `gradle.properties` | package name and version |
| `LoginActivity`, `TMessagesProj/build.gradle` | SafetyNet removed (Google retired it): without a Play Integrity nonce the code is sent another way |
| `*/build.gradle` | `minSdk 24` (Telegram has 23); release ABIs from `TIGI_ABIS` in `TMessagesProj_App`; signing from the CI secrets |
| `DialogsActivity` | Contacts, Calls and Settings in the Chats menu when the new bar has no tabs for them |
| `NotificationsSettingsActivity` | keep-alive and background connection default on when `TigiPush.needsConnection()` (no Firebase) |

## Merge log

| Telegram | Notes |
| --- | --- |
| 13.4.0 (7371), from 13.2.2 | Telegram moved WebRTC, media3 and jlatexmath into `TMessagesProj_Modules`, moved to Gradle 9.9 / AGP 9.5 / Kotlin 2.2, and added a News tab sharing a slot with Contacts. Nilak keeps its bar (no News tab); the older bar gets News. Nilak's flags moved to the end of `BuildVars` and its wallpapers to `TigiLilac` so those files no longer conflict. 12 files conflicted, all build or hook lines |
| 13.4.6 (7421), from 13.4.0 | Telegram can show News before Chats; Nilak keeps Chats in its place (`positionChats()` returns `POSITION_CHATS`). Telegram removed `chat_BlurAlpha`, so the Nilak values for it are gone. 5 files conflicted: the version, `MainTabsActivity`, `ThemeColors` and two theme files |
