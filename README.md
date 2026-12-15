# RxPulse — Medical Prescription Reminder

Material You (Material 3 Expressive) Android app that reads scanned medical prescriptions (photo, gallery image, or PDF) and automatically schedules medication reminders with interactive **Taken / Snooze / Skip** notifications and seamless **GitHub Releases in-app OTA updates**.

## Key Features
- **Upload or Scan Prescriptions**: Capture via camera, pick a gallery image, upload a digital PDF prescription, or paste raw text.
- **Dual Extraction Engine**:
  - **On-Device ML Kit OCR + Clinical Rx Parser** (100% offline, instant): parses `1-0-1`, `1-1-1`, `0-0-1`, `OD`, `BD`/`BID`, `TDS`/`TID`, `QID`, `HS`/`QHS`, `Q6H`/`Q8H`/`Q12H`, `PRN`/`SOS`, meal timing (`before food`, `after food`, `empty stomach`), dosages (`mg`, `mcg`, `ml`, `IU`), and course durations (`x 5 days`, `for 2 weeks`).
  - **Optional Gemini AI Vision** (BYOK API key in Settings): decodes even messy handwritten doctor prescriptions with structured JSON output.
- **Automatic Medication Reminders**: Exact Android `AlarmManager` notifications with **Taken**, **Snooze**, and **Skip** actions directly from the notification shade, plus automatic reboot rescheduling.
- **Material You Expressive UI**: Dynamic wallpaper colors on Android 12+, System/Light/Dark mode switcher, animated daily adherence ring, and Pixel monochrome themed launcher icon.
- **Seamless In-App OTA Updates**: Auto-checks `prasanthgajula08/medical-prescription-reminder` GitHub Releases on launch with an in-app update banner, download progress bar, and one-tap install.

## Local Build & Publish
```bash
export JAVA_HOME="/Users/prasanthgajula/Library/Java/JavaVirtualMachines/jbr-17.0.12/Contents/Home"
./gradlew testReleaseUnitTest assembleRelease --build-cache --parallel
./scripts/publish-release.sh v1.0.0 "Initial release"
```
