# MC Map Editor

A Java desktop editor for Minecraft Java Edition 1.21.5 through 26.3. The north-up map loads and renders visible tiles in parallel. Editing jobs run in the background and process independent regions concurrently.

## Build and run

Requires JDK 21 or newer and Maven 3.9 or newer.

```sh
mvn package
java -jar target/mcmapeditor.jar
```

To open a save at launch, pass the directory containing `level.dat`.

```sh
java -jar target/mcmapeditor.jar "/path/to/world"
```

## Navigate and select

Close the world in Minecraft or stop its server, then back up the save and open its world directory. Choose a dimension in the toolbar.

- **Chunks** — Click to toggle a chunk, drag to add a rectangle, and Shift-drag to remove chunks.
- **Blocks** — Toggle **Block Selection**, then drag on the map. In **Edit → Block Bounds**, enter the two inclusive XYZ corners or adjust the Y range. The teal outline shows the selection's XZ footprint.
- **View** — Right- or middle-drag to pan, scroll to zoom, and use **Fit Map** or **View → Go to Coordinates** to reposition. **View at Y** shows the highest visible block at or below the chosen height. **Preview Selection in 3D** opens an orbitable voxel preview of a block selection.
- **Textures** — The editor looks for the client JAR matching the save's Minecraft version in the standard launcher directory on macOS, Windows, or Linux. For another launcher or install path, use **View → Choose Minecraft Client JAR** and choose the client archive under `versions/<version>/<version>.jar`. No Minecraft assets are bundled. The map samples the client textures for block colors and displays texture detail when zoomed in. Top-face selection, biome tint, and shading are approximate.

## Edit the save

| Menu | Tools |
| --- | --- |
| **Edit** | Fill, replace, delete, cut, copy, paste, clone, or move an XYZ block selection. Rotate or mirror the clipboard. Inspect a block and its block entity data. Count blocks and entities in the selection and export the counts as CSV. |
| **Brush** | Paint or replace at a fixed height with a round, diamond, or square brush. Stamp the clipboard onto the map, or flood-fill matching blocks inside the current XYZ selection. |
| **Chunk** | Invert the chunk selection, prune outside it, delete entities by chunk, or generate flat terrain in missing chunks in vanilla dimensions. Delete selected chunks from the toolbar. |
| **World** | Edit generation settings, go to or set the world spawn, or move a saved player. |
| **Structures** | Import to the clipboard or export blocks, block entities, and entities as Sponge v3 `.schem` or Minecraft structure block `.nbt`. Import placement uses the minimum block coordinate you enter. |

Edits write directly to disk. **Undo Last Edit** and **Redo Last Edit** cover the latest world edit in the current session. Chunk deletion clears terrain, entity, and points-of-interest entries, including external chunk files. It leaves free sectors available for Minecraft to reuse.

Block writes require fully generated chunks from 1.21.5 or newer. Open an older chunk in Minecraft to upgrade it before editing its blocks. Block selections are capped at 8,388,608 blocks per operation. Clipboard transfers preserve block states, block entities, and saved entities. Entity transfers require matching Minecraft data versions. Biomes and mod-specific position and orientation fields are outside the clipboard and structure workflows.

### World generation

Open **World → Generation Settings** to edit the seed, structure generation, or the bonus-chest option for world initialization. The vanilla noise Overworld offers Normal, Large Biomes, and Amplified. An existing flat Overworld offers biome, lakes, biome features, and block layers in bottom-to-top order. Enter layers such as `3 minecraft:dirt`, one per line.

Minecraft uses the saved settings when it generates chunks. Existing terrain stays in place, and changing the seed or terrain preset can leave visible borders. Custom generators retain their terrain configuration. Use **Undo Last Edit** to restore the previous settings during the same editor session.

The main editor is top-down. The 3D window previews a selection. Flat generation creates new chunks using the chosen surface height and block; seed-based generation is handled by Minecraft.
