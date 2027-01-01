# Antimatter Shaders 1.12.2

Adds Cinema and Vivid to Antimatter on the Minecraft Java 1.12.2 client. Version 0.5.1. This branch includes the Forge and standalone editions. [Other versions and changelog](https://github.com/vancevoj/antimatter-shaders).

## Install

Use Java 8 for the game. Install [Antimatter](https://github.com/vancevoj/antimatter) for 1.12.2 first. With Forge, put the matching shader jar next to Antimatter in the client mods folder. Without a loader, open the standalone shader jar after installing Antimatter.

Choose Cinema or Vivid in Video Settings. Each pack remembers its own Low, Medium or High setting. This edition supports the two built-in packs in the Overworld.

## Build

Start with JDK 21. The Gradle wrapper is included. The first build downloads any missing dependencies.

Check out the `1.12.2` branch of `antimatter` in `../antimatter` and run the matching task there first. To build every edition, run `./gradlew build` in both folders, starting with Antimatter. Set `-PamDir=/path/to/antimatter` to use another checkout.

```sh
./gradlew forge
./gradlew standalone
./gradlew build
```

On Windows, use `gradlew.bat`. Each edition task builds one jar. `build` builds and checks all editions. The jars are in `build/`. Run `./gradlew check` to check the packaged files against their Java, loader and installer requirements.

## Source

Each edition combines `common` with every folder named for that edition. Gradle rejects duplicate paths within an edition. Edit the source folders directly. Gradle assembles working copies under `build/`.

| Folder | Contents |
|---|---|
| `common` | Files shared by all editions |
| `forge` | Forge only |
| `standalone` | standalone only |
| `buildSrc` | Java code for assembling, building and checking each jar |

## License

[PolyForm Shield 1.0.0](LICENSE.md) applies to this source. Shader packs belong to their authors and have their own licenses.

Required Notice: Copyright 2026 vancevoj (https://antimatter.rip)

NOT AN OFFICIAL MINECRAFT PRODUCT. NOT APPROVED BY OR ASSOCIATED WITH MOJANG OR MICROSOFT.
