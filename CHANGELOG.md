# Changelog

All notable changes to VPetRustMobile are documented in this file.

The format is based on [Keep a Changelog](https://keepachangelog.com/en/1.1.0/), and this project adheres to [Semantic Versioning](https://semver.org/spec/v2.0.0.html).

## [Unreleased]

## [1.7.0] - 2026-12-28

### Added

- **Calmer, VPet-like rhythm**: the pet decides what to do every 15 seconds with the original's odds, takes random naps and plays poses; liveliness is a setting.
- **Daily life**: greetings by the hour, sleepy nights, noticing when you are away, a daily gift, Focus mode (25 min study, 5 min break).
- **Travel** with souvenirs, a **work schedule** with agency packages, and a **photo gallery** (about 200 pictures from VPet, unlocked by playing or bought).
- A **Backpack**, food search within it, and a Birthday party button.
- Gemini and Anthropic chat presets next to OpenAI-compatible servers.

### Changed

- The menu is rebuilt as a bottom sheet laid out like the desktop pet's menu, in the same colours.
- The Store now **buys into the Backpack**; eating happens from the Backpack.
- Quick Snack and Quick Drink pick a random cheap or owned food.
- The animation pack is version 16 (it now includes the gallery), so it is downloaded again once.

## [1.6.0]

### Changed

- **Animations are downloaded on first start** instead of being bundled in the APK. The download runs in the background over several connections, can be paused, resumed or cancelled, survives lost connections and restarts, asks before using mobile data and is checked with SHA-256.

### Added

- Import of a `0000_core.zip` already on the phone, a credits card with the animation licence, and a release workflow that publishes a signed APK when a tag is pushed.
- **Dance** button in the floating menu, crawling while walking around, and a notification permission request on Android 13+, without which the notification controls are missing.

### Fixed

- **Food Store**: negative effects are no longer shown as `+-5`, all items are listed instead of the first 40, and pictures are loaded in the background.
- **Android 15**: the settings screen no longer draws below the status bar.
- **Level Up**: leveling up plays its animation, after the meal when the pet is eating.

- **Android 15 (`PetOverlayService`)**: the overlay runs as a `specialUse` foreground service, so Android no longer stops it after 6 hours a day.
- **Work Sessions**: the work, study, or play session in progress is saved and resumed after a restart. Running out of money no longer counts as completed work or shows "Work completed!".
- **Digestion Speed**: buffered nutrients are released every 5 seconds at any frame rate; at 30 FPS they were released three times too fast.
- **Freeze When Saving AI Settings**: applying new settings no longer waits for pending AI requests.
- **Asset Extraction**: extraction never runs on the main thread or twice at once, an interrupted extraction is repeated, and "Start" stays disabled until the assets are ready.
- **Screen Rotation**: the pet no longer jumps by the height of its speech bubble area.
- **Overlay Permission**: a revoked permission stops the service with a message instead of crashing it.
- **Settings**: changing the size, auto-walk, or AI settings no longer starts the pet when it is not running.
- **Dependencies**: updated `cookie`, `serde_json`, and `url` for RustSec advisories.

### Security

- The AI API key is stored apart from the other settings and excluded from cloud backup and device transfer.

### Changed

- **Gameplay Now Follows the Original Formulas**:
  - Hunger, thirst, stamina, mood, sleep, petting, and condition modes use the original 15-second logic step, checked against the original C# code.
  - Work, study, and play pay by efficiency: a well-fed pet earns up to 1.7x, a starving one 0.3x. Study and play no longer cost money. Stopping early keeps the earnings, and an ill pet stops by itself.
  - All 62 buffs of the content pack work, with their real effects.
  - Holiday foods are only sold around their holiday. New pets start with $1000.
- **Livelier Animations**: a happy pet hurries and one in poor condition drags its feet, an ill pet stays put, `StateTwo` clips play, and New Year start-up clips only appear in season. A hungry or thirsty pet asks for food with the original lines.
- **Redesigned UI**: the floating menu shows bars for every stat, buffs, and job progress that update live; the store filters by category; "Close" is now "Close pet". The settings screen has one start/stop button. Everything follows the system's dark mode and screen density.
- `versionName` and `versionCode` come from the workspace version in `Cargo.toml`.
- Releases are signed with the key in `android/release-key.properties` when it exists, and with the debug key otherwise.
- `unlockall` is no longer suggested in the chat tab. Typing it still works.

## [v1.0.3] - 2026-10-27

### Added

- **Random Idle Fidgets (`IDEL` animations)**:
  - Added `ActionState::Fidget` in Rust animation controller triggering random idle actions every 5 seconds (yawning, bubbles, cat meow/meowlook, tennis, squatting, looking aside, getting bored).
- **Auto-Walking Floating Window Sync**:
  - Connected native walking steps to Android `WindowManager.LayoutParams.x`, allowing pet to physically stroll horizontally across phone screen and bounce at edges.
  - Added JNI bindings `nativeSetPos`, `nativeGetPosX`, `nativeSetScreenBounds`, `nativeSetAutoWalk`.
  - Added Auto-Walk toggle in `MainActivity`.

## [v1.0.2] - 2026-10-27

### Fixed

- **Complete Asset Catalog**:
  - Included 100% of VPet animation sets in `0000_core.zip` (all `WORK` jobs, `MOVE` directional walks, `LevelUP`, `State`, etc.).
  - Added automatic asset migration to overwrite incomplete starter packs.
- **In-App Dark Mode Font Visibility**:
  - Switched `themes.xml` to Light theme and set explicit dark slate font colors to prevent white-on-white text in Android Dark Mode.

## [v1.0.1] - 2026-10-27

### Added

- **Desktop-Style Floating Menu**:
  - Added long-press popup card containing Chat, Feed, Work, and Sleep tabs.
- **Service Persistence**:
  - Configured `stopWithTask=false` to keep pet floating when app is cleared from recents.

## [v1.0.0] - 2026-10-27

### Added

- **Pure Rust Native Core Engine (`vpet-android` cdylib)**:
  - 100% Rust architecture with zero .NET/Mono dependencies.
  - Exported JNI interface for lifecycle, ticks, touches, stats, feeding, and saves.
  - Direct zero-copy bitmap blitting via Android NDK `AndroidBitmap_lockPixels`.
  - Built-in `AiWorker` supporting OpenAI-compatible chat endpoints and SSE stream parsing in a dedicated native thread.
  - Deterministic 10 Hz pet simulation and crash-safe MessagePack saves with automatic backups.
- **Android Floating Overlay Window (`android/`)**:
  - Implemented `PetOverlayService` using `WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY`.
  - Persistent foreground service with notification action buttons (`Feed`, `Sleep`, `Chat`, `Close`).
  - Broadcast receiver for `ACTION_SCREEN_OFF` / `ACTION_SCREEN_ON` pausing rendering to prevent battery drain.
  - Interactive touch handling in `PetView`: drag-and-drop repositioning with `Raised` animations, head/body pet reactions, and quick action dialog.
- **Auto-Extracting Starter Asset Pack**:
  - Bundled core animations (`Default`, `IDEL`, `Touch_Head`, `Touch_Body`, `Raise`, `Sleep`, `Say`, `Eat`, `Drink`, `vup.lps`, `food`, `lang`) in `assets/0000_core.zip`.
  - Automatically unpacks to app private storage on first launch.
- **Signed Release APK**:
  - Self-contained signed release build `vpet-mobile.apk`.
  - Script `scripts/send-to-poco.sh` for KDE Connect transfer to Poco F5.
