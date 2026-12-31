# Antimatter Shaders 1.21.1 for NeoForge

Shader packs in OptiFine and Iris format on Antimatter, for Minecraft Java 1.21.1. Version 0.5.1. This branch holds the edition for NeoForge; every Minecraft version and mod loader has a branch of its own, [`main`](https://github.com/vancevoj/antimatter-shaders) lists them and has the changelog.

## Use

Put `antimatter-shaders-neoforge-1.21.1-0.5.1.jar` in the `mods` folder, next to Antimatter for the same version. Packs go into the `shaderpacks` folder. K switches them on and off.

## Build

JDK 21. Antimatter Shaders is compiled against Antimatter. Check out the branch `1.21.1` of `antimatter` next to this folder and run `./gradlew neoforge` there, then here:

```
./gradlew build
```

When Antimatter lies somewhere else than in `../antimatter`, say where: `./gradlew build -PamDir=FOLDER-OF-ANTIMATTER/build/neoforge`. The jar ends up in `build/libs/antimatter-shaders-1.21.1-0.5.1.jar`; the released file is the same jar with the loader in its name. `./gradlew test` runs the unit tests alone.

## Where things are

| Folder | What |
|---|---|
| `src/main/java` | Antimatter Shaders |
| `src/main/resources` | texts, shaders of its own, the list of patches, the two packs that come with it |
| `src/test` | unit tests; `src/test/packs` has the two packs as earlier versions had them |
| `libs` | the published API of Distant Horizons (LGPL 3), only to compile against |
| `gradle.properties` | versions of the mod, Minecraft and NeoForge |

## License

[PolyForm Shield 1.0.0](LICENSE.md): use, change and share it for anything except a competing product. Shader packs belong to their authors and have their own licenses.

Required Notice: Copyright 2026 vancevoj (https://antimatter.rip)

NOT AN OFFICIAL MINECRAFT PRODUCT. NOT APPROVED BY OR ASSOCIATED WITH MOJANG OR MICROSOFT.
