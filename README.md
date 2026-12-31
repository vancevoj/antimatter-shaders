# Antimatter Shaders 1.21.1 without a mod loader

Shader packs in OptiFine and Iris format on Antimatter, for Minecraft Java 1.21.1. Version 0.5.1. This branch holds the edition without a mod loader; every Minecraft version and mod loader has a branch of its own, [`main`](https://github.com/vancevoj/antimatter-shaders) lists them and has the changelog.

## Use

Install Antimatter 1.21.1 first, then double-click `antimatter-shaders-1.21.1-0.5.1-standalone.jar`: it joins the "Antimatter 1.21.1" entry of the Minecraft Launcher. Packs go into the `shaderpacks` folder. K switches them on and off.

## Build

You need a JDK, 21 or newer. Antimatter Shaders is compiled against Antimatter. Check out the branch `1.21.1` of `antimatter` next to this folder and run `./gradlew standalone` there, then here:

```
./gradlew build
```

When Antimatter lies somewhere else than in `../antimatter`, say where: `./gradlew build -PamDir=FOLDER-OF-ANTIMATTER/build/standalone`. The jar ends up in `build/antimatter-shaders-1.21.1-0.5.1-standalone.jar`.

## Where things are

| Folder | What |
|---|---|
| `src/main/java` | Antimatter Shaders |
| `src/main/resources` | texts, shaders of its own, the list of patches, the two packs that come with it |
| `src/installer` | what runs on a double-click |

## License

[PolyForm Shield 1.0.0](LICENSE.md): use, change and share it for anything except a competing product. Shader packs belong to their authors and have their own licenses.

Required Notice: Copyright 2026 vancevoj (https://antimatter.rip)

NOT AN OFFICIAL MINECRAFT PRODUCT. NOT APPROVED BY OR ASSOCIATED WITH MOJANG OR MICROSOFT.
