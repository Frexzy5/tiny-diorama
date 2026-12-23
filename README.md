<p align="center">
  <img src="docs/logo.png" width="160" alt="Tiny Diorama logo">
</p>

<h1 align="center">Tiny Diorama</h1>

<p align="center">Press a key and your surroundings become a small model on a stand. Turn it, light it, and save it as a photo or video.</p>

<p align="center">
  <img src="docs/snow-globe.webp" width="640" alt="A village in a rotating snow globe">
</p>

| Night light | Snow globe at night |
| :---: | :---: |
| ![Round model with glowing lamps](docs/night.jpg) | ![Snow globe in the dark](docs/globe-night.jpg) |

## Features

- **Cut-outs** from 16 to 256 blocks: square, round, or in a snow globe with falling snow
- **Miniature look** with depth of field, soft shadows and glowing lamps
- **Light and backdrop** to choose from, independent of the time of day in your world
- **Photos** at least 2160 pixels high
- **Videos** of one full turn: 8 seconds, Full HD, loops seamlessly
- **Caves and the Nether** work too, the ceiling is taken off for you

## Installation

Requires Minecraft 26.4.1, [Fabric Loader](https://fabricmc.net/use/) and [Fabric API](https://modrinth.com/mod/fabric-api).
Download the jar from [Releases](https://github.com/Frexzy5/tiny-diorama/releases/latest) and put it into your `mods` folder. The mod is client-side only.

Videos work out of the box on Windows. On Linux and macOS, [ffmpeg](https://ffmpeg.org) has to be installed.

## Controls

Press <kbd>F9</kbd> in a world to open the photo mode. The key can be changed in the controls menu.

| Input | Action |
| --- | --- |
| Drag | Rotate |
| Right drag | Move the view |
| Scroll | Zoom |
| Click | Focus on that spot |
| Arrow keys | Move the cut-out over the land |
| <kbd>H</kbd> | Hide the menu |

Photos and videos are saved in your `screenshots` folder. Click the message that appears afterwards to open the file or the folder.

## Good to know

- On servers, blocks that are out of sight, such as ores and closed caves, are shown as plain ground. Your own worlds are shown as they are.
- Shader packs do not affect the model, it has its own lighting.
- Particles and beacon beams are left out, and mobs stand still in videos.
- Only loaded chunks can be shown.
- Not tested yet: this version on a real multiplayer server, and videos on Linux and macOS.

## Building

Needs JDK 25.

```sh
./gradlew build
```

The jar ends up in `build/libs`. See [CONTRIBUTING.md](CONTRIBUTING.md) if you want to change something.

## License

[MIT](LICENSE)
