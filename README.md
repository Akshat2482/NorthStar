# Northstar for Android + Android Auto

Native Kotlin rebuild of the Northstar web page. No web view.

## Mapbox token (required, do this first)

The map uses Mapbox for 3D terrain. Create a free account at mapbox.com, copy your
public token (starts with `pk.`), and add it in the repo under
Settings > Secrets and variables > Actions as `MAPBOX_TOKEN`.
Never paste a secret (`sk.`) token. Mobile use is free up to 25,000 monthly users.
The same token also turns on traffic-aware routing.

## Build (Termux + GitHub Actions)

    cd /storage/emulated/0/Download
    unzip northstar-android.zip && cd northstar-android
    git config --global --add safe.directory "$PWD"
    git init -b main && git add -A && git commit -m "Northstar Android"
    git remote add origin https://github.com/akshat2482/northstar-android.git   # create the empty repo first
    git push -u origin main

Then open the repo's Actions tab and download `northstar-debug-apk`.
Each cloud build uses a new debug key, so uninstall the old app before installing a newer debug APK.

## Get it into the car

The debug APK is for testing on the phone. Android Auto may not list a sideloaded
navigation app, even with Developer settings > Unknown sources on. The reliable route
is a Play Console internal testing track:

1. Make a signing key (keep the file and password safe; never commit it):

       keytool -genkeypair -v -keystore ~/northstar.jks -alias northstar -keyalg RSA -keysize 2048 -validity 10000
       base64 -w0 ~/northstar.jks

2. In the repo: Settings > Secrets and variables > Actions. Add `KEYSTORE_BASE64`
   (the base64 output) and `KEYSTORE_PASSWORD`.
3. Re-run the workflow and download `northstar-play-bundle`.
4. In Play Console, create the app, upload the `.aab` to Internal testing,
   add your own account as a tester, and install from the opt-in link.

## Differences from the web page

- Globe, 3D terrain and 3D buildings come from the Mapbox SDK; the 3D button tilts the map.
- Fonts are Android's system sans and monospace.
- The car screen uses Android Auto's own buttons and cards over the same dark map.
- Search and routing use the public Nominatim and OSRM servers (personal use only).
