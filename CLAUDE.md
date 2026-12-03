# CLAUDE.md

This file provides guidance to Claude Code (claude.ai/code) when working with code in this repository.

## What this is

Foo's Client: a fork of Anuken's Mindustry (v8 branch) that adds client-side features (antigrief tools, navigation/autopilot, encrypted/signed chat, client commands, etc.). It is a full game fork, not a mod — client code lives inside `core/` and is called directly from patched vanilla classes. Upstream Mindustry releases are periodically merged in (e.g. `Merge tag 'v160.7' into v8`), so keep changes to vanilla files small to limit merge conflicts.

## Build / run / test

Requires JDK 25+ (CI uses JDK 25). Gradle multi-project: `core`, `desktop`, `server`, `ios`, `annotations`, `tools`, `tests` (`android` only if `ANDROID_HOME`/`local.properties` sdk.dir is set).

- Run desktop client: `./gradlew desktop:run`
- Build jar: `./gradlew desktop:dist` (output in `desktop/build/libs/`)
- Pack sprites (needed after changing sprites in `core/assets-raw`): `./gradlew tools:pack`
- All tests: `./gradlew tests:test`
- Single test class / method: `./gradlew tests:test --tests 'client.PacketTests'` / `--tests 'ApplicationTests.someMethod'`
- CI equivalent: `./gradlew tests:cleanTest tools:pack tests:test desktop:dist --parallel`

If an `Arc` checkout exists next to this repo (`../Arc`, capital A), it is used as an included build instead of jitpack; pass `-PnoLocalArc` to disable. `-PnoKapt` skips the annotation processor.

## Architecture

- **Vanilla game code**: `core/src/mindustry/**` (Java). `mindustry.gen.*` (entities like `Unit`, `Building`, `Call` remote methods) is **generated** by the `annotations` processor (via kapt) from `entities/comp/*Comp.java` and `@Remote` methods — edit the component classes, never generated code.
- **Client code**: `core/src/mindustry/client/` (mix of Kotlin and Java; Kotlin and Java share `core/src`).
  - `Client.kt` (`object Client`): `initialize()` is called from `ClientLauncher` after assets load; `update()` from `core/Logic.java`; `draw()` from `core/Renderer.java` (at `Layer.space`). New client subsystems hook in by being init/updated/drawn from here.
  - `Main.kt` (`object Main : ApplicationListener`): client-to-client communication — `SwitchableCommunicationSystem` (block-config or server-plugin transport), `Packets`, TLS peers, key storage and message signing (`crypto/`). Vanilla code calls into it (e.g. `ChatFragment` → `Main.sign`, `NetClient` → `Main.floatEmbed`).
  - `ClientVars.java`: global client state/settings (static, Java-friendly).
  - `Commands.kt`: client chat commands registered via `register("name <args>", description) { args, player -> }`; descriptions come from `core/assets/bundles/bundle.properties` (`client.command.*`).
  - Subpackages: `antigrief/` (tile logs, Seer, moderation), `navigation/` (A* navigator, `Path` implementations for auto-build/mine/assist, run on `ClientThread`), `communication/` (transmissions + encodings), `claj/`, `ui/`, `utils/`.
  - `autodrill/` and `scheme/` are ports of external mods (sources in the untracked `AutoDrill/`, `scheme-size-port/`, `MindustryToolMod/` directories at repo root, which are reference material, not part of the build).
- **Vanilla-file edits** are typically marked with comments like `// Client related` or `// FINISHME:` (the project's TODO marker).
- **Settings/UI strings**: user-facing text goes in `core/assets/bundles/bundle.properties`; settings toggles are added in `ui/dialogs/SettingsMenuDialog.java`; keybinds in `input/Binding.java`.
- **Tests**: `tests/src/test/java` holds both Java and Kotlin tests (`client/` for client-specific: packets, TLS, signatures, encoders).

## Conventions

- Code style: Mindustry style (IntelliJ scheme at `.github/Mindustry-CodeStyle-IJ.xml`) — no spaces before braces in Java (`if(x){`), wildcard imports, Arc collections (`Seq`, `ObjectMap`, ...) instead of `java.util`.
- PRs must follow upstream Mindustry's contribution guidelines and AI policy (see `.github/pull_request_template.md`) and be tested in-game.
