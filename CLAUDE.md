# CLAUDE.md

This file provides guidance to Claude Code (claude.ai/code) when working with code in this repository.

## What this is

Null Client: a fork of Anuken's Mindustry (v8 branch) that adds client-side features (antigrief tools, navigation/autopilot, encrypted/signed chat, client commands, etc.). It is a full game fork, not a mod — client code lives inside `core/` and is called directly from patched vanilla classes. Upstream Mindustry releases are periodically merged in (e.g. `Merge tag 'v160.9' into v8`).

## Build / run / test

Requires JDK 25+ (CI uses JDK 25). Run `git submodule update --init --recursive` once after cloning: `mindcode/` is a submodule that `mindcode-bridge` compiles. Gradle multi-project: `core`, `desktop`, `server`, `ios`, `annotations`, `tools`, `tests` (`android` only if `ANDROID_HOME`/`local.properties` sdk.dir is set).

- Run desktop client: `./gradlew desktop:run`
- Build jar: `./gradlew desktop:dist` (output in `desktop/build/libs/`)
- Pack sprites (needed after changing sprites in `core/assets-raw`): `./gradlew tools:pack`
- All tests: `./gradlew tests:test`
- Single test class / method: `./gradlew tests:test --tests 'client.PacketTests'` / `--tests 'ApplicationTests.someMethod'`
- CI equivalent: `./gradlew tests:cleanTest tools:pack tests:test desktop:dist --parallel`

If an `Arc` checkout exists next to this repo (`../Arc`, capital A), it is used as an included build instead of jitpack; pass `-PnoLocalArc` to disable. `-PnoKapt` skips the annotation processor.

The Gradle wrapper is pinned to 9.5.1, older than upstream's: the Android Gradle plugin 8.13 in `android/build.gradle` fails on 9.6+, which breaks every task when an Android SDK is configured. Keep the pin when merging until that plugin is upgraded.

## Versions and releases

`v8` and build numbers like 160.9 are the *game* version. Client releases follow the antigrief client's v8 builds: the tag is the run number of the `Java Tests` workflow and the name is `<short commit>, MMM. D, YYYY`, which has to equal `clientVersion` because the updater compares them. `tests.yml` publishes one for every push to `v8`; don't create version tags by hand.

## Architecture

- **Vanilla game code**: `core/src/mindustry/**` (Java). `mindustry.gen.*` (entities like `Unit`, `Building`, `Call` remote methods) is **generated** by the `annotations` processor (via kapt) from `entities/comp/*Comp.java` and `@Remote` methods — edit the component classes, never generated code.
- **Client code**: `core/src/mindustry/client/` (mix of Kotlin and Java; Kotlin and Java share `core/src`).
  - `Client.kt` (`object Client`): `initialize()` is called from `ClientLauncher` after assets load; `update()` from `core/Logic.java`; `draw()` from `core/Renderer.java` (at `Layer.space`). New client subsystems hook in by being init/updated/drawn from here.
  - `Main.kt` (`object Main : ApplicationListener`): client-to-client communication — `SwitchableCommunicationSystem` (block-config or server-plugin transport), `Packets`, TLS peers, key storage and message signing (`crypto/`). Vanilla code calls into it (e.g. `ChatFragment` → `Main.sign`, `NetClient` → `Main.floatEmbed`).
  - `ClientVars.java`: global client state/settings (static, Java-friendly). `clientRepo` is the GitHub repository used for updates and links; sounds and music are downloaded from `assetUrl` in `build.gradle`.
  - `Commands.kt`: registers the client chat commands, which live in `commands/`, one file per area (`NavigationCommands.kt`, `LogicCommands.kt`, ...). Add one with `register("name <args>", description) { args, player -> }` in the file it belongs to; descriptions come from `core/assets/bundles/bundle.properties` (`client.command.*`).
  - World drawing goes in an overlay object (`utils/SpawnOverlay.kt`, `RangeOverlay.kt`, `DriverLinkOverlay.kt`, ...) that `Client.draw()` calls, not in `Client.kt` itself.
  - The `ClientUtils.*` functions Java sees come from several files (`ClientUtils.kt`, `Encoding.kt`, `ImageCodec.kt`, `ContentSearch.kt`, `GameLauncher.kt`) joined by `@file:JvmMultifileClass`.
  - Shared building blocks, use these instead of writing another: `ui/Notify.kt` (toasts, alerts, local chat messages, sound, copying to the clipboard), `ui/UiParts.kt` + `ClientTheme` (dialog parts, colors, widths), `utils/Cooldown.kt`, `utils/BuildingScanner.kt` + `ProblemTracker.kt` (periodic checks of the team's buildings with alerts), `utils/Threats.kt` (enemy teams and turrets).
  - Subpackages: `antigrief/` (tile logs, Seer, moderation), `navigation/` (A* navigator, `Path` implementations for auto-build/mine/assist, run on `ClientThread`), `communication/` (transmissions + encodings), `claj/`, `ui/`, `utils/`.
  - `autodrill/` and `scheme/` are ports of external mods; the original reference sources have been removed and the ported code is the source of truth.
- **Vanilla-file edits** are typically marked with comments like `// Client related` or `// FINISHME:` (the project's TODO marker).
- **Settings/UI strings**: user-facing text goes in `core/assets/bundles/bundle.properties`; client settings (including ones without a menu entry) are defined with their default in `client/ClientSettings.java` and read without a fallback value; keybinds in `input/Binding.java`.
- **Tests**: `tests/src/test/java` holds both Java and Kotlin tests (`client/` for client-specific: packets, TLS, signatures, encoders).

## Conventions

- Code style: Mindustry style (IntelliJ scheme at `.github/Mindustry-CodeStyle-IJ.xml`) — no spaces before braces in Java (`if(x){`), wildcard imports, Arc collections (`Seq`, `ObjectMap`, ...) instead of `java.util`.
