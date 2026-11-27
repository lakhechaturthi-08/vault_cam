# CloakLens — Private Camera, Video Recorder & Encrypted Vault

CloakLens is a privacy-first camera, video recorder, and encrypted gallery that runs on **both your laptop and your Android phone**. Photos and videos captured or imported inside CloakLens are encrypted with **AES-256-GCM** and stored exclusively in **private app storage**, so they **never appear in your phone Gallery, Windows Pictures, or Google Photos**.

This repository contains:
1. **`web-app/`** — Cross-platform installable PWA for **Laptop (Windows/macOS/Linux)** & **Android Phone** (WebCrypto AES-256-GCM + IndexedDB + MediaRecorder + WebAuthn biometrics + Service Worker).
2. **`android-app/`** — Native Android Kotlin + Jetpack Compose + CameraX app (`ImageCapture` + `VideoCapture`, Android Keystore AES-256-GCM `EncryptedFile`, `.nomedia` isolation, `FLAG_SECURE`, `BiometricPrompt`).
3. **`start-cloaklens.py` / `Start CloakLens.bat`** — One-click local launcher for your laptop.

---

## Key Features (Photos & Videos)

- **Zero System Gallery or Cloud Leakage**:
  - **Web App (`web-app/`)**: Photos & videos are encrypted in RAM and stored inside browser-isolated IndexedDB (`CloakLensDB`). Nothing touches `DCIM/`, `Pictures/`, `Movies/`, or Google Photos.
  - **Native Android (`android-app/`)**: Photos & videos are encrypted (`EncryptedFile`) into `context.filesDir/vault_media/` with `.nomedia` files and `android:allowBackup="false"`. Temp video files created during recording/playback live inside private `cacheDir` and are wiped immediately on close, lock, and app exit.
- **In-App Private Camera & Video Recorder**:
  - Switch seamlessly between **Photo** and **Video** modes.
  - **Video**: Audio mic toggle, live `REC` timer, pause/resume, automatic encrypted thumbnail generation, and built-in private video player.
  - **Photo**: Self-timer (3s/5s), rule-of-thirds grid, zoom slider, torch/flash (when supported), camera flip (phone) & webcam selector (laptop), plus EXIF metadata stripping.
- **Personal Access Lock**:
  - First-run **PIN Setup Wizard** (4–6 digits, PBKDF2-SHA256) so only you can open your vault.
  - Optional **Fingerprint / Face Unlock / Windows Hello** biometrics and configurable **Auto-Lock** (immediately on background, 30s, 2m, or manual), plus screenshot blocking (`FLAG_SECURE`) on native Android.
- **Cross-Device Encrypted Transfer (`.cloak` v2)**:
  - Export a password-encrypted `.cloak` bundle containing your photos, videos, notes, favorites, and albums from your phone and restore it on your laptop (or vice versa) without ever saving unencrypted media outside the app.

---

## 1. Running on Your Laptop (Windows / macOS / Linux)

1. Double-click **`Start CloakLens.bat`** (or run `python start-cloaklens.py` in this folder).
2. Your browser will open `http://localhost:8080`.
3. Click **`⬇ Install App`** in the top header (or Chrome/Edge's address-bar install icon) to install CloakLens as a standalone desktop app on your laptop.
4. Laptop conveniences: type your PIN on your physical keyboard, drag & drop photos/videos onto the window to encrypt & import, use `Space` in camera to shoot/record, `ArrowLeft`/`ArrowRight` in viewer, `F` to favorite, `L` to lock, `Esc` to close.

---

## 2. Running on Your Android Phone

### Option A: Installable Cross-Platform App (`web-app/` — Instant, No Android Studio Needed)
> **Important:** Android Chrome requires **HTTPS** (or `localhost` via USB port-forwarding) for Camera, Microphone, AES-GCM WebCrypto, WebAuthn biometrics, and Home Screen app installation. **Zero user photos or videos ever leave your phone** — the host only serves the app shell.

- **Via Free HTTPS Hosting (recommended for everyday phone use):**
  1. Upload the `web-app/` folder to **Netlify Drop** (`https://app.netlify.com/drop`), **Cloudflare Pages**, or **GitHub Pages**.
  2. Open that `https://...` URL in Chrome on your Android phone (and optionally on your laptop too).
  3. Tap **⬇ Install App** (or Chrome menu **⋮ → Install app / Add to Home screen**).
- **Via USB from Laptop (for local testing):**
  1. Start `python start-cloaklens.py` on your laptop.
  2. Connect your phone via USB with USB Debugging enabled and run:
     ```bash
     adb reverse tcp:8080 tcp:8080
     ```
  3. Open `http://localhost:8080` in Chrome on your Android phone and install.

### Option B: Native Android APK (`android-app/`)
Because Android Studio / JDK / Android SDK are not installed on this PC yet:
1. Install **Android Studio** (Ladybug or newer) on Windows.
2. Open the `android-app/` folder in Android Studio and let Gradle sync (`Gradle 8.9`, `AGP 8.7.2`, `compileSdk 35`).
3. Connect your Android phone with **USB Debugging** enabled, then click **Run ▶** or **Build > Build Bundle(s) / APK(s) > Build APK(s)**.
