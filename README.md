# tv-home-but-chill

A quiet home screen and a debloat script for Google TV, built on a TCL NXTFRAME art TV.

![Home screen](docs/home.png)

- No ads, no recommendations. The app has no internet permission.
- On TCL art TVs, an Art tile up front, and after five quiet minutes on the home screen the TV goes back to showing art.
- Your HDMI inputs as tiles.
- Pin the apps you use, hide the ones you don't.
- A bedtime reminder and a break reminder for when the TV has been on a while. Each can show a small card, ask a couple of questions before you keep watching, or turn the TV off after a 60-second countdown. Time spent showing art doesn't count.
- A script that turns off the TCL and Google extras that track viewing or push ads. Nothing gets uninstalled, and one command puts it all back.

The layout follows Apple's tvOS guidelines for margins, grid, type sizes, and focus.

## Reminders

Set a bedtime, a break reminder, or both. When it's time, you get a card in the corner, a few questions before you keep watching, or a 60-second countdown before the TV turns off.

<p>
  <img src="docs/reminder-sum.png" width="49%" alt="A quick sum to answer before you keep watching">
  <img src="docs/reminder-question.png" width="49%" alt="A yes or no check-in question: Is the kitchen clean?">
</p>

Two quick sums, then two honest questions. If the answers say you're fine, playback picks up where it was. If not, it suggests calling it, and you can still keep watching.

<img src="docs/reminder-card.png" width="49%" alt="The small reminder card in the corner">

## You'll need

- A Google TV or Android TV
- A Mac with [Homebrew](https://brew.sh), or Linux (see below)
- About 20 minutes

## 1. Connect to the TV

On the TV: Settings > System > About, click Android TV OS build seven times. Then Settings > System > Developer options, turn on USB debugging.

On the Mac:

```
brew install android-platform-tools
adb connect <tv-ip>:5555
```

Accept the prompt on the TV with "Always allow" checked. `adb devices` should list the TV as `device`.

## 2. Debloat (optional)

```
cd debloat
./tv-debloat.sh dump
./tv-debloat.sh disable lists/tcl-nxtframe.txt
adb reboot
```

`dump` saves the TV's package list to `tv-dump/all.txt`. Read the list file before running `disable`. Lines starting with `#` are skipped.

To undo: `./tv-debloat.sh restore`

## 3. Install the home screen

```
cd launcher
./build.sh install
```

The first run installs Java and the Android build tools through Homebrew (about 1 GB). After that it builds, installs, and takes care of the Home button:

- If the TV lets another app be the default Home, it sets that.
- It also turns on a small Home button helper, an accessibility service listed as "Home button". Google TV keeps Home for its own launcher, so when the Google TV home screen comes up, the helper switches to this one. The same helper is what lets a reminder turn the TV off. It only gets told when the Google TV launcher's windows change, and doesn't read what's on screen.

Don't disable the Google TV launcher. Google TV then starts its setup app as Home, over and over, and the TV becomes unusable until you turn the launcher back on.

To go back to the stock home screen: `adb uninstall dev.tvhome`

### Without building

Each release has a signed `tv-home-but-chill.apk`. Install it, then grant what the reminders and Home button need:

```
adb install -r tv-home-but-chill.apk
adb shell appops set dev.tvhome SYSTEM_ALERT_WINDOW allow
adb shell appops set dev.tvhome GET_USAGE_STATS allow
adb shell settings put secure enabled_accessibility_services dev.tvhome/dev.tvhome.HomeWatcher
adb shell settings put secure accessibility_enabled 1
```

The fourth line replaces any other accessibility services you have on. If you use one (TalkBack, for example), add it back separated by a colon.

## Using it

| Remote | Does |
|---|---|
| Arrows, select | Move, open |
| Hold select on an app | Add to top row, hide, unhide |
| Back | Jump to the first tile |
| Reminders (top right) | Bedtime, break reminder, what happens when it's time, and a "Try it now" |

With Settings > Accessibility > Remove animations on, nothing on the home screen moves.

### Your own buttons

Create `launcher/app/src/main/assets/local.js` (it's ignored by git) to add buttons next to Reminders:

```js
window.EXTRA_BUTTONS = [
  { label: "Lo-fi", sub: "Opens in YouTube", url: "https://www.youtube.com/watch?v=...", pkg: "com.google.android.youtube.tv" }
];
```

An `icon` field takes SVG markup if you want one. Rebuild with `./build.sh install`.

## Other TVs

The home screen works on any Android TV. The Art tile only shows up if TCL's T-Exhibition app is installed.

For the debloat list, start from `tv-dump/all.txt` and write your own in `lists/`. If you get one working for another model, send a pull request.

If you use Claude Code, open it in this folder and ask it to debloat your TV. The skill in `.claude/skills/google-tv-debloat/` walks it through connecting, sorting the package list, and installing.

## If something goes wrong

- `Bad CPU type in executable` during the build on an Apple Silicon Mac: run `softwareupdate --install-rosetta`, then build again.
- The Art tile is missing: check that `adb shell cmd package resolve-activity --brief com.tcl.exhibit` finds an activity.
- Art mode can't load its library after debloating: `adb shell pm enable com.tcl.usercenter`.
- Reminders don't appear, or "turn the TV off" asks questions instead: run `./build.sh install` again. It grants what they need.
- Home goes to the Google TV screen and stays there: check Settings > Accessibility > Home button is on. Force-stopping the app in Settings turns it off; run `./build.sh install` again.
- On Android 11, the Google TV screen can show for a few seconds before this one appears. Android limits apps starting right after Home is pressed; newer versions don't.

## Building on Linux

Set `ANDROID_HOME` to an Android SDK with `cmdline-tools`, put JDK 17 or newer on your PATH, and run `./build.sh`.

## What's where

- `launcher/app/src/main/assets/index.html` is the whole interface: one page, no frameworks.
- `MainActivity.java` lists apps and inputs and opens them. `Reminders.java` and `Nudge.java` are the reminders. `HomeWatcher.java` is the Home button helper.
- The font is [Atkinson Hyperlegible Next](https://github.com/googlefonts/atkinson-hyperlegible-next) (OFL), made for reading at a distance.

## License

MIT
