# CoC 8.709.16 Offline Server (UCS) — Package `com.ucs.clashoffline`

Java server emulator for Clash of Clans `8.709.16` based on **Ultrapowa Clash Server (UCS)**, featuring an embedded Android foreground service for full offline play and standalone LAN support.

> **Disclaimer:** Original game assets and client binaries (APK) are not included in this repository.

---

## Repository & Releases Structure

### In This Repository (Source Code & Scripts)
- `java-server/` — Java server source code: `src/main/java`, `src/test`, resources `src/main/resources` (`gamefiles/`, `offlinedata/`, `logback.xml`), `pom.xml`, Maven wrapper (`.mvn/`, `mvnw`, `mvnw.cmd`), and `config.properties`.
- `android-service/com/ucs/offline/` — `Boot.java` and `UcsServerService.java` (embedded Android foreground service running the server inside the APK).
- `config.properties` — configuration file for the standalone PC server.
- `install.bat` — helper script to install the offline APK onto a connected Android device via ADB (Windows).
- `start-server.bat` — helper script to launch the standalone server on PC (requires Java 21).

### In [Releases](../../releases) (Pre-built Binaries)
- `clash-8.709.16-offline-ucs.apk` — ready-to-install offline APK with the embedded Java server (package `com.ucs.clashoffline`).
- `java-server-8.709.16-SNAPSHOT-shaded.jar` — pre-built standalone Java server for PC (optional).

---

## Offline APK Details

- **Package Name:** `com.ucs.clashoffline` (distinct from `com.supercell.clashofclans`, allowing side-by-side installation alongside official or legacy builds).
- **Version & Compatibility:** `8.709.16`, `targetSdkVersion=25`; tested on Android 9 (API 28) and Android 12 (API 31).
- **Architecture:** Original game classes remain under `com.supercell.clashofclans.*`, while the background service runs as `com.ucs.offline.UcsServerService`.
- **Lifecycle Management:** The embedded server runs in a separate `:server` process (foreground service) listening on `127.0.0.1:9339`. Exiting the game (`Back` / `finish()`) or swiping it from recent apps gracefully stops the service and flushes save data to disk.
- **Signing:** Signed with v1 + v2 + v3 schemes (test keystore) and `zipalign`-verified.

---

## Save Data & Logs Location (Android)

Default storage path on device:
`/Android/data/com.ucs.clashoffline/files/ucs/`

- `players/` — player profile saves;
- `clans/` — clan data;
- `server.log` — server runtime log (if enabled);
- `config.properties` — server configuration (extracted from APK assets on first launch).

If external storage is unavailable, the app falls back to internal `filesDir`. On Android 11+, the built-in file manager restricts access to `Android/data` — use a PC connection or ADB to manage saves.

### Migrating Saves from Legacy Builds (`com.supercell.clashofclans`)

Because the package names differ, save data is not migrated automatically. Force-stop the game, back up your old directory, and copy `players/` and `clans/`:

```bat
adb pull /sdcard/Android/data/com.supercell.clashofclans/files/ucs ucs-backup
adb push ucs-backup/players /sdcard/Android/data/com.ucs.clashoffline/files/ucs/
adb push ucs-backup/clans   /sdcard/Android/data/com.ucs.clashoffline/files/ucs/
```

The new directory is created automatically after the first launch (or can be created manually beforehand). Make sure your backup is intact before uninstalling older builds.

---

## APK Installation

### Automatic (Windows + ADB)
1. Enable **USB Debugging** on your Android device, connect it to your PC, and accept the ADB authorization prompt.
2. Place `clash-8.709.16-offline-ucs.apk` in the same folder as `install.bat` and run `install.bat` (or manually: `adb install -r clash-8.709.16-offline-ucs.apk`).
3. Launch the game from your app drawer.

### Manual
Transfer `clash-8.709.16-offline-ucs.apk` to your device, allow installation from unknown sources, and open the file to install.

### Verifying Server Startup via ADB
```bat
adb logcat -s UCS:*
```
Expected log output: `starting UcsServerService`, `starting Main.main`, `server port 9339 ready=true`, `data dir=.../files/ucs`.

---

## Standalone PC Server (Optional)

The offline APK already bundles the server; running it separately on a PC is only needed for LAN sessions or debugging.

1. Install **Java 21**.
2. Place `java-server-8.709.16-SNAPSHOT-shaded.jar` alongside `start-server.bat` and `config.properties`.
3. Run `start-server.bat` (or manually: `java -cp java-server-8.709.16-SNAPSHOT-shaded.jar com.ucs.server.Main config.properties`).
4. By default, the server listens on the port defined in `config.properties` (`ServerPort=9339`) and generates `players/`, `clans/`, and `server.log` in the working directory.

---

## Building from Source

### Building the Java Server (Java 21, Maven Wrapper)
```bat
cd java-server
mvnw.cmd -DskipTests package
```
The compiled JAR will be output to `java-server\target\`.

### Building the Android Service
Compile the Android service sources (`Boot.java`, `UcsServerService.java`) using `javac --release 8` against `android.jar` and the built server JAR, then convert to DEX using `d8 --min-api 28`.

---

## Notes & License

- For future APK updates without losing save data, keep the `com.ucs.clashoffline` package name and sign with the same keystore (uninstalling the app deletes `Android/data/com.ucs.clashoffline`).
- This project is based on **Ultrapowa Clash Server (UCS)** and is licensed under the **GNU General Public License v3.0** (see `LICENSE` for details).
