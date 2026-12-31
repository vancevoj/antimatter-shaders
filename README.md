# Antimatter Shaders 26.4.1 for NeoForge

Shader packs in OptiFine and Iris format on Antimatter, for Minecraft Java 26.4.1. Version 0.5.1. This branch holds the edition for NeoForge; every Minecraft version and mod loader has a branch of its own, [`main`](https://github.com/vancevoj/antimatter-shaders) lists them and has the changelog.

## Use

Put `antimatter-shaders-neoforge-26.4.1-0.5.1.jar` in the `mods` folder, next to Antimatter for the same version. Packs go into the `shaderpacks` folder. K switches them on and off.

## Build

You need a JDK, 21 or newer. Antimatter Shaders is compiled against Antimatter. Check out the branch `26.4.1` of `antimatter` next to this folder and run `./gradlew neoforge` there, then here:

```
./gradlew build
```

When Antimatter lies somewhere else than in `../antimatter`, say where: `./gradlew build -PamDir=FOLDER-OF-ANTIMATTER/build/neoforge`. The jar ends up in `build/antimatter-shaders-neoforge-26.4.1-0.5.1.jar`.

## Where things are

| Folder | What |
|---|---|
| `src/main/java` | Antimatter Shaders |
| `src/main/resources` | texts, shaders of its own, the list of patches, the two packs that come with it |
| `libs` | the published API of Distant Horizons (LGPL 3), only to compile against |

## License

[PolyForm Shield 1.0.0](LICENSE.md): use, change and share it for anything except a competing product. Shader packs belong to their authors and have their own licenses.

Required Notice: Copyright 2026 vancevoj (https://antimatter.rip)

NOT AN OFFICIAL MINECRAFT PRODUCT. NOT APPROVED BY OR ASSOCIATED WITH MOJANG OR MICROSOFT.
