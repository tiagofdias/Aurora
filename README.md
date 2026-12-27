# Aurora

A calm, fast IPTV player for phones, Google TV, Chromecast and Windows. It has no channels of its own: you add the playlist from your provider.

[![Watch the demo](demo/preview.webp)](demo/aurora-demo.mp4)

[Watch the video](demo/aurora-demo.mp4) or [see the pictures](demo).

## Download

| Device | File |
| --- | --- |
| Android phone or tablet | [Aurora-Phone.apk](https://github.com/tiagofdias/Aurora/raw/android/Aurora-Phone.apk) |
| Google TV or Android TV | [Aurora-GoogleTV.apk](https://github.com/tiagofdias/Aurora/raw/android/Aurora-GoogleTV.apk) |

Needs Android 8 or newer. Open the file on the device and allow the installation when Android asks.

Aurora finds later versions by itself. When there is one, an **Update now** button shows on Home and in Settings.

## Code

| Folder | App |
| --- | --- |
| [`android/`](android) | Phones, tablets, Google TV and casting to Chromecast (Kotlin) |
| [`windows/`](windows) | Windows desktop (Rust) |

Each folder has a README that says how to build it. The [`android` branch](https://github.com/tiagofdias/Aurora/tree/android) only holds the files that installed copies of Aurora download when they update.

## Licence

[GPL 3](LICENSE). The libraries, video engines and the Manrope font keep their own licences, listed in each folder's README.
