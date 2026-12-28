<div align="center">

# FreeFCC

### Open-source FCC unlock for DJI smart controllers with a screen

[![License: AGPL-3.0](https://img.shields.io/badge/License-AGPL--3.0-blue?style=flat-square)](LICENSE)
[![GitHub release](https://img.shields.io/github/v/release/doesthings/FreeFCC?style=flat-square)](https://github.com/doesthings/FreeFCC/releases)
[![Ko-fi](https://img.shields.io/badge/Ko--fi-Support%20this%20project-FF5E5B?style=flat-square&logo=ko-fi&logoColor=white)](https://ko-fi.com/freefcc)

A free and open-source Android app that switches the radio region on DJI smart controllers with a screen, controls aircraft LEDs, shows the 4G link state, and queries device info. No server. No license. No tracking. Just raw DUML commands from JSON profile files.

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
| **FCC Unlock** | Sends the FCC frame set over the controller's DUML proxy, then reads the region back. Shows "verified" when the radio confirms FCC |
| **4G** | Read and monitor the cellular link. Experimental manual on/off for WA341 only; activation changes the region to CN. |
| **LED Control** | Turn aircraft arm LEDs on or off (requires DJI Fly running with aircraft connected) |
| **Device Info + FCC Diagnostic** | Queries the controller for hardware and firmware version; the Info tab also has a diagnostic that produces a copyable per-frame report for bug reports |
| **Auto-FCC** | Toggle to automatically connect and apply FCC every time the app opens |
| **Keepalive** | Re-sends the radio hold frames every 2 seconds, the interval that keeps DJI Fly from resetting the region to CE. Contains no RC or flight-controller commands |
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

> **Firmware testing:** Version 1.7.5 extends route learning for newer firmware, including **01.00.0900** (Mini 5 Pro, Avata 360) and **01.00.1000** (Mavic 4 Pro): routes are learned from single received frames, persist for the connection and are applied when a send batch is built. FCC and 4G frames go over a connected wireless-link stream on controllers other than RM510/RM700 (TCP on those); route queries, the link-mode probe and the CE restore use the wireless-link datagram socket. When the wireless-link stream cannot be opened, the app falls back to the local proxy. Physical radio behavior is not confirmed. Test only where permitted, on the ground with motors off. Check the transmission graph independently. Please include your aircraft model, firmware and selected path in [#94](https://github.com/doesthings/FreeFCC/issues/94). **Info → FCC Diagnostic** sends one round of commands.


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

The 4G column describes dongle compatibility, not verified activation in FreeFCC. The experimental controls are for WA341 only.

Tested on DJI RC 2 firmware v10.00.0700 and DJI RC Pro 2. Older aircraft firmware works; the newer aircraft firmware versions in the warning above may ignore the switch even though every frame is acknowledged.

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
3. With motors off, start with **Auto** and tap **Enable FCC Mode**. If the result is unverified, **New FW** uses the full 21-frame sequence over the wireless link at link-specific timing once component routes are known from received frames; with no learned route it falls back to the five-frame profile. **Compact** uses five frames per round. Selecting a mode does not send anything until you apply or run the diagnostic. Only legacy TCP uses the 2-second hold.
4. **Check 4G link** reads the radio. **Monitor while open** checks every 10 seconds without sending activation commands. Read the [4G precautions](#4g) before using experimental controls.
5. To stop on a legacy link, tap **Stop FCC Mode**. On routed links there is no confirmed CE reset command. Power down the aircraft and controller, then verify the region on restart before flying.
6. For LED: tap **LED ON** or **LED OFF** (requires DJI Fly running with aircraft connected)
7. The **Info** tab lets you query the controller's hardware and firmware version and run the **FCC Diagnostic**, which produces a copyable per-frame report (ACK / rejected / no reply, with result codes) for bug reports
8. **Log → Copy log** copies the last 120 activity events in chronological order, including route discovery, timing and failed writes. Review the text before sharing.

## How Do I Know If It Worked?

FreeFCC shows **verified** when the radio reports the FCC region back. Many controllers never answer that query; then FreeFCC shows **FCC frames sent** (every frame was written to the controller), and the DJI Fly graph below is the real check. If the graph does not change, see the firmware warning above and run the Info-tab diagnostic.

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

The app talks to the radio through the controller's DUML TCP proxy at `127.0.0.1:40009` (some controllers use 40007 or 8901–8904; the app scans for the right port). DUML is DJI's internal command protocol, publicly documented in the [dji-firmware-tools](https://github.com/o-gs/dji-firmware-tools) project.

Each command is a small binary packet with a magic byte (`0x55`), a header with sender and receiver info, a payload, and two CRC checksums. The app builds these packets from JSON profile files and sends them over the local link.

### Region switch and verification

`fcc.json` is sent in two rounds. Auto prefers a direct route reply. If neither link replies, it checks for broadcast tables and indexed senders. A single valid frame is enough to learn a component route, a later observation overwrites the earlier one, and any valid `0xB8` route-table response is merged regardless of its sender or sequence. Route-table queries go over the wireless-link datagram socket before the local proxy; the response payload is parsed field-by-field into component routes. Learned routes persist for the connection (cleared when the link is opened again) and are applied once when a send batch is built, so every round sends the same bytes; an explicitly indexed destination is left intact. With no usable routes, Auto keeps the original TCP sequence and timing.

**New FW** and **Compact** prefer the local wireless link when available, except on RM510 and RM700 which use TCP. **New FW** sends the full 21-frame profile when routes were learned and falls back to the five-frame profile otherwise. Frames go over a connected wireless-link stream (`/duss/mb/0x205`), one connection per frame; if that stream cannot be opened the app sends through the local proxy instead. Route queries, the link-mode probe and the CE restore use the wireless-link datagram socket on controllers other than RM510/RM700. A failed write is not repeated on another transport. The **Info** diagnostic uses the selected mode. The activity log identifies a direct reply, broadcast, observed sender, or default addresses; it does not prove radio output.

The full profile includes the RADIO region command (`06:72`), the both-band country-code write (`07:30`, `AU`) and the SDR register write (`09:27`). The compact profile keeps the both-band write but omits the SDR and flight-controller writes.

After writing, the app reads the region back (`07:19`). The DUML proxy interleaves telemetry with replies, so the app scans everything it receives for the frame that really answers the query (CRC, sequence, routing and command all have to match):

- **Verified**: the radio reports an FCC-style region (AU, NZ, US or CA). A readback from another regulatory region (KR, JP, CN, RU, …) is reported as **sent, not confirmed** instead of being treated as FCC.
- **Sent**: every frame was written, but the radio did not answer the query (common). This is the normal success result.
- **Mismatch**: the region read back does not match the requested region.
- **Failed**: at least one write failed.

The keepalive re-sends the four radio hold frames (`fcc_keepalive.json`) every 2 seconds, unconditionally, exactly like v1.5.x: AUTOTEST enter service mode, RADIO set FCC, RADIO commit, AUTOTEST exit. It never sends stick values or flight-controller parameters. DJI Fly can reset the region without notifying the app, so the hold runs on a fixed 2 s cadence rather than being gated on a readback. A successful manual switch starts the keepalive automatically; the switch on the FCC page stops it.

CE restore (`ce_restore.json`) sends the RADIO reset-to-default frame (`06:72`, payload `…0100`) that the v1.5.x releases used. It returns the radio to its factory-flashed region: CE on CE units, FCC on factory-FCC units. If DJI Fly still shows FCC after a restore and a restart, the aircraft was factory-configured for FCC.

### 4G

**Experimental, not verified on hardware. WA341 only.** Activation changes the region to CN and can interrupt the link. Stopping 4G clears the controller link control and restores the CE region. Only use it where permitted, on the ground with motors off. Do not fly until you have independently checked the radio region and link. If you cannot confirm your model code, use the status check only.

Fit a supported dongle and active SIM, and follow **SIM and APN setup**. Turn off Auto-FCC and Keepalive, check the full 20-character aircraft serial, and confirm the requested action. Activation sends the region setup frames, sets the controller link control, then repeats the activation request three times at link timing. Only a HYBRID reading confirms a cellular link; it does not guarantee internet access.

Use **Turn 4G off** with the same aircraft to end the session. The stop request runs once, the controller link control is always cleared afterwards, and the app then restores the CE region with the five-frame DE block. If the link state cannot be confirmed the app reports it honestly; FCC stays paused until a stop confirms SDR. Check the radio again after any interruption. Monitoring never reactivates 4G or writes in the background.

Before FCC or 4G sends (on controllers other than RM510), the app briefly stops the controller's ABC switch and blackbox service, waits up to 600 ms for `init.svc.abc` to report stopped, and restores both afterwards.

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

### Protocol Notes

The controller's local DUML proxy listens on `127.0.0.1:40009`. DUML frames are plaintext on the local connection and use the `0x55`-prefixed packet format documented by the [dji-firmware-tools](https://github.com/o-gs/dji-firmware-tools) project (GPL-3.0), including its command-set and device-type references.

FreeFCC's `DumlBuilder` implements the documented CRC-8 (polynomial 0x8C reflected, init 0x77) and CRC-16 (polynomial 0x8408 reflected of 0x1021, init 0x3692) needed to build valid frames from the JSON profiles. The wire layout is: `[0]=0x55 magic, [1-2]=length, [3]=CRC-8, [4]=sender, [5]=receiver, [6-7]=sequence, [8]=command type, [9]=command set, [10]=command ID, [11..N]=payload, [N+1..N+2]=CRC-16`.

## Project Structure

```
app/src/main/
  assets/profiles/
    fcc.json           21 frames x 2 rounds, FCC switch (v1.5.5 sequence)
    fcc_keepalive.json  4 radio-only hold frames, re-sent every 2 s
    ce_restore.json    1 frame, reset the radio to its factory region
    device_info.json   1 frame, version inquiry
    led_on.json        1 frame, LED on (port 40007)
    led_off.json       1 frame, LED off (port 40007)
  java/com/freefcc/app/
    DumlTransport.kt   Frame builder (CRC-8/16) + DUML proxy TCP I/O and reply matching
    Profiles.kt        JSON profile loader
    RegionApplier.kt   Region switch + readback orchestration
    ApplyPolicy.kt     Decides verified / sent / mismatch / failed
    WlmProbe.kt        Reads the radio link mode (SDR / TRANSITIONAL / HYBRID)
    DiagnosticReport.kt Copyable per-frame FCC diagnostic report
    FccKeepaliveService.kt Foreground keepalive service (2 s hold cadence)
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