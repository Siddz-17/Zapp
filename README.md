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

## Releases and updates

[Get the latest Zapp release](https://github.com/Siddz-17/Zapp/releases/latest). Use Zapp-android.apk on Android, the DMG for your Mac processor, or Zapp-Windows.exe on Windows.

Every successful build from main publishes a versioned release. Version 1.0 has no updater and needs a one-time upgrade. An older Android APK signed with another key cannot be updated in place. Removing it clears Zapp settings and device identity.

- Desktop checks at startup and every 15 minutes, verifies the signed release manifest and installer digest, and applies a downloaded update on quit. The Mac app needs a writable installation folder.
- Android checks on launch and schedules periodic checks when online. Android may delay background jobs. Allow notifications for alerts. Tap Update and approve the Android installer. Zapp verifies the package name, version and signing certificate before opening the installer.
- Release signing uses GitHub Actions secrets `ZAPP_ANDROID_STORE` (base64 PKCS12, alias zapp), `ZAPP_ANDROID_PASSWORD` and `ZAPP_UPDATE_KEY` (Ed25519 PEM matching desktop/src/update-public.pem). Preserve these secrets and restrict write access to main. Local builds use a debug key.

### First run
- **Android**: install the APK and allow "install unknown apps" when asked. Open Zapp. It's discoverable while it's open.
- **Mac**: open the .dmg and drag Zapp into Applications. The build is unsigned, so the first time **right-click → Open**. Allow "find devices on your local network". Zapp lives in the **menu bar** (⚡).
- **Windows**: run the installer. SmartScreen will warn about an unsigned app: **More info → Run anyway**. When Windows Firewall asks, allow **Private networks**. Zapp lives in the **system tray**.

Keep the phone and computer on the same Wi-Fi. Guest networks and some office networks block devices from seeing each other.

## Using it

**Quick share from other Android apps**. Tap your computer in Zapp to remember it, or use Connect. Next time select items in Photos, Files or another app and choose **Share → Zapp**. Allow notifications. Zapp returns to the previous app. Wait for the destination prompt, then flick within 20 seconds or tap Send in the notification. You can cancel there too. Quick share prepares files before the flick and only targets the last successful computer. To switch, tap another computer in the full app. Without notification access or a gyroscope, use the full screen. The computer must be running Zapp on the same trusted Wi-Fi network.

**Phone → computer**: open Zapp on the phone and pick photos, files or a link. Tap your computer, then swipe the paper up (or flick your wrist). On the computer, accept the card that pops up. Tick *Always accept* to skip that step next time.

**Computer → phone**: click the tray/menu-bar icon → *Send to a device…*, drop files in (on Mac you can also drop them onto the menu-bar icon), pick the phone and drag the paper up. Keep Zapp open on the phone.

Where things land:

| | Mac / Windows | Android |
|---|---|---|
| Incoming photos | `Downloads/Zappy/<batch>` | `Pictures/Zappy/<batch>` |
| Other files | `Downloads/Zapp` by default (changeable in the tray menu) | Videos → `Movies/Zapp`, others → `Download/Zapp` |
| Links | open in your browser (or copied, in clipboard mode) | open in your browser |
| Text | copied to clipboard | copied to clipboard |

Each incoming photo transfer gets a new dated folder. Sending leaves the originals in place and creates no extra copy on the sending device.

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
- For no-warning installs on Mac/Windows you need an Apple Developer ID (signing + notarization) and a Windows code-signing certificate. electron-builder picks them up from environment variables.
- Zapp is an independent project inspired by the idea of flick-to-share. It is not affiliated with Flik or Apple.

### If the other device is missing

Open the desktop window. Under **Ready to receive**, use **Zappy photos** for incoming photos or **Files** for other files. On the same private Wi-Fi, tap **Connect** on Android and enter the displayed address including the port. Both devices can then find each other without multicast. If your computer changes networks, you may need to enter the new address. A guest network that blocks device-to-device traffic will still prevent transfers.

For laptop-to-phone transfers, tap **Receive in background** on Android and allow notifications. Tap an incoming notification to review the offer. Stop the receiver from its notification. For fewer prompts on a trusted private network, enable **Always accept** on the receiving device during the first transfer. Device IDs are not authenticated. Keep this off on shared or public networks.
