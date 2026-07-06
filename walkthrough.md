# Walkthrough - Redesign Splash, Attendance, Calendar, Login, Dashboard and Leave Team Leader Feature

We have successfully redesigned the core pages (Splash, Attendance, Calendar, Login, Dashboard) to match the Flutter app, implemented the Team Leader leave email integration, updated the leave count logic to start from July 2026, optimized the call logs database listeners to prevent high billing, and configured the Flutter app for seamless Google Play Store migration/release.

## Key Accomplishments

### 1. Brand Logo Fit Fix
- **The Issue:** The logo on the native login page (`LoginPage.kt`) was enclosed inside a circular clipping `Box`, which cropped the left/right parts of the rectangular logo image.
- **The Fix:** Removed the circular clipping and container background, replacing it with a clean `Image` scaling using `ContentScale.Fit` that matches the contain-fit behavior of the Flutter app.

### 2. Mascot Removal from Splash Screens
- **The Issue:** The mascot with a ball on the splash screen was inconsistent and looked dated.
- **The Fix:**
  - **Native (`activity_splash.xml`):** Set the `splashMascot` ImageView to invisible with a transparent drawable source, maintaining layout spacing constraints and preventing Kotlin NullPointerExceptions.
  - **Flutter (`splash_screen.dart`):** Replaced the mascot `AnimatedBuilder` with a simple 250px high spacer widget. Both apps now display identical, clean splash screens with only the brand logo and name.

### 3. Floating Milky-White App Drawer in Flutter
- **The Issue:** The native app uses a custom premium floating drawer layout with a margin-spaced off-white card look and header background image, while Flutter was using a standard drawer layout.
- **The Fix:**
  - Customized Flutter's `Drawer` container inside `main_screen.dart` to have margins (`fromLTRB(10, 12, 10, 12)`), rounded corners (24), a milky-white `LinearGradient` background (`#FAFAF7` to `#F0EEE8`), and a shadows layout.
  - Set the header to crop-fit `adyapan_navheader1.png` at height 120, matching `nav_header.xml` in native.
  - Added Privacy Policy and Copyright text footer overlays.
  - Included a functional 'Logout' button with a confirmation dialog.

### 4. Database Quota & Cost Optimization (RTDB Downloads)
- **Goal:** Fix high Firebase Realtime Database usage/downloads (which exceeded the daily 360MB quota and cost ₹82.12).
- **The Fix:**
  - **Flutter (`admin_provider.dart`):** Replaced the real-time `.onValue.listen()` call with a one-time `.get()` fetch inside `loadData()`.
  - **Native (`AdminViewModel.kt`):** Replaced `callRecordsRef.addValueEventListener(...)` with a one-time `callRecordsRef.get().addOnSuccessListener(...)` fetch.

### 5. Flutter Release / Migration Configuration
- **Goal:** Configure the Flutter project so that it can be compiled into a production `.aab` file and uploaded directly to the Google Play Store as an update replacing the native app.
- **Package name matching:**
  - Modified the namespace and `applicationId` inside `android/app/build.gradle.kts` to `"com.adyapan.leaddialer"`.
  - Renamed the Kotlin source packages directory path to `android/app/src/main/kotlin/com/adyapan/leaddialer`.
  - Updated the package declaration inside `MainActivity.kt` to `package com.adyapan.leaddialer`.
- **Version Code Incremented:**
  - Changed the version inside `pubspec.yaml` to `1.1.1+11` (Version Code `11`).

### 6. Leave Count Starting July 2026
- **Goal:** Start leave balances starting from **July 2026**. Each employee is credited 1 casual leave per month. If balance is insufficient, it converts to **"LOP"** (Loss of Pay).

### 7. Tuesday Weekly Off & Holiday Attendance Fix
- **Goal:** If an employee has attendance marked on a Weekly Off (Tuesday) or Holiday, the calendar and details sheet should display their actual attendance status rather than overriding it.

---

## Verification Results

### Native Android Project
- Run local check: `.\gradlew compileDebugKotlin`
  - **Result:** **BUILD SUCCESSFUL** with zero errors.

### Flutter Project
- Run local check: `flutter analyze`
  - **Result:** Static analysis completed successfully with **zero syntax errors**.
