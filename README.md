# GoFile Images (native Android)

Java app built against the Android SDK without Gradle, Python, Kivy, or third-party Java dependencies. Android 10 (API 29) or newer. Saves authorized GoFile images into Pictures/GoFile with MediaStore. Password and optional account token are entered at runtime and are not stored. GoFile's API must authorize access; guest access may be unavailable. The previous Python implementation is preserved on the python-backup branch.

GitHub Actions builds and verifies a debug-signed APK. Each CI build generates a fresh debug signing key, so updating an existing installation may require uninstalling the previous debug version. No release signing key is committed. Device operation and live GoFile API compatibility require testing.
