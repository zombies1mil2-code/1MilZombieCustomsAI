# 1MilZombieCustomsAI (Integrated AI: Zombi — v6.0 Multimodal Android APK Project)

Standalone Kotlin + Jetpack Compose Android app branded as **1MilZombieCustomsAI** (`com.zombiecustoms.onemil.ai`) with integrated AI **Zombi**, **Multimodal Camera / Photo / PDF / Audio & Video Uploads**, cryptographic **Admin / Developer root login**, hardware-backed **AndroidKeyStore AES-256-GCM** secret vault, **Gemini 4 Carbon + High Thinking** live SSE streaming, and a **Raw HTTP Wire JSON Inspector**.

## New in v6.0 (Multimodal Media & Files API)
- **Camera Capture & Photo Gallery Picker:** Tap `+` next to the prompt bar to snap full-resolution camera photos (via AndroidX `FileProvider`) or attach multiple gallery images (`inlineData`).
- **PDFs, Spreadsheets, Code & Text Files:** Attach `.pdf`, `.csv`, `.json`, `.md`, `.py`, `.kt`, or text documents directly into Zombi turns.
- **Audio Clips & Video Uploads (`upload/v1beta/files`):** Automatically streams audio (`mp3`, `wav`, `m4a`, `ogg`), video (`mp4`, `mov`, `webm`), and files over 15 MB in 8 MB resumable chunks via the Gemini Files API (`X-Goog-Upload-Protocol: resumable`), polls processing status until `ACTIVE`, and binds `fileData.fileUri` to your prompt.

## Compile & Install the APK
1. Upload all unzipped files (including `.github/workflows/build-apk.yml`) to a GitHub repository.
2. Open **Actions -> Build 1MilZombieCustomsAI APK**, wait ~2–3 minutes, and download **`1MilZombieCustomsAI-debug-apk`**.
3. Unzip the artifact on your Android phone, tap **`1MilZombieCustomsAI-debug.apk`**, allow **Install unknown apps** for your file manager/browser if prompted, and tap **Install** (if Google Play Protect warns about an unverified developer debug key, tap **More details -> Install anyway**).
