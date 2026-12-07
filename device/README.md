# Rail Signal - Rail Map on a LILYGO T-Display-S3

Shows km, the next signal (with distance and time), what's ahead, Up/Down colours, main/loop and
Up/Down line choice, and a straightened track view - the same logic as the Rail Map phone app.

## You need
* LILYGO T-Display-S3 (non-touch is fine)
* A 3.3 V GPS module with UART output, e.g. u-blox M10 type (Beitian BE-220 / BN-220)
* USB-C cable for power (a small LiPo on the battery plug is optional)

## Wiring
| GPS | Board pin |
|-----|-----------|
| VCC | 3V        |
| GND | G         |
| TX  | 44        |
| RX  | 43        |

## Flash it (once, from Chrome on the laptop or NUC)
1. Download **RailSignal-firmware** from the latest "Build Rail Signal firmware" run under Actions and unzip it.
2. Plug the board in by USB-C. Open https://espressif.github.io/esptool-js/ in Chrome.
3. Baudrate 921600 -> **Connect** -> pick the board's port. (If it doesn't show: hold the BOOT button, tap RST, let go of BOOT, try again.)
4. Flash Address `0x0`, choose `RailSignal-flash-at-0x0.bin` -> **Program**. Press RST when done.

## Load your network
1. Hold the **right** button 2 s - the status page shows "Wi-Fi ON".
2. On your phone join Wi-Fi **RailSignal** (password `railsignal`), open **192.168.4.1**.
3. Choose the same `network.geojson` you load into the Rail Map app. It's converted on the phone and saved on the board.
4. Hold the right button again to turn Wi-Fi off.

Your network file stays on your phone and the board - it is never put in this repository.

## Buttons
* Right short: next page (signals / track view / status). Right hold: Wi-Fi upload on/off.
* Left short: pick road on a main/loop or Up/Down line pair (auto -> one road -> the other -> auto).
* Left hold: all signals on/off. On the status page, left short changes brightness.

## After changing the phone app's logic
Run `python tools/make_device_page.py` so the board's converter matches.
