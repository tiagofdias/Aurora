# Aurora for Android

One app for phones, tablets and Chromecast with Google TV. The phone app also casts to older Chromecasts.

## Layout

- `core/`: plain Kotlin, no Android. Playlists (Xtream and M3U), one entry per channel with its versions, countries, movies and series (and which are in English), games, backup servers, the relay a Chromecast reads from, and the playlist form a phone fills in for the TV. Tested on its own.
- `app/data/`: saved settings, playlists and the guide.
- `app/player/`: ExoPlayer and VLC behind one `Engine` interface, and `PlayerController`, which picks between them. When a stream fails it tries the other engine, then the channel's other versions, then backup servers. It also watches how a live channel plays (`StreamHealth` in `core/`) and moves to another version when it keeps stopping, unless you picked the version by hand.
- `app/cast/`: casting. The phone relays the stream, so Google's standard receiver can play it.
- `app/ui/`: `phone/`, `tv/`, and what they share in `common/`.

## Build

Needs JDK 17 or later and the Android SDK (platform 36).

    gradle :app:assembleRelease -PauroraKeystore=/path/aurora.jks -PauroraPassword=...

Keep the same signing file for every release, or updates won't install over the old version.

## Test

    gradle -PcoreOnly :core:test
    AURORA_SERVER=http://... gradle :app:testDebugUnitTest

The second one walks the phone and TV screens against an Xtream server that accepts `u` / `pw`, and saves pictures in `app/build/screens`. `-PforceTv` builds a debug app that shows the TV screens on a phone emulator, and `-Pabis=x86_64` builds for one.

## Licence

Includes FFmpeg audio decoders (GPL 3), so the app as a whole is GPL 3. Media3 is Apache 2.0, libVLC is LGPL 2.1, Manrope is SIL OFL.
