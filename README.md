# SliceHub

Find 3D models on any site, slice them on your Android phone, and export the G-code — all in one app.

- **Search everywhere** (via Yeggi) or browse Thingiverse, Printables, MakerWorld, Cults3D, MyMiniFactory and Thangs in the built-in browser.
- **Tap Download on any model** and it opens straight in the slicer (STL, 3MF, OBJ, AMF; zips are unpacked for you).
- **Slice** with the OrcaSlicer engine for the printer you pick, then **Export G-code** to save or share it.

## Download

Get the latest `.apk` from the [Releases](../../releases) page. Needs a 64-bit Android phone.

## How it's built

GitHub Actions (`.github/workflows/build.yml`) takes the newest [OrcaSlicer Mobile](https://github.com/CodeMasterCody3D/OrcaSlicer-Mobile) release, reuses its compiled slicing engine, adds the SliceHub screens from `overlay/`, and publishes a signed APK. Run it again any time from the Actions tab.

## License and credits

SliceHub is a modified version of OrcaSlicer Mobile by CodeMasterCody3D, itself based on SliceBeam and OrcaSlicer, and is distributed under the **AGPL-3.0**. This repository is the corresponding source for SliceHub's changes. Models you download belong to their creators — check each model's license.

The signing key in `overlay/` is public; it is only meant for personal sideloading.
