# Astra Play TV (private build project)

Developed by **Basharat Ahmad Hassan**.

The TV-box edition of Astra Play, tuned for the **Xiaomi Mi TV Box S Gen 3** (also works on other Android TV / Google TV boxes and Fire TV).
The phone app stays in the separate `astra-play-android` repository.

Every time you upload or change files, GitHub builds a new APK (about 5 minutes) and puts it under **Releases** as `Astra-Play-TV-1.4.2.apk`.

## What is different from the phone app
- Installs as a separate app, **Astra Play TV** (`com.basharat.astraplay.tv`), so it can sit next to the phone version.
- Remote-control fix: after watching or switching channels in the player, the cursor comes back to the channel you were on, instead of jumping to "All channels".
- Live TV remote paths: Up/Down move through channels, Left goes to categories, Right goes to Watch, CH+/CH- or Page Up/Down jump 8 channels.
- Big, bright cursor and a "now playing" marker in the channel list; larger "selected channel" panel.
- Lighter graphics for the TV box (no live blur effects).

## Keep safe
`app/astra-release.keystore` is the signing key. **Keep this repository private** and keep a backup of this file.
