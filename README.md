# thinlic-android

An unofficial ThinLinc client for Android phones and tablets, tuned for
foldables.

It connects to a ThinLinc server over SSH and shows your remote desktop
full screen, with touch gestures, a key bar and optional mouse and keyboard
support.

This project is not affiliated with Cendio AB. ThinLinc is a trademark of
Cendio AB.

## Features

- SSH login with password, host key check on first connect.
- Resumes your running ThinLinc session.
- The remote desktop follows the screen size, also when you fold or unfold
  the phone.
- Free zoom and pan. The desktop moves up when the soft keyboard opens.
- Touch gestures, Tight and JPEG encoding, a remote pointer drawn locally.
- Quality settings for slow links: colour depth, JPEG quality, compression,
  frame rate, and an Auto mode that adapts to the bandwidth.
- Clipboard sharing in both directions.

## Requirements

- Android 12 or newer.
- A ThinLinc server you can reach over SSH, with a session already running.
  Creating new sessions is not supported yet.

## Usage

Add your server with its address and user name, then tap Connect.

| Gesture | Action |
|---|---|
| Tap | Left click |
| Double tap | Double click |
| Long press | Right click |
| Double tap, then drag | Drag with the left button held |
| One finger drag | Pan the view |
| Pinch | Zoom |
| Two finger drag | Scroll |
| Two finger tap | Open the soft keyboard |
| Swipe in from the left edge | Open the toolbar |

The toolbar has the input modes, the soft keyboard, the key bar, one finger
scroll, fit to screen, display and quality settings, and disconnect.

### Input modes

- **Touch** (default): fingers only.
- **Mouse**: for a Bluetooth or USB mouse. Its buttons and wheel go straight
  to the desktop. When zoomed in, moving the pointer to an edge pans the view.
- **Mouse and keyboard**: as Mouse, and a physical keyboard types into the
  desktop without the soft keyboard. The key bar is hidden.

## Building

You need JDK 21 and the Android SDK.

```sh
./gradlew :app:assembleDebug     # app/build/outputs/apk/debug/
./gradlew test                   # unit tests
```

### Release build

The release build is shrunk with R8. To sign it, create
`keystore.properties` in the project root (it is ignored by git):

```properties
storeFile=/path/to/release.jks
storePassword=...
keyAlias=...
keyPassword=...
```

Then run:

```sh
./gradlew :app:assembleRelease   # app/build/outputs/apk/release/
```

Without `keystore.properties` the release APK is built unsigned.

## Project layout

- `app`: the Android app (Jetpack Compose).
- `protocol`: RFB (VNC) protocol and decoders, plain Kotlin.
- `transport`: SSH tunnel and the ThinLinc session manager, plain Kotlin.
- `probe`: a command line tool for testing against a real server.
- `touch`: an instrumentation helper that injects gestures on a device for
  testing.

## License

GNU General Public License v3.0. See [LICENSE](LICENSE).
