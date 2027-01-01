# BiliDisc

BiliDisc is a Fabric mod for Minecraft 26.2 that records a Bilibili video page onto a
custom music disc and plays its audio from a vanilla jukebox.

## Features

- Craft a **blank disc** from paper and black dye.
- Right-click a blank disc to enter a BV number, AV number or full `bilibili.com` video URL.
- Choose a page (multi-part video) and record it onto the disc.
- Play the recorded disc in a vanilla jukebox; nearby players hear the audio.
- Recorded discs keep the original video title and page as a tooltip.
- Optional Bilibili cookie for higher-quality audio; the cookie is never required.
- Pure-Java AAC-LC and HE-AAC decoding with JAAD; ffmpeg is only an optional fallback for
  unsupported AAC profiles.
- Client settings for audio quality, prefetch, HUD, cache size and volume.
- Server settings for playback range, duration limit and recording/clearing permission.
- Optional [Mod Menu](https://modrinth.com/mod/modmenu) integration for the settings screen.

## Requirements

| Component | Version |
| --- | --- |
| Minecraft | 26.2 |
| Fabric Loader | 0.19.3 or newer |
| Java | 25 |
| Fabric API | 0.157.0+26.2 |
| Mod Menu (optional) | 20.0.5 or newer |

## Build

```sh
# Windows
gradlew.bat build

# Linux / macOS
./gradlew build
```

The mod jar is written to `build/libs/bili-disc-0.1.0.jar`.

## Install

Copy the jar into the `mods/` directory of both the client and the server, then restart.
Audio playback and the recording UI run on the client; the server stores the disc data and
coordinates playback sessions. The mod does not work if only one side is installed.

## Usage

1. Craft a blank disc with paper and black dye.
2. Right-click the disc and enter a BV/AV number or a full Bilibili video URL.
3. Select the page to record.
4. Put the recorded disc into a jukebox.

The player who records the disc does not need a Bilibili account. Without a cookie the mod
uses the anonymous audio streams; the available quality depends on Bilibili and the region.

## Settings

Client settings are stored in `config/bilidisc-client.json` in the game directory and can be
opened from Mod Menu when it is installed:

- **Audio quality**: Auto, High (192K), Medium (132K) or Low (64K).
- **Prefetch after recording**: download the audio in advance so the first playback starts
  sooner.
- **HUD**: show the current playback state and download progress.
- **Cache**: cache size limit and a button to clear the cache.
- **Volume**: local playback volume multiplier.

Server settings are read from the server config directory. They control the playback range,
maximum recording duration and whether recording/clearing requires operator permission.

## Privacy

- The optional cookie is stored only on the local machine, as `SESSDATA`, one value per
  operating-system user.
- `SESSDATA` is sent only to `api.bilibili.com` for account and video metadata requests.
- Audio CDN and avatar requests never include the cookie.
- The cookie is never written to a disc, chat, server data or logs, and is never uploaded.
- The server never contacts Bilibili; it only validates and stores the audio descriptor.
- The cookie file is not encrypted. Treat it like a password and clear it from the settings
  screen when it is no longer needed.

## Limitations

- `b23.tv` short links are not supported; paste the full `bilibili.com/video/...` URL or the
  BV/AV number instead.
- Playback is not streamed: the client downloads and decodes the complete audio before
  playing. The first uncached playback may miss the beginning while it downloads.
- Audio availability and quality depend on Bilibili, the account and the region.
- AAC-LC and HE-AAC streams are decoded in pure Java. A stream whose AAC profile is
  unsupported by JAAD needs `ffmpeg` on `PATH`; without it, that stream cannot be played.
- Comparator output is not an exact match for the real song length.
- Multi-account cookies and automatic browser-cookie import are not supported.

## Project layout

- `src/main/java/com/colin101/bilidisc/BiliDisc.java` — common mod entry point.
- `src/main/java/com/colin101/bilidisc/client/BiliDiscClient.java` — client entry point.
- `src/main/java/com/colin101/bilidisc/client/` — screens, client audio and Mod Menu bridge.
- `src/main/java/com/colin101/bilidisc/server/` — recording and playback sessions.
- `src/main/resources/fabric.mod.json` — mod metadata and entry points.
- `src/main/resources/assets/`, `src/main/resources/data/` — models, textures, language files,
  recipe and jukebox song.

## License

MIT. See [LICENSE](LICENSE).
