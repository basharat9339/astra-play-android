# Astra Play for Android (private build project)

Developed by **Basharat Ahmad Hassan**.

This private repository builds the Astra Play Android app (APK) automatically on GitHub.
Every time you upload or change files, GitHub builds a new APK (about 5 minutes) and puts it under **Releases**.

- Works on Android 5.0 and newer: phones, tablets, Android TV boxes and Fire TV.
- `app/src/main/assets/web/`: the app's screens (same as the Windows app).
- `app/src/main/java/`: the Android part (built-in player support, proxy, TV remote, full screen).
- `app/astra-release.keystore`: the signing key. **Keep this repository private** and keep a backup of this file:
  every future update must be signed with the same key, or phones will refuse to update the app.
