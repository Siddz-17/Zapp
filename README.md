# Zapp ⚡

Flick photos, videos, files and links between your Android phone and your Mac or Windows PC.
Everything goes straight over your Wi-Fi: no cloud, no account, and files arrive as untouched originals.

- **Android app**: pick up to 100 items (or use *Share → Zapp* from any app), choose your computer, then swipe the paper up or **flick your wrist**.
- **Mac & Windows app**: arrivals fly onto your screen as **floating papers**. Drag one out to the Desktop or a folder, click to open, or browse a stack as a card ribbon and save it as a folder. You can also send from the computer to your phone, or to another computer.

```
android/   Kotlin + Jetpack Compose app
desktop/   Electron app for macOS and Windows (one codebase)
PROTOCOL.md  how devices find each other and transfer (mDNS + HTTP, SHA-256 verified)
```

## Get the apps (easiest: let GitHub build them)

1. Create a new GitHub repo and push this folder to it:
   ```bash
   cd zapp
   git init && git add . && git commit -m "Zapp 1.0"
   git branch -M main
   git remote add origin https://github.com/Karthik0809/zapp.git
   git push -u origin main
   ```
2. Open the repo's **Actions** tab. The *Build Zapp* workflow builds three things, which appear as artifacts when it finishes (about 10 minutes):
   - `Zapp-android`: **Zapp-android.apk**
   - `Zapp-macOS`: **Zapp-1.0.0-arm64.dmg** and **Zapp-1.0.0.dmg** (Intel)
   - `Zapp-Windows`: **Zapp Setup 1.0.0.exe**
3. To get a proper downloadable release, tag it with `git tag v1.0.0 && git push --tags`. The workflow then attaches all installers to a GitHub Release.

### First run
- **Android**: install the APK and allow "install unknown apps" when asked. Open Zapp. It's discoverable while it's open.
- **Mac**: open the .dmg and drag Zapp into Applications. The build is unsigned, so the first time **right-click → Open**. Allow "find devices on your local network". Zapp lives in the **menu bar** (⚡).
- **Windows**: run the installer. SmartScreen will warn about an unsigned app: **More info → Run anyway**. When Windows Firewall asks, allow **Private networks**. Zapp lives in the **system tray**.

Keep the phone and computer on the same Wi-Fi. Guest networks and some office networks block devices from seeing each other.

## Using it
**Phone → computer**: open Zapp on the phone and pick photos, files or a link. Tap your computer, then swipe the paper up (or flick your wrist). On the computer, accept the card that pops up. Tick *Always accept* to skip that step next time.

**Computer → phone**: click the tray/menu-bar icon → *Send to a device…*, drop files in (on Mac you can also drop them onto the menu-bar icon), pick the phone and drag the paper up. Keep Zapp open on the phone.

Where things land:

| | Mac / Windows | Android |
|---|---|---|
| Files | `Downloads/Zapp` (changeable in the tray menu) | Photos → `Pictures/Zapp`, videos → `Movies/Zapp`, others → `Download/Zapp` |
| Links | open in your browser (or copied, in clipboard mode) | open in your browser |
| Text | copied to clipboard | copied to clipboard |

The tray menu also has *Copy to clipboard* mode (images go straight to your clipboard), *Open at login* and *Forget trusted devices*.

## Developing

Desktop (Node 20+):
```bash
cd desktop
npm install
npm start        # runs the app
npm test         # protocol tests: accept/decline/timeout/trust, hash checks, path safety
```

Android: open `android/` in Android Studio (Ladybug or newer) and press Run, or build from the command line with `./gradlew assembleDebug`.

## How it works
Every device runs a tiny HTTP server and advertises it as `_zapp._tcp` over mDNS (Bonjour). The sender hashes each original first, then offers the list. The receiver asks you, streams each file to a temporary file, checks size and SHA-256, and only then moves it into place. Details are in [PROTOCOL.md](PROTOCOL.md).

## Known limits & next steps
- Transfers use plain HTTP on your local network, protected by a per-session token and your accept step. **TLS with pinned device keys** is the next upgrade.
- The phone receives only while Zapp is open; a foreground service would allow background receiving.
- The Android build is signed with a debug key so it installs right away. For the Play Store, add your own keystore in `android/app/build.gradle.kts`.
- For no-warning installs on Mac/Windows you need an Apple Developer ID (signing + notarization) and a Windows code-signing certificate. electron-builder picks them up from environment variables.
- Zapp is an independent project inspired by the idea of flick-to-share. It is not affiliated with Flik or Apple.
