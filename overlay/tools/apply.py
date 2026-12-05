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
            android:theme="@android:style/Theme.DeviceDefault.NoActionBar"/>
        <activity
            android:name=".hub.GcodePreviewActivity"
            android:label="G-code viewer"
            android:exported="true"
            android:configChanges="orientation|screenSize|screenLayout|smallestScreenSize|keyboardHidden|uiMode"
            android:theme="@android:style/Theme.DeviceDefault.NoActionBar">
            <intent-filter android:label="View in SliceHub">
                <action android:name="android.intent.action.VIEW" />
                <category android:name="android.intent.category.DEFAULT" />
                <data android:scheme="content" />
                <data android:scheme="file" />
                <data android:mimeType="text/x-gcode" />
                <data android:mimeType="text/x.gcode" />
                <data android:mimeType="application/x-gcode" />
            </intent-filter>
            <intent-filter android:label="View in SliceHub">
                <action android:name="android.intent.action.SEND" />
                <category android:name="android.intent.category.DEFAULT" />
                <data android:mimeType="text/x-gcode" />
                <data android:mimeType="text/x.gcode" />
                <data android:mimeType="application/x-gcode" />
            </intent-filter>
        </activity>'''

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

# 7. Slicing fix: with relative extrusion, OrcaSlicer needs "G92 E0" at each layer change.
#    OrcaSlicer Mobile strips it from before_layer_change_gcode when saving the profile for the
#    slicer, which makes many printers fail with "Relative extruder addressing requires resetting
#    the extruder position at each layer". Keep it for relative-E printers, and add it to
#    layer_change_gcode if the profile has it nowhere.
cfg_java = main / "java" / "ru" / "ytkab0bp" / "slicebeam" / "config" / "ConfigObject.java"
def config_fix(t):
    t = must_sub(r'(    public static String normalizeSerializedValue\(String key, String value\) \{\n        if \(value == null\) \{\n            return null;\n        \}\n)',
                 lambda m: (
                     "    /** The profile being written out right now (lets G-code fixes see its other settings). */\n"
                     "    public static final ThreadLocal<ConfigObject> CURRENT = new ThreadLocal<>();\n\n"
                     "    static boolean usesRelativeE(ConfigObject c) {\n"
                     "        if (c == null) return false;\n"
                     "        String v = c.get(\"use_relative_e_distances\");\n"
                     "        return v != null && (v.trim().equals(\"1\") || v.trim().equalsIgnoreCase(\"true\"));\n"
                     "    }\n\n"
                     "    /** Relative-E printers always get a layer_change_gcode entry so the G92 E0 fix below can apply. */\n"
                     "    public void ensureLayerGcodeKey() {\n"
                     "        if (usesRelativeE(this) && !has(\"layer_change_gcode\")) put(\"layer_change_gcode\", \"\");\n"
                     "    }\n\n"
                     + m.group(1) +
                     "        ConfigObject cur = CURRENT.get();\n"
                     "        boolean relativeE = usesRelativeE(cur);\n"
                     "        if (\"layer_change_gcode\".equals(key) && relativeE && !value.contains(\"G92 E0\")) {\n"
                     "            String before = cur.get(\"before_layer_change_gcode\");\n"
                     "            if (before == null || !before.contains(\"G92 E0\")) value = value.isEmpty() ? \"G92 E0\" : value + \"\\nG92 E0\";\n"
                     "        }\n"),
                 t, what="normalizeSerializedValue start")
    t = must_sub(r'if \("before_layer_change_gcode"\.equals\(key\) && value\.contains\("G92 E0"\)\) \{',
                 lambda m: 'if ("before_layer_change_gcode".equals(key) && value.contains("G92 E0") && !relativeE) {', t,
                 what="before_layer_change_gcode strip")
    t = must_sub(r'(\n)(        for \(Map\.Entry<String, String> en : values\.entrySet\(\)\) \{\n            String value = normalizeSerializedValue\()',
                 lambda m: m.group(1) + "        CURRENT.set(this);\n        ensureLayerGcodeKey();\n" + m.group(2), t,
                 what="ConfigObject.serialize loop")
    return t
edit(cfg_java, config_fix)

wrapper_java = main / "java" / "ru" / "ytkab0bp" / "slicebeam" / "slic3r" / "Slic3rConfigWrapper.java"
edit(wrapper_java, lambda t: must_sub(
    r'(\n)(            for \(Map\.Entry<String, String> en : cfg\.values\.entrySet\(\)\) \{\n                String value = ConfigObject\.normalizeSerializedValue\()',
    lambda m: m.group(1) + "            ConfigObject.CURRENT.set(cfg);\n            cfg.ensureLayerGcodeKey();\n" + m.group(2), t,
    what="Slic3rConfigWrapper.serializeList loop"))

# 8. Slicing fix: settings imported from Bambu Studio projects (most MakerWorld 3MFs) can hold
#    values the Orca engine rejects, e.g. raft_first_layer_expansion = -1, which fails every slice
#    with "-1 not in range [0, ...]". Build a limits table from the engine's own option
#    definitions and keep every value inside it when the config is written for the slicer.
pc = (main / "jni" / "libslic3r" / "PrintConfig.cpp").read_text(encoding="utf-8", errors="ignore")
checked = {"coFloat", "coFloats", "coPercent", "coPercents", "coFloatOrPercent", "coInt", "coInts"}
limits, cur = {}, None
for line in pc.splitlines():
    m = re.search(r'def\s*=\s*this->add(?:_nullable)?\("([^"]+)",\s*(co\w+)\)', line)
    if m:
        cur = m.group(1) if m.group(2) in checked else None
        continue
    m = re.search(r'def->(min|max)\s*=\s*(-?\d+(?:\.\d+)?)[fF]?\s*;', line)
    if m and cur:
        limits.setdefault(cur, {})[m.group(1)] = m.group(2)
rows = [f'{k} {v.get("min", "-")} {v.get("max", "-")}' for k, v in sorted(limits.items())]
if len(rows) < 200 or "raft_first_layer_expansion" not in limits:
    sys.exit(f"apply.py: option limits table looks wrong ({len(rows)} rows)")
(main / "assets" / "slicehub_ranges.txt").write_text("\n".join(rows) + "\n", encoding="utf-8")
print(f"wrote option limits for {len(rows)} settings")

edit(cfg_java, lambda t: must_sub(
    r'(        ConfigObject cur = CURRENT\.get\(\);\n)',
    lambda m: "        value = ru.ytkab0bp.slicebeam.hub.ConfigRanges.sanitize(key, value);\n"
              "        if (value == null) return null;\n" + m.group(1), t,
    what="normalizeSerializedValue range guard"))
edit(cfg_java, lambda t: must_sub(
    r'(            String value = normalizeSerializedValue\(en\.getKey\(\), en\.getValue\(\)\);\n)',
    lambda m: m.group(1) + "            if (value == null) continue;\n", t,
    what="ConfigObject.serialize skip dropped"))
edit(wrapper_java, lambda t: must_sub(
    r'(                String value = ConfigObject\.normalizeSerializedValue\(en\.getKey\(\), en\.getValue\(\)\);\n)',
    lambda m: m.group(1) + "                if (value == null) continue;\n", t,
    what="Slic3rConfigWrapper skip dropped"))

# 9. Big prints: building the 3D toolpath preview of a large G-code can run the phone out of
#    memory and close the app right after slicing, before you can export. Save every sliced
#    G-code first, skip the preview when the file is bigger than the phone's limit (with a
#    "Show preview anyway" option), and if a preview ever crashes, offer the saved G-code on the
#    next start and lower the limit. See hub/PreviewGuard.java.
PG = "ru.ytkab0bp.slicebeam.hub.PreviewGuard"
renderer_java = main / "java" / "ru" / "ytkab0bp" / "slicebeam" / "render" / "GLRenderer.java"
def renderer_fix(t):
    t = must_sub(r'(    private void initViewer\(\) \{\n        if \(gcodeResult == null\) return;\n)',
                 lambda m: m.group(1) + f"        if (!{PG}.allowPreview(glView.getContext())) return;\n", t,
                 what="GLRenderer.initViewer")
    t = must_sub(r'(\n(\s*)viewer\.render\(viewMatrix, projectionMatrix\);\n)',
                 lambda m: m.group(1) + m.group(2) + f"{PG}.rendered();\n", t,
                 what="GLRenderer viewer.render")
    return t
edit(renderer_java, renderer_fix)

edit(main / "java" / "ru" / "ytkab0bp" / "slicebeam" / "fragment" / "BedFragment.java", lambda t: must_sub(
    r'(\n(\s*)SliceBeam\.PENDING_CALIB_MODE = 0; // consume the calibration after one slice\n)',
    lambda m: m.group(1) + m.group(2) + f"if (gCodeResult != null) {PG}.saveSliced(gcode, gCodeResult.getRecommendedName());\n", t,
    what="BedFragment slice finished"))

def main_activity_fix(t):
    t = must_sub(r'(\n(\s*)super\.onActivityResult\(requestCode, resultCode, data\);\n)',
                 lambda m: m.group(1) + m.group(2) + f"if ({PG}.onActivityResult(this, requestCode, resultCode, data)) return;\n", t,
                 what="MainActivity.onActivityResult")
    t = must_sub(r'(\n            activeInstance = this;\n)',
                 lambda m: m.group(1) + f"            ru.ytkab0bp.slicebeam.hub.HubUi.MAIN.postDelayed(() -> {{ if (!isFinishing()) {PG}.checkAfterCrash(this); }}, 800);\n", t,
                 what="MainActivity activeInstance")
    return t
edit(main / "java" / "ru" / "ytkab0bp" / "slicebeam" / "MainActivity.java", main_activity_fix)

def hub_activity_fix(t):
    t = must_sub(r'(\n        setContentView\(root\);\n)',
                 lambda m: "\n        HubUi.MAIN.postDelayed(() -> { if (!isFinishing()) PreviewGuard.checkAfterCrash(this); }, 600);" + m.group(1), t,
                 what="HubActivity setContentView")
    t = must_sub(r'(\n        super\.onActivityResult\(requestCode, resultCode, data\);\n)',
                 lambda m: m.group(1) + "        if (PreviewGuard.onActivityResult(this, requestCode, resultCode, data)) return;\n", t,
                 what="HubActivity.onActivityResult")
    return t
edit(dst / "HubActivity.java", hub_activity_fix)

# 10. G-code viewer (hub/GcodePreviewActivity): opened from the home screen, from the slicer's
#     Slice menu, and from the big-print / crash dialogs (see PreviewGuard).
def add_string(path, name, value):
    edit(path, lambda t: must_sub(r'</resources>\s*$', f'    <string name="{name}">{value}</string>\n</resources>\n', t, what=f"{path.name} </resources>"))
add_string(main / "res" / "values" / "strings.xml", "MenuSliceGcodeViewer", "G-code viewer")
if ru.exists():
    add_string(ru, "MenuSliceGcodeViewer", "Просмотр G-code")

edit(main / "java" / "ru" / "ytkab0bp" / "slicebeam" / "components" / "bed_menu" / "SliceMenu.java", lambda t: must_sub(
    r'(\n(\s*)new BedMenuItem\(R\.string\.MenuSliceShare,)',
    lambda m: "\n" + m.group(2) + "new BedMenuItem(R.string.MenuSliceGcodeViewer, R.drawable.square_stack_up_outline_28).onClick(v -> "
              "ru.ytkab0bp.slicebeam.hub.GcodePreviewActivity.open(v.getContext(), BedFragment.getTempGCodePath(), BedFragment.getTempFileName()))," + m.group(1), t,
    what="SliceMenu share item"))

hub_assets = main / "assets" / "hub"
edit(hub_assets / "home.html", lambda t: must_sub(
    r'(<b>Slicer</b><small>Printer, plate &amp; G-code</small>\n      </button>\n)',
    lambda m: m.group(1) +
    '      <button class="act wide" onclick="App.viewGcode()">\n'
    '        <span class="act-ico a5"><svg viewBox="0 0 24 24"><path d="M4 17.5l8 3.5 8-3.5"/><path d="M4 13.5l8 3.5 8-3.5"/><path d="M12 3l8 3.5-8 3.5-8-3.5z"/></svg></span>\n'
    '        <span class="wide-txt"><b>G-code viewer</b><small>Layers, supports &amp; print time · any file size</small></span>\n'
    '        <svg class="chev" viewBox="0 0 24 24"><path d="M9 6l6 6-6 6"/></svg>\n'
    '      </button>\n', t, what="home.html Slicer action"))
edit(hub_assets / "ui.css", lambda t: must_sub(
    r'(\.a4 \{[^}]*\}\n)',
    lambda m: m.group(1) +
    ".a5 { background: rgba(255, 92, 138, .14); color: #ff7aa2; }\n"
    ".act.wide { grid-column: 1 / -1; flex-direction: row; align-items: center; gap: 13px; }\n"
    ".act.wide .wide-txt { display: flex; flex-direction: column; gap: 3px; flex: 1; text-align: left; }\n"
    ".act.wide .wide-txt b { margin-top: 0; }\n"
    ".act.wide .chev { width: 18px; height: 18px; flex: none; opacity: .55; }\n", t, what="ui.css .a4"))

edit(dst / "HubActivity.java", lambda t: must_sub(
    r'(\n        @JavascriptInterface\n        public void clearSignIns\(\) \{)',
    lambda m: "\n        @JavascriptInterface\n        public void viewGcode() {\n"
              "            HubUi.MAIN.post(() -> GcodePreviewActivity.choose(HubActivity.this));\n        }\n" + m.group(1), t,
    what="HubActivity bridge"))

shutil.copy2(overlay / "slicehub.keystore", app / "slicehub.keystore")
print("SliceHub changes applied.")
