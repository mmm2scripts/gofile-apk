[app]
title = GoFile Images
package.name = gofileimages
package.domain = org.gofiletools
source.dir = .
source.include_exts = py,png,jpg,kv,atlas
version = 1.0
requirements = python3==3.14.2,hostpython3==3.14.2,kivy==2.3.2,requests,charset-normalizer==3.3.2,urllib3,chardet,idna,certifi
orientation = portrait
fullscreen = 0
android.permissions = INTERNET,WRITE_EXTERNAL_STORAGE
android.api = 33
android.minapi = 24
android.archs = arm64-v8a
android.accept_sdk_license = True

[buildozer]
log_level = 2
warn_on_root = 1
