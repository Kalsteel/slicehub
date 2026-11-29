#!/usr/bin/env python3
"""Adds SliceHub (model browser + downloader) on top of an OrcaSlicer-Mobile checkout.

Usage: python3 apply.py <path-to-OrcaSlicer-Mobile> <path-to-overlay>
Every edit checks that its anchor exists, so a changed upstream fails loudly instead of silently.
"""
import re
import shutil
import sys
from pathlib import Path

APP_ID = "com.slicehub.mobile"
APP_NAME = "SliceHub"

repo = Path(sys.argv[1]).resolve()
overlay = Path(sys.argv[2]).resolve()
app = repo / "app"
main = app / "src" / "main"


def edit(path: Path, fn):
    text = path.read_text(encoding="utf-8")
    new = fn(text)
    if new == text:
        sys.exit(f"apply.py: nothing changed in {path} - upstream layout differs, update the patch")
    path.write_text(new, encoding="utf-8")
    print(f"patched {path.relative_to(repo)}")


def must_sub(pattern, repl, text, flags=0, what=""):
    new, n = re.subn(pattern, repl, text, count=1, flags=flags)
    if n != 1:
        sys.exit(f"apply.py: anchor not found: {what or pattern}")
    return new


# 1. Java sources
dst = main / "java" / "ru" / "ytkab0bp" / "slicebeam" / "hub"
dst.mkdir(parents=True, exist_ok=True)
for f in (overlay / "java" / "ru" / "ytkab0bp" / "slicebeam" / "hub").glob("*.java"):
    shutil.copy2(f, dst / f.name)
    print(f"added {(dst / f.name).relative_to(repo)}")

# 1b. Screens (HTML/CSS) and icon resources
for src_root, dst_root in ((overlay / "assets", main / "assets"), (overlay / "res", main / "res")):
    for f in src_root.rglob("*"):
        if f.is_file():
            target = dst_root / f.relative_to(src_root)
            target.parent.mkdir(parents=True, exist_ok=True)
            shutil.copy2(f, target)
            print(f"added {target.relative_to(repo)}")
if not (main / "res" / "mipmap-xxxhdpi" / "slicehub_icon.png").exists():
    sys.exit("apply.py: icon PNGs missing - build.sh renders them from overlay/icon/slicehub_icon.svg")

# 2. Manifest: SliceHub becomes the launcher, plus share targets and the browser screen
HUB_ACTIVITIES = '''<activity android:name=".SetupActivity" android:exported="true"/>
        <activity
            android:name=".hub.HubActivity"
            android:label="@string/AppName"
            android:launchMode="singleTop"
            android:exported="true"
            android:windowSoftInputMode="adjustResize"
            android:theme="@android:style/Theme.DeviceDefault.NoActionBar">
            <intent-filter>
                <action android:name="android.intent.action.MAIN" />
                <category android:name="android.intent.category.LAUNCHER" />
            </intent-filter>
            <intent-filter android:label="Open in SliceHub">
                <action android:name="android.intent.action.SEND" />
                <category android:name="android.intent.category.DEFAULT" />
                <data android:mimeType="text/plain" />
            </intent-filter>
            <intent-filter android:label="Slice in SliceHub">
                <action android:name="android.intent.action.SEND" />
                <category android:name="android.intent.category.DEFAULT" />
                <data android:mimeType="application/*" />
                <data android:mimeType="model/*" />
            </intent-filter>
        </activity>
        <activity
            android:name=".hub.UnifiedSearchActivity"
            android:exported="false"
            android:configChanges="orientation|screenSize|screenLayout|smallestScreenSize|keyboardHidden|uiMode"
            android:windowSoftInputMode="adjustResize"
            android:theme="@android:style/Theme.DeviceDefault.NoActionBar"/>
        <activity
            android:name=".hub.HubBrowserActivity"
            android:exported="false"
            android:configChanges="orientation|screenSize|screenLayout|smallestScreenSize|keyboardHidden|uiMode"
            android:windowSoftInputMode="adjustResize"
            android:theme="@android:style/Theme.DeviceDefault.NoActionBar"/>'''

