<div align="center">

# FreeFCC

### Open-source FCC unlock for DJI smart controllers with a screen

[![License: AGPL-3.0](https://img.shields.io/badge/License-AGPL--3.0-blue?style=flat-square)](LICENSE)
[![GitHub release](https://img.shields.io/github/v/release/doesthings/FreeFCC?style=flat-square)](https://github.com/doesthings/FreeFCC/releases)
[![Ko-fi](https://img.shields.io/badge/Ko--fi-Support%20this%20project-FF5E5B?style=flat-square&logo=ko-fi&logoColor=white)](https://ko-fi.com/freefcc)

A free and open-source Android app that switches the radio region on DJI smart controllers with a screen, sends 4G activation and deactivation frames, controls aircraft LEDs, and queries device info. No server. No license. No tracking. Just raw DUML commands from JSON profile files.

</div>

---

> ## Disclaimer
>
> This software is provided for educational and research purposes only. Modifying radio transmission parameters may violate laws and regulations in your country or region. In most places, increasing radio power beyond what is legally permitted for your area requires authorization from the relevant regulatory authority.
>
> You are solely responsible for ensuring that your use of this software complies with all applicable local, regional, and national laws. The author of this project accepts no liability for any damage, legal consequences, or regulatory action arising from the use of this tool.
>
> Use only if you have proper authorization to operate in FCC mode in your jurisdiction. If you are unsure whether this is legal where you live, do not use it.
>
> This project is not affiliated with, endorsed by, or sponsored by DJI. Using this tool may void your warranty and DJI Care Refresh coverage.

---

## Features

| Feature | Description |
|---------|-------------|
| **FCC Unlock** | Writes the region descriptor and reads it back — reports "verified" only when the readback matches; otherwise reports "sent" and (by default) falls back to the full frame set |
| **4G Activation / Deactivation** | Sends 4G activation or deactivation frames (aircraft serial read at runtime) and reads the radio's link mode back when available |
| **LED Control** | Turn aircraft arm LEDs on or off (requires DJI Fly running with aircraft connected) |
| **Device Info + FCC Diagnostic** | Queries the controller for hardware and firmware version; the Info tab also has a diagnostic that produces a copyable per-frame report for bug reports |
| **Auto-FCC** | Toggle to automatically connect and apply FCC every time the app opens |
| **Keepalive** | Re-applies the short region switch every 2 seconds while enabled, so DJI Fly reconnecting does not reset the region to CE |
| **Auto-Updater** | Checks GitHub for new releases and lets you download/install from the app |
| **Offline** | Everything runs locally. No internet, no server, no tracking (except update check) |
| **Open Profiles** | Command frames are plain JSON files you can inspect and edit |
| **No License** | No activation, no trial, no tracking, no server contact |

> **Note on altitude/distance/NFZ unlock:** This is **not possible** via DUML commands alone. The 120m CE altitude limit is enforced by the **DJI Fly app** via a C0 class runtime flag that overrides flight controller parameters on every connection. No FCC unlock app can bypass this — it requires modifying the DJI Fly app itself or flashing patched firmware. DUML parameter writes (cmd_set=3, cmd_id=0xF9) set the FC values, but the Fly app overrides them on every reconnect. There are three separate altitude layers (C0 class cap from the Fly app, no-GPS/ATTI ceiling from firmware, novice/beginner mode from firmware); only the firmware layers are DUML-addressable, and only the C0 class cap is the 120m limit users actually hit. There is no known way to bypass the C0 cap without modifying the DJI Fly app or flashing patched firmware.

## Download &amp; install

> **Upgrading from v1.5.3 or older? Uninstall FreeFCC first.** The signing key changed in v1.5.4. Android treats a differently-signed update as a conflict, so the old copy must be removed before the new APK will install. You will lose app settings such as the cached aircraft serial and Auto-FCC toggle — re-enable them after installing.

| Download | Link |
|----------|------|
| FreeFCC App (APK) | [Direct APK download](https://github.com/doesthings/FreeFCC/releases/latest/download/app-release.apk) · [GitHub Releases](https://github.com/doesthings/FreeFCC/releases) · [freefcc.pages.dev](https://freefcc.pages.dev) |
| Helper Apps (zip) | No helper-apps zip is published as a GitHub release asset — see the [releases page](https://github.com/doesthings/FreeFCC/releases) or [freefcc.pages.dev/downloads/freefcc-helpers.zip](https://freefcc.pages.dev/downloads/freefcc-helpers.zip) |

FreeFCC runs on Android 7.1 (API 25) and newer.

On controllers that already have a working package installer, you can install the APK directly. On an RC 2 without one, sideload the helper apps from the SD card as described in [Install Guide](#install-guide) — you need both the APK and (where required) the helpers.

> **Firmware warning:** On aircraft firmware **01.00.0900** (Mini 5 Pro, Avata 360) and **01.00.1000** (Mavic 4 Pro), the FCC region switch may not take effect even though the frames are sent. FreeFCC now reads the region back after writing and tells you whether the switch **verified** or was only **sent**. If it does not verify on those firmwares, use the **FCC Diagnostic** on the Info tab — it produces a copyable report you can paste into a bug report. LED and 4G are unaffected on those firmwares.


## Compatibility

### Controllers

| Controller | Code | Supported |
|------------|------|-----------|
| DJI RC 2 | rc331 | Yes |
| DJI RC Pro 2 | rc520 | Yes |
| DJI RC Pro | rm510 | Yes |
| DJI RC Plus | rm700 | Yes |
| DJI Smart Controller | rm330 | Yes |

Not supported: the DJI RC (first generation, with a built-in screen) and the RC-N1 / RC-N2 / RC-N3 phone controllers. Those do not expose the local link the app needs to reach the radio, so FreeFCC cannot write the region switch on them. If you are unsure which controller you have, the app shows the detected device code on the Info tab.

### Aircraft

FCC / LED / 4G below is as reported by users on the listed combinations with a supported controller. "Not tested" means no report on file, not that it is known to fail.

| Drone | FCC | LED | 4G | Notes |
|-------|-----|-----|----|-------|
| DJI Mini 5 Pro | Yes | Yes | No — no cellular option reported | FCC + LED working |
| DJI Mini 4 Pro | Yes | Not tested | Yes — Cellular Dongle 2 with mounting kit | FCC working |
| DJI Air 3 | Yes | Not tested | Yes — Cellular Dongle 2 (per DJI's listed compatibility) | Not tested |
| DJI Air 3S | Yes | Not tested | Yes — Cellular Dongle 2 (per DJI's listed compatibility) | FCC working |
| DJI Mavic 4 Pro | Yes | Not tested | Yes — Cellular Dongle 2 | FCC working; note the firmware warning above for 01.00.1000 |
| DJI Avata 360 | Yes | Not tested | No — no cellular option reported | FCC working; note the firmware warning above for 01.00.0900 |
| DJI Neo | Yes | Not tested | No — no cellular option reported | FCC working |
| DJI Neo 2 | Yes | Not tested | No — no cellular option reported | FCC working |
| DJI Flip | Yes | Not tested | No — no cellular option reported | Reported working |
| DJI Lito X1 | Yes | Not tested | No — no cellular option reported | Reported working |
| DJI Mavic 3 family | Yes | Not tested | Not tested | Reported working |
| DJI Inspire 3 | Yes | Not tested | Yes — Cellular Dongle 2 | FCC reported working |
| DJI Matrice 4T | Yes | Not tested | Yes — Cellular Dongle 2 (per DJI's listed compatibility) | Reported working |

4G requires a DJI Cellular Dongle 2 physically connected to the aircraft. The Mini 4 Pro works with the Cellular Dongle 2 plus its mounting kit — earlier versions of this page wrongly claimed the Mini series has no cellular module. The app checks that the dongle endpoint is connectable before sending any 4G frames, and reads the radio's link mode back afterwards when the controller exposes it. The model-code list in the app is advisory only and does not block 4G when a dongle is detected.

Tested on DJI RC 2 firmware v10.00.0700 and DJI RC Pro 2. Older firmware versions should also work, and future versions will likely continue to work unless DJI patches the DUML param write path.

If you test it on a model or firmware version not listed here, please [open an issue](https://github.com/doesthings/FreeFCC/issues) and let me know — include the FCC Diagnostic report from the Info tab if the region did not verify.


## Install Guide

Tested on Mini 5 Pro with RC2, latest firmware. No PC needed.

The full guide with screenshots is on [freefcc.pages.dev](https://freefcc.pages.dev). Here's the short version:

### 1. Prep the SD card

**Format the microSD card in the RC2 first.** Insert the card into the controller, then go to the RC2's storage settings and format it. If you skip this, the RC2 won't let you browse files on the card.

Download the helper apps zip and the FreeFCC APK. Extract the zip, drop the APK into the extracted folder, then move the whole thing onto the microSD card. Stick the card into your RC2.

> The RC2 won't install apps from internal storage, only from the SD card. The card must be formatted in the controller itself before it can be browsed.

### 2. Install the helper apps

Swipe down from the top of the RC2 screen, tap the SD card notification, hit EXPLORE, and open your folder. Install these two without opening them:

- `01_PackageInstaller` - tap it, CONTINUE, INSTALL, DONE
- `02_FileManager` - same thing

### 3. Restart

Hold the power button to shut down, then power back on. This registers the package installer.

### 4. Install the launcher

Back into your folder on the SD card. Install `03_ATVLauncher` but don't open it yet.

### 5. Set up Edge Gestures

Install `04_Edge Gestures` and this time tap OPEN. Follow the prompts and grant the Accessibility service permission. Then:

- Disable the left gesture, keep only the right side
- Scroll down to "Swipe to the left", tap it
- Pick Application, then choose ATV Launcher

Now swiping right-to-left on the screen opens the launcher.

### 6. Install FreeFCC

Swipe from the right edge to open ATV Launcher. Open the Files app, find your folder, tap `FREEFCC.apk`, and install it.

### Troubleshooting install problems

- **"This user is not allowed to install apps"** — this is a device policy on that controller, not an error in the APK. The same policy applies to every sideloaded app, so retrying the same installer will keep failing. Use the SD-card route above: put the APK on a microSD card formatted in the controller, open it with the PackageInstaller/FileManager helpers from the SD card, and install from there. The in-app updater uses this same path when the system installer is unavailable: it copies the downloaded APK to accessible storage and hands it to the package installer, and if no installer is registered it tells you to sideload the PackageInstaller helper from the SD card and reboot.
- **Some firmware versions block third-party installers outright.** No installer choice on the device can override that. If the firmware on your controller refuses every sideload, install from a firmware version that allows it, or ask for help in [GitHub Issues](https://github.com/doesthings/FreeFCC/issues) with your controller model and firmware version — include the FCC Diagnostic report from the Info tab if you get that far.
- **Settings will not open to grant "Install unknown apps"** — install via the SD card + FileManager instead of the in-app updater.


## How to Use

1. Power on the drone and link it to the controller
2. Open FreeFCC and tap **Connect**
3. Tap **Enable FCC Mode**. The app writes the short region switch, reads the region back, and only then says it **verified**. If the readback does not confirm the switch, it reports **sent** and (by default) automatically falls back to the full frame set, then reads back again.
4. For 4G: tap **Send 4G Activation Frames** (the drone needs to be connected so the app can read its serial number). The app sends 128 frames with the activation flag set, then reads the radio's link mode back when available and tells you what it reported. To turn 4G off, tap **Stop 4G** — the same frames are sent with the activation flag cleared. If the link mode cannot be read, check the DJI Fly app or the Cellular Dongle itself.
5. To stop: tap **Stop FCC Mode** to restore CE
6. For LED: tap **LED ON** or **LED OFF** (requires DJI Fly running with aircraft connected)
7. The **Info** tab lets you query the controller's hardware and firmware version and run the **FCC Diagnostic**, which produces a copyable per-frame report (ACK / rejected / no reply, with result codes) for bug reports

## How Do I Know If It Worked?

First, check FreeFCC itself: it only claims **verified** when the region readback matches what you asked for. **Sent** means the frames went out but the radio could not confirm the new region — on aircraft firmware 01.00.0900 (Mini 5 Pro, Avata 360) and 01.00.1000 (Mavic 4 Pro) the switch may not take effect at all; run the Info-tab diagnostic and attach its report to a bug report.

You can also confirm visually in the DJI Fly app. Open the Transmission tab and look at the horizontal bar around -90 dBm:

- If it lines up with the **1km mark**, your drone is in **CE mode**
- If it falls **below** the 1km mark (extends further), your drone is in **FCC mode**

<table>
<tr>
<td align="center"><b>FCC Mode</b></td>
<td align="center"><b>CE Mode</b></td>
</tr>
<tr>
<td><img src=".github/fcc.webp" alt="FCC mode"></td>
<td><img src=".github/ce.webp" alt="CE mode"></td>
</tr>
<tr>
<td align="center" style="color:#34D399">Signal extends past 1km</td>
<td align="center" style="color:#7A85A3">Signal barely reaches 1km</td>
</tr>
</table>

> If the signal graph hasn't changed, power cycle the controller and try again. Make sure the drone is powered on and linked before enabling FCC.

## Support

If FreeFCC helped you out, please consider starring the repo and buying me a coffee. It helps cover server costs and keeps development going.

<div align="center">

[![Star on GitHub](https://img.shields.io/badge/Star%20on%20GitHub-%E2%AD%90-yellow?style=for-the-badge&logo=github)](https://github.com/doesthings/FreeFCC)

[![Support on Ko-fi](https://img.shields.io/badge/Ko--fi-Buy%20me%20a%20coffee-FF5E5B?style=for-the-badge&logo=ko-fi&logoColor=white)](https://ko-fi.com/freefcc)

</div>

Every contribution helps cover server costs and keeps development going. Thank you.

---

## How It Works

The app reaches the radio over two local paths: the controller's wireless-link datagram endpoint, and the DUML TCP proxy at `127.0.0.1:40009`. Which path a controller uses depends on the hardware — RC Pro (`rm510`) and RC Plus (`rm700`) go through the DUML proxy, the others try the wireless-link endpoint first — and the app falls back to the other path if the first one cannot be reached. DUML is DJI's internal command protocol, publicly documented in the [dji-firmware-tools](https://github.com/o-gs/dji-firmware-tools) project.

Each command is a small binary packet with a magic byte (`0x55`), a header with sender and receiver info, a payload, and two CRC checksums. The app builds these packets from JSON profile files and sends them over the local link.

### Region switch and verification

The short switch is a 5-frame set that writes only the radio's region descriptor (including its band-selection fields) — it does not touch flight-controller parameters. After writing, the app reads the region back from the radio:

- **Verified** — the readback matches the requested region. Only then does the app say the switch is active.
- **Sent** — the frames were written (and, on the DUML-proxy path, acknowledged), but no matching readback could be obtained. The app reports "sent", never "active".
- **Mismatch** — the readback still shows the other region.
- **Failed** — no frame could be written at all; check the drone link.
If the short switch does not verify and the full-frame-set fallback is left enabled (the default), the app then sends the full 21-frame set — service mode, region, channel groups and power limits, commit, exit service mode — and reads the region back again. CE restore uses the short 5-frame CE set only, with no full-frame-set fallback.

The keepalive service re-applies the short switch every 2 seconds while it is running. That is the small region switch only, not the full frame set.

### 4G Profile

128 frames are generated at runtime (one round, 10 ms between frames), each carrying the aircraft's serial number in its payload and an activation flag byte (`01` = activate, `00` = deactivate). The serial is read from the controller at runtime by listening for telemetry on the DUML socket; it is cached in SharedPreferences across sessions, and a manually entered serial takes priority.

**4G requires the dongle.** Only aircraft with a DJI Cellular Dongle 2 attached can use it: Mavic 4 Pro (`wa341`), Matrice 300/350 series (`wa233`/`wa234`), and Inspire 3 (`wm630`) among others, and the Mini 4 Pro (`wa140`) with its Cellular Dongle 2 mounting kit. Earlier versions of this page wrongly said the Mini series has no cellular module. The model's code list in the app is advisory only — the authoritative gate is whether the dongle endpoint is connectable, and the app proceeds whenever a dongle is detected.

**How the 4G frames are sent:**

Unlike the region switch, which can go over the wireless-link endpoint or the DUML proxy, 4G frames are sent via a Unix domain socket at `/duss/mb/0x205` (abstract namespace). This is a separate DJI internal command bus that talks directly to the cellular/4G module. The app writes the frame bytes over that socket and confirms only that the writes succeeded — the 4G module does not acknowledge on this socket. Before sending, the app checks that the socket is connectable; if it is not, it tells you to attach the Cellular Dongle 2 rather than failing 128 times. Before and after sending, it also reads the radio's link mode back when the controller exposes it and reports what the radio says (HYBRID = 4G link active, SDR = no 4G link); if no link mode can be read, it says so instead of guessing.

The frame format is:
- `sender = 2` (CAMERA)
- `cmd_type = 0` (Request, NO_ACK_NEEDED, no encryption)
- `cmd_set = 81` (0x51, 4G command set)
- `cmd_id = 0..127` (sequential, one per frame)
- `dst = 238` (0xEE, OFDM_GROUND index 7)
- `payload = 00 00 <activation flag> + ASCII(aircraft_serial)` — 3-byte prefix; the third byte is the activation flag (`01` on, `00` off)

The aircraft serial is probed by listening on TCP port 40009 for telemetry data. The serial format is typically `1581XXXXXXXXXXX` (16-20 uppercase alphanumeric characters — the factory serial printed on the airframe). If the full serial is not found within the listen window, the app falls back to the shorter model code pattern `W[AM]xxx` (e.g. `WA341`, `WM630`). The serial is cached in SharedPreferences across sessions so the user does not have to re-probe every launch.

4G activation and deactivation both require a DJI Cellular Dongle 2 to be physically connected to the aircraft. Without the dongle, the Unix socket `/duss/mb/0x205` will not exist and the frames will fail to send. FreeFCC detects this with a fast pre-check before sending any frames.


### Profile Format

Profiles are JSON files in `app/src/main/assets/profiles/`. Each frame looks like this:

```json
{ "s": 16, "i": 88, "d": 18, "p": "030100", "note": "Enter service mode" }
```

| Field | Meaning |
|-------|---------|
| `s` | Command set (16 = service mode, 6 = radio, 3 = flight controller) |
| `i` | Command ID within the set |
| `d` | Destination device |
| `p` | Payload as hex string (sent as raw bytes, no transformation) |
| `note` | Plain English description of what the frame does |

You can open these files in any text editor, read every byte that gets sent, and modify them if you want.

### How the Frames Were Obtained

The DUML proxy on DJI controllers listens on `127.0.0.1:40009` and accepts plain unencrypted TCP connections. The command frames were identified by capturing loopback traffic on the controller while the radio was active, then extracting the `0x55`-prefixed DUML packets from the capture:

```bash
tcpdump -i lo -w /sdcard/capture.pcap port 40009
```

The frames are plaintext on the local socket with no encryption. Once captured, the payloads were decoded using the publicly documented command set and device type enums from the [dji-firmware-tools](https://github.com/o-gs/dji-firmware-tools) project (GPL-3.0). This project's `DumlBuilder` class implements the same CRC-8 (polynomial 0x8C reflected, init 0x77) and CRC-16 (polynomial 0x8408 reflected of 0x1021, init 0x3692) as the reference implementation to build valid frames from the decoded command definitions. The wire layout is: `[0]=0x55 magic, [1-2]=length, [3]=CRC-8, [4]=sender, [5]=cmdType, [6-7]=seq, [8]=dst, [9]=cmdSet, [10]=cmdId, [11..N]=payload, [N+1..N+2]=CRC-16`.

## Project Structure

```
app/src/main/
  assets/profiles/
    fcc.json          5 frames, short FCC region switch
    fcc_deep.json     21 frames, full FCC frame set (fallback)
    ce_restore.json    5 frames, CE region restore
    fcc_keepalive.json 4 frames, keepalive profile asset
    4g.json           128 frames generated at runtime, 4G activation/deactivation
    device_info.json   1 frame, version inquiry
    led_on.json        1 frame, LED on (port 40007)
    led_off.json       1 frame, LED off (port 40007)
  java/com/freefcc/app/
    DumlTransport.kt   Frame builder (CRC-8/16) + TCP / wireless-link socket I/O
    Profiles.kt        JSON profile loader
    RegionApplier.kt   Region switch + readback orchestration
    ApplyPolicy.kt     Decides verified / sent / mismatch / failed
    WlmProbe.kt        Reads the radio link mode (SDR / TRANSITIONAL / HYBRID)
    DiagnosticReport.kt Copyable per-frame FCC diagnostic report
    FccKeepaliveService.kt 2-second keepalive loop
    FccViewModel.kt    State management + business logic
    MainActivity.kt    Compose UI with animations
  res/
    drawable/          Launcher icon (vector)
    values/            Theme
    xml/               Network security config
```

## Building

Requirements: Java 17+, Android SDK 35.

### Windows

```powershell
$env:JAVA_HOME = "C:\Program Files\Eclipse Adoptium\jdk-17.0.18.8-hotspot"
$env:PATH = "$env:JAVA_HOME\bin;$env:PATH"

cd C:\projects\fcc_opensource
java -classpath gradle\wrapper\gradle-wrapper.jar org.gradle.wrapper.GradleWrapperMain assembleRelease --no-daemon
```

### macOS/Linux

```bash
export JAVA_HOME=/path/to/jdk-17
export PATH="$JAVA_HOME/bin:$PATH"

cd /path/to/FreeFCC
./gradlew assembleRelease --no-daemon
```

Run the unit tests with `./gradlew testDebugUnitTest`.

### Release signing

Release builds are **unsigned** by default. To produce a signed release APK, create a keystore and a local `keystore.properties` file (gitignored) pointing at it:

1. Generate a keystore (one-time):
   ```bash
   keytool -genkey -v -keystore release.jks -keyalg RSA -keysize 2048 -validity 10000 -alias release
   ```
2. Copy `keystore.properties.example` to `keystore.properties` and fill in your keystore path and passwords.
3. Run `./gradlew assembleRelease` — the build picks up `keystore.properties` automatically and signs the APK.

CI builds can sign via repository secrets instead of the local file: set `SIGNING_STORE_FILE`, `SIGNING_STORE_PASSWORD`, `SIGNING_KEY_ALIAS`, `SIGNING_KEY_PASSWORD` (and `SIGNING_KEYSTORE_B64` as a base64-encoded keystore) in GitHub Actions.

> **Important:** Builds before v1.5.4 were signed with a different key (v1.4.01 and earlier used Android's shared debug certificate). If you installed a pre-v1.5.4 APK, uninstall it before installing the current release — Android will not update an app signed with a different key in place. See the upgrade warning at the top of [Download &amp; install](#download--install).

## License

AGPL-3.0. See [LICENSE](LICENSE).

The DUML protocol implementation is based on the publicly documented [dji-firmware-tools](https://github.com/o-gs/dji-firmware-tools) project (GPL-3.0).

## Contact

Questions, issues, or feedback? Reach out:

- **Email:** [freefccidothings@gmail.com](mailto:freefccidothings@gmail.com)
- **GitHub Issues:** [github.com/doesthings/FreeFCC/issues](https://github.com/doesthings/FreeFCC/issues)
- **Ko-fi:** [ko-fi.com/freefcc](https://ko-fi.com/freefcc)