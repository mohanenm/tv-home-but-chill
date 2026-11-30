---
name: google-tv-debloat
description: Debloat a Google TV or Android TV over adb and install the tv-home-but-chill home screen. Use when someone wants to remove ads, trackers, or preinstalled apps from their TV, or replace its home screen.
---

# Debloat a Google TV and install a quiet home screen

Work from the root of the tv-home-but-chill repo. Every change on the TV is reversible: packages get disabled, never uninstalled.

## 1. Connect

1. Ask the person to turn on Developer options (Settings > System > About, click the build number seven times), then USB debugging in Settings > System > Developer options.
2. Ask for the TV's IP address (Settings > Network & Internet > their network).
3. Check that adb exists. If it doesn't, install it (`brew install android-platform-tools` on a Mac).
4. Run `adb connect <ip>:5555`. "failed to authenticate" usually just means the TV is showing an approval prompt. Ask them to accept it with "Always allow" checked, then confirm with `adb devices`.
5. If the connection is refused, the TV probably wants Wireless debugging instead: run `adb pair <ip>:<pair-port>` with the code shown on the TV, then `adb connect <ip>:<port>`.

## 2. Read the TV's package list

```
cd debloat
./tv-debloat.sh dump
```

This writes `tv-dump/all.txt`. If `lists/` already has a file for this model, use it as a starting point.

## 3. Sort the packages

Put each package into one of three groups, and show the person the groups before you disable anything.

Never disable:
- anything starting with `android` or `com.android.` that runs the system: `systemui`, `settings`, `providers`, `bluetooth`, `wifi`, `networkstack`, `inputdevices`, `permissioncontroller`, `packageinstaller`
- Google Play services (`com.google.android.gms`, `gsf`), the Play Store (`com.android.vending`), WebView
- setup (`tungsten.setupwraith`, `setupwizard`), the remote's pairing and button services, HDMI/CEC and TV input services, the keyboard
- the TV maker's core system apps (for TCL: `com.tcl.tv`, `com.tcl.tvinput`, `com.tcl.systemserver`, `com.tcl.globalkeyoverlay`, `com.tcl.tcl_bt_rcu_service`)
- the art app on art TVs (TCL: `com.tcl.exhibit`)
- the stock launcher (`com.google.android.apps.tv.launcherx` or `com.google.android.tvlauncher`), ever. On Google TV, disabling it makes setupwraith take over Home and relaunch itself in a loop, which freezes the TV until the launcher is re-enabled

Usually safe:
- the maker's ad channels, promo messages, logging, store demo, manual, hotel mode
- preinstalled ad-supported streaming apps the person doesn't use (The Roku Channel, Xumo, Pluto, Tubi, Sling)
- Play Games, YouTube TV, the feedback app, printing, Google's auto-installer (`android.autoinstalls.config.google.gtvpai`)

Ask first:
- Google Assistant (`com.google.android.katniss`): disabling it is the biggest privacy win, but voice search stops working
- Ambient Mode (`com.google.android.apps.tv.dreamx`), Chromecast built-in (`apps.mediashell`), AirPlay
- paid streaming apps

Anything you can't identify goes in "ask first". Don't guess.

Write the agreed list to `lists/<model>.txt`, one package per line, with a short `#` comment on each.

## 4. Disable

```
./tv-debloat.sh disable lists/<model>.txt
adb reboot
```

The script refuses to touch protected packages and logs everything it disables. `./tv-debloat.sh restore` puts it all back.

After the reboot, ask the person to check that the remote, HDMI inputs, Settings, and (on art TVs) art mode all still work.

## 5. Install the home screen

```
cd ../launcher
./build.sh install
```

`build.sh install` also handles the Home button. It tries to set the app as the default Home; when the TV refuses (Google TV usually does), it turns on the app's Home button helper, an accessibility service that only hears about the Google TV home screen. Tell the person it did that and that it shows up under Settings > Accessibility > Home button.

To check where Home goes: `adb shell cmd package resolve-activity --brief -a android.intent.action.MAIN -c android.intent.category.HOME`

Undo everything with `adb uninstall dev.tvhome`.

## Things that go wrong

- The TV lags and the remote stops responding after the Google launcher was disabled: that's the setupwraith loop. `adb shell pm enable com.google.android.apps.tv.launcherx` fixes it.
- Reminders never show: run `./build.sh install` again; it grants the overlay and usage-access permissions.
- `cmd role` subcommands differ between Android versions; don't rely on them to set Home.
