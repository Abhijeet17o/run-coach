# Road to 10K

Run/walk interval timer with a training plan that fits your race distance and date. Sign in with Google to sync runs through Firebase.

- **Web app:** https://abhijeet17o.github.io/run-coach/
- **Android app:** download `run-coach.apk` from the [latest release](https://github.com/Abhijeet17o/run-coach/releases/tag/latest) on your phone and open it. Android asks once to allow installs from your browser. It keeps timing and beeping with the screen locked or another app open, and shows a notification with Pause and End.

The Android app is built from the same files by GitHub Actions on every push to `main` (see `.github/workflows/android.yml`). The native part is in `android/app/src/main/java`.

Data access is controlled by the Firestore rules (`firestore.rules` is a template; the live copy is in the Firebase console).
