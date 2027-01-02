# Antimatter Shaders changelog

## Next version | Minecraft 1.21.1 and 26.4.1, for NeoForge, Fabric and without a mod loader

- Antimatter Cinema and Antimatter Vivid have a new option Clouds: Shader, Vanilla or Off. Vivid can have the volumetric clouds of Cinema, and with Vanilla the clouds of other mods, such as Better Clouds, are in the picture.
- Antimatter Cinema and Antimatter Vivid have a new option Pixel shadows: Off, 8x8, 16x16 or 32x32. Shadows come in squares that lie on the grid of the blocks, like the texels of their textures.
- Antimatter Cinema and Antimatter Vivid: water seen from high above is calm, with a soft light of the sun on it. The waves lay in it as a pattern of crossing lines.
- With the zoom or a spyglass, Distant Land has the pictures of its blocks with shader packs too, and where you have been the real chunks are there with everything you built.
- Antimatter Cinema and Antimatter Vivid: you see falling water flow, near you and far away.
- 1.21.1: shader packs that use functions of OpenGL 4, such as Mellow, work on graphics cards that end at OpenGL 3.3. ([#18](https://github.com/vancevoj/antimatter/issues/18))
- 1.21.1: shader packs work on computers where the driver gives Minecraft exactly the OpenGL 3.2 it asks for. Every pack failed there with an error about layout(location). ([#12](https://github.com/vancevoj/antimatter-shaders/issues/12))
- 1.21.1: the hand and what it holds no longer disappear with a shader pack next to mods that hold the hand back until the world is drawn, as some that put generated frames between the real ones do. ([#36](https://github.com/vancevoj/antimatter/issues/36))
- Antimatter Cinema and Antimatter Vivid: Distance haze goes from 0 to 2, over Distant Land too.
- 26.4.1: what other mods draw into the world with shaders of their own is in the picture with every shader pack. Better Clouds works with Cinema and Vivid when Clouds is set to Vanilla.
- Antimatter Shaders speaks Spanish when Minecraft does, for Spain and for every country in Latin America.
- 1.21.1: Bliss 3.0.0 has its water near you again. Packs that test the transparency themselves got a fixed value instead of their own, and Bliss gives its water less than that.

## Next version | Minecraft 26.3, for NeoForge, Fabric and without a mod loader

- The first version for 26.3, with Antimatter Cinema and Antimatter Vivid and everything else that 26.4.1 has. Shader packs need Vulkan: choose it as Graphics API in Video Settings and start the game again. Minecraft 26.3 uses OpenGL by default.

## Next version | Minecraft 1.20.1, for Forge, Fabric and without a mod loader

The first files for 1.20.1. This is what is new since its source code came out.

- Antimatter Cinema looks like a camera and less like a painting, with clouds that fade softly into mountains, and water that is dark and murky and really flows. Low has the same clouds as Medium.
- With the zoom or a spyglass, Distant Land has the pictures of its blocks with shader packs too, and where you have been the real chunks are there with everything you built.
- Antimatter Cinema and Antimatter Vivid: you see falling water flow, near you and far away.
- Shader packs that use functions of OpenGL 4, such as Mellow, work on graphics cards that end at OpenGL 3.3. ([#18](https://github.com/vancevoj/antimatter/issues/18))
- Shader packs work on computers where the driver gives Minecraft exactly the OpenGL 3.2 it asks for. Every pack failed there with an error about layout(location). ([#12](https://github.com/vancevoj/antimatter-shaders/issues/12))
- The hand and what it holds no longer disappear with a shader pack next to mods that hold the hand back until the world is drawn, as some that put generated frames between the real ones do. ([#36](https://github.com/vancevoj/antimatter/issues/36))
- Antimatter Cinema and Antimatter Vivid: Distance haze goes from 0 to 2, over Distant Land too.
- Antimatter Cinema and Antimatter Vivid have a new option Clouds: Shader, Vanilla or Off. Vivid can have the volumetric clouds of Cinema, and with Vanilla the clouds of other mods, such as Better Clouds, are in the picture.
- Antimatter Cinema and Antimatter Vivid have a new option Pixel shadows: Off, 8x8, 16x16 or 32x32. Shadows come in squares that lie on the grid of the blocks, like the texels of their textures.
- Antimatter Cinema and Antimatter Vivid: water seen from high above is calm, ice looks the same near you and in Distant Land, and ice, glass, slime and every other see-through block in your hand looks right over water and ice.
- Bliss 3.0.0 works. ([#9](https://github.com/vancevoj/antimatter-shaders/issues/9))
- The outline of the block you look at is where the block is with packs that draw a smaller picture and enlarge it themselves. ([#7](https://github.com/vancevoj/antimatter-shaders/issues/7))
- Programs of packs with very many settings are much shorter, so other mods that search them no longer make the game stand still. ([#8](https://github.com/vancevoj/antimatter-shaders/issues/8))
- The quality of Antimatter Cinema and Antimatter Vivid has a lock too while Best Graphics is on, and the menus have the color you choose in Antimatter's settings.
- Antimatter Shaders speaks Spanish when Minecraft does.

## Next version | Minecraft 1.12.2, 1.8.9 and 1.7.10, for Forge and without a mod loader

What is new since their source code came out.

- Antimatter Cinema looks like a camera and less like a painting: real colors, softer clouds that fade into mountains, and water that is dark and murky and really flows.
- Antimatter Cinema and Antimatter Vivid: you see falling water flow, clouds stay behind it, and water seen from high above is calm with a soft light of the sun.
- Antimatter Cinema and Antimatter Vivid have a new option Clouds: Shader, Vanilla or Off. Vivid can have the volumetric clouds of Cinema, and Cinema the clouds of Minecraft.
- Antimatter Cinema and Antimatter Vivid have a new option Pixel shadows: Off, 8x8, 16x16 or 32x32. Shadows come in squares that lie on the grid of the blocks, like the texels of their textures.
- Antimatter Cinema and Antimatter Vivid: Distance haze goes from 0 to 2, over Distant Land too.
- Where you zoom in on a place you have been to, its real chunks are there with shader packs too, with everything you built.
- Antimatter Vivid: seen from above, lakes no longer shine through Minecraft's clouds.
- The color you choose in Antimatter's settings is the color of the shader pack menus too.

## 0.5.2 | Minecraft 1.21.1 and 26.4.1, for NeoForge, Fabric and without a mod loader

- 26.4.1: the world is no longer black with shader packs on AMD graphics cards with AMD's own driver, which is every AMD card on Windows. The driver's compiler lost values in long programs, now it gets them already simplified. This was so with nearly every pack, Antimatter Cinema and Vivid too. ([#5](https://github.com/vancevoj/antimatter-shaders/issues/5))
- 26.4.1: the game no longer crashes with "Index (7) is greater than or equal to list size (7)" when a pack is on. It happened when somebody in view wore enchanted armor and you held something in your hand. ([#4](https://github.com/vancevoj/antimatter-shaders/issues/4))
- 1.21.1 on graphics cards other than NVIDIA: packs look as they are meant to when they rely on a variable starting at zero. Bliss had a black sky and black shadows on AMD graphics with Mesa (Linux). NVIDIA's driver starts them at zero by itself, others do not have to, so it is now written into the programs.
- 1.21.1 with Distant Horizons 3.5.0: the game no longer crashes when a shader pack is on. That version keeps its land in another layout, which packs cannot read. It is now asked for the one they can, and gets its own back when shaders go off.
- 1.21.1 with Distant Horizons: a pack that draws its own clouds, such as Bliss, no longer has Distant Horizons' block clouds in front of them.
- 1.21.1 with Create Aeronautics (and everything else that uses Sable): ships cast shadows with shader packs.
- 1.21.1: Create's Ponder window shows its scene again while a shader pack is on. The blocks in it were drawn with the pack's program for land, which only works in the world. ([Antimatter #13](https://github.com/vancevoj/antimatter/issues/13))
- The files for 26.4.1 also run on Minecraft 26.4, on Fabric and on NeoForge.
- Antimatter Cinema: clouds that come out from behind a mountain or a wall are there at once and keep a clean edge. When you stood as high as the clouds, they stopped short of it in large squares and only filled in slowly.
- Antimatter Cinema: clouds fade softly into mountains that reach into them and cover less of them, so cliffs and trees stay visible. Their edges stay clean while you move and turn. Medium and High are finer, and Low has the same clouds as Medium.
- The shader pack menu shows the name and the installed version of Antimatter Shaders in small text at the bottom right.
- Antimatter Cinema: no more clouds in the Nether and in the End.
- Antimatter Cinema looks like a camera and less like a painting: grass and leaves are olive and not neon green, the sky has less color, the shade is darker, and torches glow less orange.
- Antimatter Cinema: water is dark and murky, clear only at the shore, with long waves below the small ones, and the sun breaks into many small lights on it.
- Antimatter Cinema and Antimatter Vivid: water really flows, and the sun on it is soft and curved instead of hard dots. The ground no longer shows through it, also at the edge of ice. The water of Vivid is 15 percent darker.
- Antimatter Cinema and Antimatter Vivid: ice looks the same near you and in Distant Land.
- Antimatter Cinema and Antimatter Vivid: with Anti-Aliasing on, land in the distance stays calm while you move, also in full size.
- Antimatter Cinema and Antimatter Vivid: ice, glass, slime and every other see-through block in your hand looks right over water and ice. The water behind it was painted over it.
- Bliss 3.0.0 works, on 26.4.1 and on 1.21.1. It was black, because it declares some of its values in a new way. ([#9](https://github.com/vancevoj/antimatter-shaders/issues/9))
- The quality of Antimatter Cinema and Antimatter Vivid has a lock too while Best Graphics is on.
- The shader pack menus have the color you choose in Antimatter's settings.
- Antimatter Cinema: the shadow of the clouds fades on a mountain that reaches into them. It ended in a straight line.
- 1.21.1: the outline of the block you look at is where the block is with packs that draw a smaller picture and enlarge it themselves, such as Bliss with TAA_UPSCALING. ([#7](https://github.com/vancevoj/antimatter-shaders/issues/7))
- 1.21.1: programs of packs with very many settings, such as ARTShade, are up to 29 times shorter. They had up to 100,000 empty lines, and when another mod searched them, such as Colored Light, the game stood still. ([#8](https://github.com/vancevoj/antimatter-shaders/issues/8))
- Antimatter Cinema on Low: in high mountains the clouds were gone except for one near you that changed its shape. They reach the horizon now.

## 0.5.1 | Minecraft 1.21.1 and 26.4.1, for NeoForge, Fabric and without a mod loader

Goes with Antimatter 0.6.3.

- New setting Shadow Reuse in Antimatter's Video Settings. Until now the shadows of the land were drawn only every few frames, and there was no way to turn that off. With it off, which is the default now, the whole shadow map is drawn in every frame, as the pack was made for. The preset Performance keeps it on, because it is faster.
- Shader packs draw every pixel with the presets Default and Best Graphics. "Fast Rendering", which draws a smaller picture and enlarges it, is called Shader Upscaling now and is only on with the preset Performance.
- Fabric 26.4.1 with Fabric API: blocks no longer glow or look wrong because they carry the look of another block. This was so with every shader pack. ([#2](https://github.com/vancevoj/antimatter-shaders/issues/2))
- 1.21.1 with Sable or Create Aeronautics: no more trail and blur with Shader Upscaling on AMD graphics under Linux. ([#1](https://github.com/vancevoj/antimatter-shaders/issues/1))

## 0.5.0 | Minecraft 1.21.1 and 26.4.1, for NeoForge, Fabric and without a mod loader

Requires Antimatter 0.5.11 or newer. Tested with Antimatter 0.6.1.

- Antimatter Cinema: new clouds. They have real volume, are lit by the sun, drift with the wind and throw their shadows on the land. You can fly through them and above them.
- Antimatter Cinema: high in the sky there are only a few painted strokes now, and they move.
- Antimatter Cinema: beams of light through windows and at sunset. Stained glass, ice and slime color the light that falls through them, and glass shows the sky.
- Antimatter Cinema: darker and more dramatic light, deep blue water, and storms that really look like storms.
- Antimatter Vivid: brighter and more colorful, clearly different from Cinema.
- Antimatter Cinema and Antimatter Vivid: new rain, thin and see-through. It no longer turns the land white, and you see it in front of water too.
- Antimatter Cinema and Antimatter Vivid: leaves close to you no longer blink and look grainy when you move.
- Antimatter Cinema and Antimatter Vivid: animals, monsters, players, chests and what you hold stand in the same light as the land. White sheep and chickens keep their pattern.
- Antimatter Vivid: clouds you look down on are no longer covered by the water below them.
- For authors of native packs: a volume of noise, passes that remember their last picture, rain and snow of your own, and colored light through glass. All of it is in [Native Antimatter packs](docs/NATIVE-PACKS.md).

## 0.4.9 | Minecraft 1.21.1 and 26.4.1, for NeoForge, Fabric and without a mod loader

Requires Antimatter 0.5.11 or newer. Tested with Antimatter 0.6.0.

- Antimatter Cinema and Antimatter Vivid: placed lamps give what they light their own colour. Soul torches shine blue, copper torches and copper lanterns green, redstone torches red, lava orange. Walls keep a colour out. Before, only the lamp in your hand did this.
- Antimatter Cinema and Antimatter Vivid: animals, monsters, villagers, minecarts, dropped items and chests cast real shadows on the usual quality level. Before, only the player did. When a lot is around, what looks largest from where you stand casts first.
- Antimatter Cinema and Antimatter Vivid: copper bulbs shine warm in every stage of rust, and cakes with a candle, glow lichen, ender chests, end portals and a few more have a colour of their own.
- Fast Rendering: snowy slopes and forests in Distant Land no longer flicker with shader packs. Snowy leaves nearby flicker less while you stand still.
- With Antimatter 0.6.0, the preset Best Graphics chooses the quality of Antimatter Cinema and Antimatter Vivid, so that the game keeps the refresh rate of your monitor.
- 1.21.1: a shader pack stays ready when you switch it off or change to another one, so switching back to it no longer stutters.
- 1.21.1: Antimatter Cinema and Antimatter Vivid are made ready while a world loads, so switching them on for the first time stutters less.
- 1.21.1: when you change the options of a pack, the old picture stays until the new one is ready. Before, the game went on without the pack for a while.
- 26.4.1: fixed a rare crash when a shader pack was switched on at the moment land with water was being built. Switching a pack on also no longer ends now and then with shaders turned off by an error.
- 26.4.1: the pack you have chosen is made ready while you are in the menus, also when shaders are off.
- 26.4.1: switching a pack on for the first time stutters less.

## 0.4.8 | Minecraft 1.21.1 and 26.4.1, for NeoForge, Fabric and without a mod loader

Requires Antimatter 0.5.11 or newer. Native packs are tested with Antimatter 0.5.20.

- New: two shader packs come with Antimatter Shaders, Antimatter Cinema and Antimatter Vivid. They are in the list as soon as the mod is installed, there is nothing to download.
- New: native Antimatter packs. A pack that brings `shaders/antimatter.json` is read in Antimatter's own format, made for speed, on both Minecraft versions from the same files. Put it into the shaderpacks folder and choose it like any other pack. Packs for OptiFine and Iris work as before, and one can switch between the two kinds in the game.

## 0.4.7 | Minecraft 1.21.1 and 26.4.1, for NeoForge, Fabric and without a mod loader

Requires Antimatter 0.5.11 or newer.

- 1.21.1: switching a shader pack on no longer freezes the game. The first switch could stand still for more than ten seconds. Now the game goes on with the picture it had until the pack is ready, and then changes over.
- 1.21.1: the pack you have chosen is made ready while you are in the menus, also when shaders are off. When you switch it on in the world for the first time, most of the work is done already. This needs Antimatter 0.5.20 or newer.
- 1.21.1: slimes, held blocks, enchanted items, rain and other things a pack has programs of their own for no longer stop the game in the picture that first shows them. This needs Antimatter 0.5.20 or newer.
- 26.4.1: the game no longer stands still for some seconds in the first picture of a large pack that is switched on for the first time.
- Fast Rendering: the packs of the Chocapic family, Super Duper Vanilla, Noble, Sildur's, Glimmer and others that calculate positions in their own way now take the movement of the smaller picture into account.
- Fast Rendering on Auto leaves MCVHSV2 at its full size, because its smear of colours was twice as wide.
- Known: on NVIDIA graphics cards the picture can still stutter for a few seconds when a pack is chosen in the middle of play and used for the first time.
- Known: 春 is up to 9 percent brighter by day with Fast Rendering on Auto.
- Known: on 1.21.1 Shrimple can show light stripes across the ground when it is chosen directly after Alpha Piscium. Choosing another pack and then Shrimple again, or starting the game again, helps.

## 0.4.6 | Minecraft 1.21.1 and 26.4.1, for NeoForge, Fabric and without a mod loader

Requires Antimatter 0.5.11 or newer.

- 1.21.1: geometry programs of a pack (.gsh) are used in every pack. 春 draws its land, and SoftVoxelsLite has its coloured lights.
- Fast Rendering: VanilleTix and Aurora Fantasy have their right colours, at every size. VanilleTix draws the smaller picture on Auto again.
- Fast Rendering: the brightness of Arc is closer to that of its full size.
- Fast Rendering: the reflection of a far shore no longer jumps from frame to frame in Photon.
- Fast Rendering: RenderPearl no longer has a false shadow on far grass.
- Fast Rendering on Auto leaves Ink Wash, VECTOR, Epoch, Back To Basics, exposa 5 and Alpha Piscium at their full size. Lines, film blur and blocks drawn in pixels were twice as coarse, the reflections of exposa 5 jumped, and Alpha Piscium was blurred and too dark in the shade.
- 1.21.1: Distant Land keeps its colours when a shader pack is switched off and on again. It could turn white until you changed the dimension.
- A full disk, a killed game or a second game in the same folder no longer leaves the settings empty.
- Known: 春 is up to 9 percent brighter by day with Fast Rendering on Auto.
- Known: on 1.21.1 Shrimple can show light stripes across the ground when it is chosen directly after Alpha Piscium. Choosing another pack and then Shrimple again, or starting the game again, helps.

## 0.4.5 | Minecraft 1.21.1 and 26.4.1, for NeoForge, Fabric and without a mod loader

Requires Antimatter 0.5.11 or newer.

- Fast Rendering: Super Duper Vanilla had a pink tint with it. Its colours are the same as at full size again.
- A pack may write the format of a buffer in a comment of one line. Until now such a format was not read.
- Translated programs no longer cause warnings about values without a start in the log of Mesa drivers.
- VanilleTix keeps its full size on Auto, its colours are wrong in a smaller picture.
- Known: VanilleTix still has wrong colours with a size chosen by hand.

## 0.4.4 | Minecraft 1.21.1 and 26.4.1, for NeoForge, Fabric and without a mod loader

Requires Antimatter 0.5.11 or newer.

- New: Fast Rendering in Video Settings, Advanced, for computers with a graphics card of their own. The pack draws a smaller picture and Antimatter puts the full size together from the last frames. It is on Auto from the start and then draws half of the width and height in Full HD and 1440p, 40 percent in 4K and a little more in small windows. Off, 67, 58 and 50 percent can be chosen, with Antimatter 0.5.13 also 40, 33 and 25. On graphics built into the processor there is nothing to set, because it would be slower there. If a pack's picture turns black again and again with it, the pack gets its full size back by itself.
- 1.21.1: packs that need compute programs now work: FastPBR, Noble, Reverie, Glimmer, RenderPearl, Shrimple, Just Colored Lighting, Allium, Arc, Alpha Piscium and OPAL. Solas and Rethinking Voxels have their coloured light. This needs OpenGL 4.3. Where it is missing (macOS, very old graphics cards) the Shader Packs screen says that the pack cannot run on this computer.
- 1.21.1: water looks the way the pack wants it in Nostalgia, which had no water surface at all, and in Super Duper Vanilla, I Like Vanilla, SoftVoxelsLite, VanillaPlus, UShader, Hysteria and Kappa.
- 1.21.1: packs without programs for Distant Land now draw it with their programs for near land, so it has the pack's light, water and sunset. Until now it showed an edge where the last real chunk ends.
- 26.4.1: Distant Land also shows in packs that leave the blocks to the game (Simple Saturation), is no longer almost black in Mello, and has no light line in the water where near and far meet.
- Distant Land with Sildur's Vibrant no longer lies in full fog.
- 1.21.1: the first load of a pack takes less time.
- The Shader Packs screen has tighter rows, and its pages change at once.
- Known: on 1.21.1 春 draws no land. RenderPearl's torches are white instead of yellowish.

## 0.4.3 | Minecraft 1.21.1 and 26.4.1, for NeoForge, Fabric and without a mod loader

Requires Antimatter 0.5.4 or newer.

- Render Scale in Video Settings now works with shader packs on 26.4.1 too, also on Auto. Until now packs were always drawn at full size there, which was too much for weaker graphics.
- 26.4.1: brightness and clouds that a pack keeps from earlier frames survive a change of the window size.
- With Render Scale some packs showed a thin line in the middle of the sky. It is gone.

## 0.4.2 | Minecraft 1.21.1 and 26.4.1, for NeoForge, Fabric and without a mod loader

Requires Antimatter 0.5.4 or newer.

- Distant Land of Antimatter 0.5.4 shows with shader packs too, in the look of the pack.
- New look for the Shader Packs screen and the settings of a pack, the same as Antimatter's Video Settings.
- While a pack compiles, a small panel in the game says how far it is. Switching shaders on and off says so too.
- 26.4.1: fixed a crash that could happen when shaders were switched on or off with Distant Land on.
- 26.4.1: the sides of grass blocks could be completely green with BSL, Solas, MakeUp and other packs. Their earth is back.
- 26.4.1: the key I opens the list of shader packs.
- 1.21.1: packs that read the picture under its old name were black and now show (PSX Shader, Lethal Shaders, Sildur's Enhanced Default, Tea, I Like Vanilla, Pegasus, aretrovision).
- 1.21.1: more packs compile that drivers with strict rules refused (Mello, Ebin Resurrected, Pastel).
- Known on 1.21.1: packs that need compute programs are not complete yet. Just Colored Lighting has no light from torches at night, and Glimmer, Allium, Arc, Alpha Piscium, OPAL, Shrimple and Reverie do not look right.

## 0.4.1 | Minecraft 1.21.1, for NeoForge, Fabric and without a mod loader

Requires Antimatter 0.5.0 or newer.

- Fixed on Fabric: with Sodium installed, joining a world never finished. Shader packs now stay off next to Sodium and
  other mods that draw the world themselves, and the Shader Packs screen says why.

## 0.4.0 | Minecraft 1.21.1 and 26.4.1, for NeoForge, Fabric and without a mod loader

Requires Antimatter 0.5.0 or newer.

- New: Minecraft 26.4.1, Fabric, and a version that needs no mod loader.
- Fixed packs that were tinted red (Photon, Mellow, Super Duper Vanilla and others): the clear colour of a buffer was read wrong.
- Fixed waterfalls: falling water is now lit and mirrored as it stands, not as if it lay flat.
- Packs can bring raw and three dimensional textures, set the size of their buffers and scale single passes.
- Many mobs with shaders cost much less.
- Entering a world with a shader pack is about a quarter faster on 1.21.1.
- Known: on 1.21.1 a few packs do not work yet, among them Shrimple and Noble. They work on 26.4.1.

## 0.3.1

- Removed the two built-in packs, Antimatter Lite and the Antimatter Vibrance Pack, and the engine that only they used. The jar is 16 percent smaller. If one of them was selected, the game starts with shaders off until you choose a pack.
- New logo and description in the mods list.

## 0.3.0 | Add-on for Antimatter 0.4.0

- Requires Antimatter 0.4.0. Includes every change from Shaders 0.2.1.
- Keep the Distant Horizons link on Distant Horizons releases whose API has
  no renderer queries, such as the 2.4.3 build used in popular modpacks.
  Distant terrain is shaded by the pack again, so there is no visible seam at
  the edge of the detailed terrain.
- Together with Antimatter 0.4.0, switching shader packs in a world no longer
  crashes the graphics driver on NVIDIA.

## 0.2.1 | Add-on for Antimatter 0.3.2 | 2026-12-23

- Render shader packs at the core's Render Scale and upscale with its Upscale
  Sharpening. The viewport stays correct after buffer rebinds and resizes.
- Apply the core's Shadow Quality to shader packs. Spread shadow map redraws at
  low frame rates and redraw only the tiles with moving entities.
- Read compact terrain vertices from the core, with only the attributes each
  pack program declares.
- Fix a crash at world join when the graphics driver fails during a pack build.
  The next start names the pack and starts with shaders off.
- Fix white or black regions after resizing and a driver crash during pack
  setup that some Windows drivers showed.
- Render down to 40% when the core's Render Scale Auto lowers the scale for a
  slow shader pack on integrated graphics.
- With the updated Antimatter 0.3.2 and Sildur's Vibrant Shaders Medium on a
  Meteor Lake laptop: about 105% higher average frame rate and about 150%
  higher 1% low than the first 0.3.2 build with Shaders 0.2.0.
