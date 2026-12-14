# Third-Party Libraries & Attribution

This project (**饭价簿 / TakeoutOrderLab**) uses the following open-source libraries and SDKs:

- **Android SDK & AccessibilityService API** (Google LLC, Apache License 2.0)  
  Used for the Android UI, local storage, accessibility automation, and Android 14+ window screenshot API (`takeScreenshotOfWindow`).
- **Gradle & Android Gradle Plugin** (Gradle Inc. / Google LLC, Apache License 2.0)  
  Used for project builds and unit testing via Gradle Wrapper.
- **Google ML Kit Text Recognition v2 - Chinese** (`com.google.mlkit:text-recognition-chinese:16.0.1`, Google LLC, ML Kit Terms of Service)  
  Used in `app/src/bundledOcr` for on-device offline Chinese text recognition and bounding-box extraction.
- **JUnit 4** (`junit:junit:4.13.2`, JUnit Team, Eclipse Public License 1.0)  
  Used for local unit tests under `app/src/test`.

## Visual Assets

- UI styles, shapes (`GradientDrawable`), and fallback dish placeholders (`DishImageStore.createPlaceholderBitmap`) are rendered programmatically in Java without external icon packs or third-party image files.
- Runtime dish thumbnails are cropped locally on the device from user-authorized order/checkout screens and stored inside app-private storage.
