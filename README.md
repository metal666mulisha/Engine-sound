# Rail Map

Android app (S23 Ultra) showing your live position on your recorded rail network:
interpolated km, signals ahead with distances, speed boards, neutral sections and level crossings.

- The network data is NOT in this repo. Load `network.geojson` from inside the app (☰ → Load network file); it stays saved on the phone.
- Rebuild the data after new recordings: `python3 tools/build_network.py <folder with .gpx files> <output folder>`
- APK is built by GitHub Actions (Actions tab → latest run → RailMap-apk).
