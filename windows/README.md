# Aurora IPTV

A native desktop IPTV player written in Rust. The interface is drawn with
[Slint](https://slint.dev) straight on the GPU: no webview, no Electron, no
browser engine. Video is played by three engines that live inside the app's own
process and render into the same OpenGL surface as the interface:

- **MDK** (default) — small, fast, hardware-decoding first.
- **mpv** (libmpv) — the fallback for odd streams.
- **VLC** (libVLC) — plays almost anything else.

Switch per channel or title from the player bar, or change the default in
Settings. An engine is loaded only when something plays.

No external player is launched, ever.

## What it does

- Opens on a Home screen, not on a stream: a greeting, what is playing (if
  anything), Continue watching for movies and episodes you stopped, the newest
  movies and series, the channels you watched last, your favorites and a
  shortcut into each country. Nothing plays until you pick something. A rail on
  the left switches between Home, Live TV, Movies and Series (Ctrl 1 to 4) and
  opens Settings.
- Games on TV on Home: the matches Portuguese channels show this week, from the
  [MATCH-FINDER](https://github.com/tiagofdias/MATCH-FINDER) feed (read at start
  and every 2 hours, kept for offline starts). Each channel is matched to your
  playlist by name; click a game to tune in. Channels you don't have are greyed.
- Movies and series from the playlist: Xtream Codes VOD and series, and the
  movie and episode entries of M3U playlists (`/movie/`, `/series/`, `S01E02`).
  A poster grid with categories, Recently added and search; a page per title
  with its plot, cast, seasons and episodes. Playback has a timeline, ±10/30 s
  skips, resume where you stopped, Start over, watched ticks on episodes, and
  the next episode starts on its own after a 10-second countdown.
- M3U / M3U8 playlists from a link or a file, and Xtream Codes logins
  (server, username, password).
- Countries instead of categories when the provider prefixes them (PT, PTI, UK|,
  USI...): the sidebar lists Portugal, United States... and a country shows all
  its channels, each once. Edit lists the countries: tick to hide them, drag to
  reorder; the provider's categories never show.
- One entry per channel: "Sport 1", "Sport 1 HD", "Sport 1 4K", "Sport 1 ᴿᴬᵂ" are
  folded together, listed in one category only, and the version with the best
  quality in its name plays. Feed labels the provider puts in front ("MEO:",
  "VO:", "VIP:", "4K:") don't split a channel either, and empty event slots
  ("NO EVENT STREAMING") and heading rows ("##### SPORTS #####") are left out.
  If the version that opens fails, or keeps stopping, the next one opens on
  its own. When every version struggles it settles on the best of them for ten
  minutes. A version you picked by hand is only left when it stops working.
- A light on the player says how the channel is doing: Stable, Unstable or
  Stopped, with the stops and lost picture of the last minute below it.
- Countries list their main channels in the usual national order first (RTP1,
  RTP2, SIC, TVI... for Portugal; Freeview, TDT, TNT order for the UK, Spain,
  France; also Germany, Italy, Brazil, Netherlands, Belgium). "Arrange" above a
  list lets you drag channels into your own order (Alt+Up/Down moves the
  highlighted one), kept per list and per playlist, Favorites included.
- A Version menu under the player when a channel has several: Automatic (the
  best one by name) or any version by hand, remembered per channel.
- Countries (or categories, for playlists without countries) you can reorder by dragging and hide (tick several, Shift+click a range, or search and "Select shown") from the
  sidebar's Edit button, saved per playlist. Hidden ones leave All channels
  and search; favorites keep their channels.
- Groups, instant search (several words, ranked), favorites, recently watched.
- Now/next programme line for Xtream channels.
- Full-screen mode with a broadcast-style lower third and channel zapping.
- Reads per-channel request headers from playlists (`#EXTVLCOPT:http-user-agent`,
  `http-referrer`, `http-origin`, `#EXTHTTP`, `#KODIPROP:...stream_headers`,
  `url|User-Agent=...&Referer=...`) and sends them on every playlist and segment request.
- If a channel won't open on MDK (some DASH `.mpd` streams, for example), it
  retries on mpv and remembers that the channel needs mpv.
- Channels the playlist marks as DRM-encrypted (Widevine, PlayReady, ClearKey)
  are not decrypted; Aurora says so instead of failing vaguely.
- Backup server addresses per playlist. Add them when you create the playlist or
  under Settings > Playlists > server button. Aurora checks every address each time it
  starts and right after a channel or refresh fails. When the address in
  use stops answering it moves to the fastest working one, rewrites channel links,
  favorites and recents, and keeps playing. An address that failed every check for
  3 days is removed (never the one in use or the last one that works).
- Remembers volume, engine and settings.
- Playlists are cached locally and refreshed in the background after 12 hours.

## Build and run on Windows

You need the Rust toolchain (`rustup`, MSVC or GNU target) and Windows 10 1803
or later.

```powershell
cd windows
powershell -ExecutionPolicy Bypass -File scripts\setup-windows.ps1 -Build
.\target\release\aurora-iptv.exe
```

`setup-windows.ps1` builds the app (`-Build`), then downloads the engines and
puts them in `target\release\engines\`:

| File | From |
| --- | --- |
| `mdk.dll`, `ffmpeg-8.dll`, `libass.dll` | MDK SDK, SourceForge `mdk-sdk/nightly` |
| `libmpv-2.dll` | latest `mpv-dev-x86_64` build, SourceForge `mpv-player-windows/libmpv` |
| `vlc\libvlc.dll`, `vlc\libvlccore.dll`, `vlc\plugins\` | NuGet `VideoLAN.LibVLC.Windows` (encoders, streaming output, Lua and interface plugins left out) |

It uses 7-Zip if installed, otherwise fetches the official stand-alone `7zr.exe`.
Run it again with `-Force` to update the engines.

To ship the app, copy `aurora-iptv.exe` and its `engines` folder together.
If an engine is missing the app still works with the others and says which one is missing.

### Installer

`installer/aurora.nsi` packs a ready folder (Aurora.exe and `engines`) into one
setup file with [NSIS](https://nsis.sourceforge.io), on Windows or Linux:

```
makensis -DAPP_DIR=/path/to/Aurora -DVERSION=0.1.0 -DOUT=/path/to/Aurora-Setup.exe installer/aurora.nsi
```

It installs for the current user in `%LOCALAPPDATA%\Programs\Aurora IPTV`, adds
desktop and Start menu shortcuts and an uninstaller, and leaves settings and
playlists alone. Running a newer one updates in place.

### Linux and macOS

The code is cross-platform. Put `libmdk.so.0` / `libmdk.dylib` and
`libmpv.so.2` / `libmpv.2.dylib` and `libvlc.so.5` next to the executable, in an `engines`
folder, or anywhere the system loader finds them, then `cargo run --release`.

## Keyboard

| Keys | Action |
| --- | --- |
| Ctrl 1 to 4 | Home, Live TV, Movies, Series |
| ↑ ↓ | Move through the list (zap channels in full screen) |
| Enter | Play the highlighted channel |
| Page Up / Down | Jump a page, or zap in full screen |
| Space | Pause or resume |
| F or F11 | Full screen |
| Esc | Leave full screen or clear the search |
| Ctrl F or / | Search channels, movies or series |
| ← / → | Back 10 s, forward 30 s (movies and episodes) |
| N | Next episode |
| Esc | Back from a movie or a title page |
| M | Mute |
| + / − | Volume |
| S | Add or remove the current channel from favorites |

## How it stays light

- One process, one OpenGL context. Each engine renders into a single reused
  off-screen texture that Slint composites; no copies through the CPU.
- The window only repaints when a new video frame arrives or the interface
  changes. Idle, the app uses no CPU.
- The channel list is a lazy model: rows are built only for what is on screen,
  so a 50,000-channel playlist costs the same to scroll as a 50-channel one.
- Channel logos are never downloaded. Posters are decoded in the background,
  shrunk to 180×270, 64 at most in memory.
- One movie or series catalogue is in memory at a time; Home's shelves keep
  only the dozen titles they show.
- Hardware decoding is on by default (D3D11/DXVA/CUDA on Windows,
  VideoToolbox on macOS, VAAPI on Linux), with software fallback.
- mpv's own scripts, menus and on-screen display are switched off.
- Release builds use fat LTO, one codegen unit, `panic = abort` and are stripped.

## Settings and data

Settings live in `%APPDATA%\Aurora\Aurora IPTV\config\config.json`
(`~/.config/auroraiptv` on Linux, `~/Library/Application Support/app.Aurora.Aurora-IPTV`
on macOS). Cached playlists sit next to it.

Environment variables for troubleshooting:

- `AURORA_DEBUG=1` — verbose engine logs on stderr.
- `AURORA_MPV_OPTIONS="key=value;key=value"` — extra options passed to mpv.

## Project layout

```
src/
  main.rs          window and renderer setup
  app/             app state and callbacks: player, live TV, Home and its shelves, movies and series, playlists
  games.rs         games on TV: reads the MATCH-FINDER feed
  vod.rs           movies and series: catalogues, M3U split, Xtream parsing
  video/           engine trait, MDK, libmpv and libVLC bindings, GL helpers
  playlist/        M3U parser, Xtream Codes client
  failover.rs      backup server checks and switching
  health.rs        how well a stream plays, and which version to go on with
  library.rs       groups, search, lazy channel model
  logos.rs         background poster loader and cache
  config.rs        settings and playlist cache
  net.rs           HTTP (ureq + rustls)
ui/                Slint interface, icons, Manrope font
installer/         Windows installer (NSIS)
scripts/           Windows engine setup
```

## Licences

- **MDK** is free for open-source and non-commercial software. A commercial
  product needs a licence from its author (see the MDK SDK README).
- **libVLC** is LGPL 2.1, loaded at run time from `engines\vlc`.
- **libmpv** builds from `mpv-player-windows` are GPL. Fine for personal use;
  distributing the app with them means following the GPL.
- **Slint** is used under its royalty-free licence (which asks for a "Made with Slint" credit, for example in an About box) or GPLv3.
- **Manrope** font: SIL Open Font License (`ui/fonts/OFL.txt`).