edit(main / "AndroidManifest.xml", lambda t: must_sub(
    r'<activity\s+android:name="\.SetupActivity"\s+android:exported="true"\s*>\s*<intent-filter>\s*'
    r'<action\s+android:name="android\.intent\.action\.MAIN"\s*/>\s*'
    r'<category\s+android:name="android\.intent\.category\.LAUNCHER"\s*/>\s*</intent-filter>\s*</activity>',
    lambda m: HUB_ACTIVITIES, t, what="SetupActivity launcher block"))

# 2b. App icon: SliceHub's own icon instead of OrcaSlicer's
edit(main / "AndroidManifest.xml", lambda t: must_sub(
    r'android:icon="@mipmap/icon"',
    'android:icon="@mipmap/slicehub_icon"\n        android:roundIcon="@mipmap/slicehub_icon_round"', t, what="application icon"))

# 3. FileProvider: also share the downloaded-models folder
edit(main / "res" / "xml" / "provider_paths.xml", lambda t: must_sub(
    r'(<cache-path[^>]*/>)', r'\1\n    <files-path name="hub" path="hub_models/" />', t, what="cache-path"))

# 4. Strings: app name and the new File menu entry
def strings(t):
    t = must_sub(r'<string name="AppName"([^>]*)>[^<]*</string>',
                 lambda m: f'<string name="AppName"{m.group(1)}>{APP_NAME}</string>', t, what="AppName")
    return must_sub(r'</resources>\s*$',
                    '    <string name="MenuFileFindModels">Find models online</string>\n</resources>\n', t, what="</resources>")
edit(main / "res" / "values" / "strings.xml", strings)

ru = main / "res" / "values-ru" / "strings.xml"
if ru.exists():
    edit(ru, lambda t: must_sub(r'</resources>\s*$',
                                '    <string name="MenuFileFindModels">Найти модели онлайн</string>\n</resources>\n', t, what="ru </resources>"))

# 5. Slicer File menu: "Find models online" right under "Open model"
FIND_ITEM = '''new BedMenuItem(R.string.MenuFileFindModels, R.drawable.cloud_plus_outline_28).onClick(v -> {
                    v.getContext().startActivity(new Intent(v.getContext(), ru.ytkab0bp.slicebeam.hub.HubActivity.class));
                }),
                new BedMenuItem(R.string.MenuFileDelete,'''
edit(main / "java" / "ru" / "ytkab0bp" / "slicebeam" / "components" / "bed_menu" / "FileMenu.java",
     lambda t: must_sub(r'new BedMenuItem\(R\.string\.MenuFileDelete,', lambda m: FIND_ITEM, t, what="MenuFileDelete item"))

# 6. Gradle: own app id (installs next to OrcaSlicer Mobile), stable signing key, APK name
def gradle(t):
    t = must_sub(r'applicationId\s+"[^"]+"', f'applicationId "{APP_ID}"', t, what="applicationId")
    t = must_sub(r'(android\s*\{\n)', r'''\1    signingConfigs {
        slicehub {
            storeFile file('slicehub.keystore')
            storePassword 'slicehub'
            keyAlias 'slicehub'
            keyPassword 'slicehub'
        }
    }
    lint {
        checkReleaseBuilds false
        abortOnError false
    }
''', t, what="android {")
    t = must_sub(r'(release\s*\{\n)', r'\1            signingConfig signingConfigs.slicehub\n', t, what="release {")
    t = must_sub(r'"OrcaSlicerMobile_"\s*\+\s*commit\s*\+\s*"\.apk"', '"SliceHub_" + commit + ".apk"', t, what="outputFileName")
    return t
edit(app / "build.gradle", gradle)

shutil.copy2(overlay / "slicehub.keystore", app / "slicehub.keystore")
print("SliceHub changes applied.")
