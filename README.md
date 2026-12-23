![Logo](foo.png)

[![Release Update](../../actions/workflows/release.yml/badge.svg)](../../actions/workflows/release.yml)
[![Tests](../../actions/workflows/tests.yml/badge.svg?branch=v8)](../../actions/workflows/tests.yml)
[![Discord](https://img.shields.io/discord/741710208501547161.svg?logo=discord&logoColor=white&logoWidth=20&labelColor=7289DA&label=Discord&color=17cf48)](https://discord.gg/yp9ZW7j)

Null Client is a fork of [Mindustry](https://github.com/Anuken/Mindustry), based on the [mindustry-antigrief client](https://github.com/mindustry-antigrief/mindustry-client).

# Installing
Download `desktop.jar` from the [latest release](../../releases/latest) and run it with Java 25 or newer. If there is no release yet, [build it yourself](#building). The client checks this repository for new releases and offers to install them.

## [Changelog](./core/assets/changelog)
## [Development Builds](../../actions/workflows/tests.yml)
## Steam
### Windows
There are 2 methods to install the client on steam for windows.
#### Single Command Installer
Run this command in a CMD window [**as admin**](https://www.howtogeek.com/howto/windows-vista/run-a-command-as-administrator-from-the-windows-vista-run-box/) (replace the path if needed): `cd /d "C:\Program Files (x86)\Steam\steamapps\common\Mindustry" && del Mindustry.exe && mklink Mindustry.exe C:\Windows\System32\cmd.exe && curl -L -o jre\client.jar https://github.com/ThanapatFungpharit/mindustry-client/releases/latest/download/desktop.jar && echo Done!` then [set the game's launch options](https://support.steampowered.com/kb_article.php?ref=1040-JWMT-2947) to `/c java -jar "%cd%\jre\client.jar"`
#### Semi Automated Install
1. [Download](../../releases/latest/download/desktop.jar) the `desktop.jar` file from the latest release.
2. [Download](./steam_appid.txt) the `steam_appid.txt` file and place it in the same folder as the jar.
3. Place the `desktop.jar` and `steam_appid.txt` in the same folder.
4. Ensure steam is running and you are logged in, double click the jar and it should then open the client on steam.
#### Manual Install
*Removed due to this no longer working correctly in v7+, may rewrite later.*

### Mac OS
1. [Download](../../releases/latest/download/desktop.jar) the `desktop.jar` file from the latest release.
1. Open the game install folder, right click the `Mindustry.app` file and click `Show Package Contents`.
1. Navigate to the `Resources` folder `Contents > Resources`.
1. Replace the `desktop.jar` with the one you just downloaded.
1. Launching the game should now start the client.
- To uninstall the client, delete the `desktop.jar` file in `Resources` as well as the `Mindustry` file in the `MacOS` folder. Start the game, accept the error and start it again.

### Linux
1. You are using linux, I'm sure you can figure this out yourself.

## Contributing

See [CONTRIBUTING](https://github.com/Anuken/Mindustry/blob/master/CONTRIBUTING.md) in the Mindustry repository for general code style and PR guidelines.

If you are a first-time contributor looking for features to implement or bugs to fix, see the issues tagged with 'candidate' [in the Mindustry-Suggestions repostiory](https://github.com/Anuken/Mindustry-Suggestions/issues?q=is%3Aissue%20state%3Aopen%20label%3Acandidate).

## Building

Every pushed commit is built automatically. The jar is attached to its [workflow run](../../actions/workflows/tests.yml) (downloading it requires a GitHub account).

If you'd rather compile on your own, follow these instructions.
First, make sure you have [JDK 25](https://adoptium.net/temurin/releases/?os=any&arch=any&version=25) installed. **Other JDK versions will not work.** The Mindcode compiler is a git submodule, so run `git submodule update --init --recursive` once after cloning. Open a terminal in the Mindustry directory and run the following commands:

### Windows

_Running:_ `gradlew desktop:run`  
_Building:_ `gradlew desktop:dist`  
_Sprite Packing:_ `gradlew tools:pack`

### Linux/Mac OS

_Running:_ `./gradlew desktop:run`  
_Building:_ `./gradlew desktop:dist`  
_Sprite Packing:_ `./gradlew tools:pack`

### Server

The client doesn't work as a server believe it or not.

### Android

1. Install the Android SDK [here.](https://developer.android.com/studio#command-tools) Make sure you're downloading the "Command line tools only", as Android Studio is not required.
2. In the unzipped Android SDK folder, find the cmdline-tools directory. Then create a folder inside of it called `latest` and put all of its contents into the newly created folder.
3. In the same directory run the command `sdkmanager --licenses` (or `./sdkmanager --licenses` if on linux/mac)
4. Set the `ANDROID_HOME` environment variable to point to your unzipped Android SDK directory.
5. Enable developer mode on your device/emulator. If you are on testing on a phone you can follow [these instructions](https://developer.android.com/studio/command-line/adb#Enabling), otherwise you need to google how to enable your emulator's developer mode specifically.
6. Run `gradlew android:assembleDebug` (or `./gradlew` if on linux/mac). This will create an unsigned APK in `android/build/outputs/apk`.

To debug the application on a connected device/emulator, run `gradlew android:installDebug android:run`.

### Troubleshooting

#### Permission Denied

If the terminal returns `Permission denied` or `Command not found` on Mac/Linux, run `chmod +x ./gradlew` before running `./gradlew`. *This is a one-time procedure.*

#### Where is the `mindustry.gen` package?

As the name implies, `mindustry.gen` is generated *at build time* based on other code. You will not find source code for this package in the repository, and it should not be edited by hand.

The following is a non-exhaustive list of the "source" of generated code in `mindustry.gen`:

- `Call`, `*Packet` classes: Generated from methods marked with `@Remote`.
- All entity classes (`Unit`, `EffectState`, `Posc`, etc): Generated from component classes in the `mindustry.entities.comp` package, and combined using definitions in `mindustry.content.UnitTypes`.
- `Sounds`, `Musics`, `Tex`, `Icon`, etc: Generated based on files in the respective asset folders.

---

Gradle may take up to several minutes to download files. Be patient. <br>
After building, the output .JAR file should be in `/desktop/build/libs/Mindustry.jar`

## Feature Requests

Please post feature requests and bug reports in the [discord](https://discord.gg/yp9ZW7j)

## AI

- Mindustry does not and **will never** contain art, music, sounds, icons or other assets generated by AI.
- The same applies to any base writing in the game (`bundle.properties`).
    - There have historically been a few user-submitted *translation* PRs that used AI (as well as terrible machine-translated ones before mainstream LLMs existed), but they are frowned upon.
    - AI can be used to check work, but don't use it for translations verbatim, as it is usually awful and lacking context.
    - I cannot personally verify the quality or amount of machine-translated content in a translation bundle, since I don't speak every language.
- Pull requests with AI-generated code are **not accepted**.
- Mindustry **does** contain code written with AI, particularly in tests.
