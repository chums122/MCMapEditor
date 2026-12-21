# MC Map Editor

A Java desktop editor for Minecraft Java Edition 1.21.5 through 26.3. The north-up map loads and renders visible tiles in parallel. Editing jobs run in the background and process independent regions concurrently.

## Build and run

Requires JDK 21 or newer and Maven 3.9 or newer.

```sh
mvn package
java -jar target/mcmapeditor.jar
```

Run `mvn -DtestMinecraft=true test` to include the optional integration test against installed Minecraft releases. It writes to a temporary world.

To open a save at launch, pass the directory containing `level.dat`.

```sh
java -jar target/mcmapeditor.jar "/path/to/world"
```

## Navigate and select

Close the world in Minecraft or stop its server, then back up the save and open its world directory. Choose a dimension in the toolbar.

- **Chunks** — Click to toggle a chunk, drag to add a rectangle, and Shift-drag to remove chunks.
- **Blocks** — Toggle **Block Selection**, then drag on the map. In **Edit → Block Bounds**, enter the two inclusive XYZ corners or adjust the Y range. The teal outline shows the selection's XZ footprint.
- **View** — Right- or middle-drag to pan, scroll to zoom, and use **Fit Map** or **View → Go to Coordinates** to reposition. **View at Y** shows the highest visible block at or below the chosen height. **Preview Selection in 3D** opens an orbitable voxel preview of a block selection.
- **View → High-Quality Overview** samples each saved chunk in the rendered regions. This takes longer to load and preserves finer details such as shorelines and roads. Turn it off for faster sampling. When more than 2,048 regions are visible, the overview loads the nearest 2,048. Pan or zoom to see the others. Water uses a fixed blue tint.
- **Textures** — The editor looks for the client JAR matching the save's Minecraft version in the standard launcher directory on macOS, Windows, or Linux. For another launcher or install path, use **View → Choose Minecraft Client JAR** and choose the client archive under `versions/<version>/<version>.jar`. No Minecraft assets are bundled. The map samples the client textures for block colors and displays texture detail when zoomed in. Top-face selection, biome tint, and shading are approximate.

## Edit the save

| Menu | Tools |
| --- | --- |
| **Edit** | Fill, replace, delete, cut, copy, paste, clone, or move an XYZ block selection. Rotate or mirror the clipboard. Inspect a block and its block entity data. Count blocks and entities in the selection and export the counts as CSV. |
| **Brush** | Paint or replace at a fixed height with a round, diamond, or square brush. Stamp the clipboard onto the map, or flood-fill matching blocks inside the current XYZ selection. |
| **Chunk** | Invert the chunk selection, prune outside it, delete entities by chunk, or generate missing chunks with Superflat layers or installed Minecraft. Delete selected chunks from the toolbar. |
| **World** | Browse and delete saved maps, edit generation settings, go to or set the world spawn, or move a saved player. |
| **Structures** | Import to the clipboard or export blocks, block entities, and entities as Sponge v3 `.schem` or Minecraft structure block `.nbt`. Import placement uses the minimum block coordinate you enter. |

Edits write directly to disk. **Undo Last Edit** and **Redo Last Edit** cover the latest world edit in the current session. Chunk deletion clears terrain, entity, and points-of-interest entries, including external chunk files. It leaves free sectors available for Minecraft to reuse.

Block writes require fully generated chunks from 1.21.5 or newer. Open an older chunk in Minecraft to upgrade it before editing its blocks. Block selections are capped at 8,388,608 blocks per operation. Clipboard transfers preserve block states, block entities, and saved entities. Entity transfers require matching Minecraft data versions. Biomes and mod-specific position and orientation fields are outside the clipboard and structure workflows.

### Saved maps

Open **World → Saved Maps** to browse in-game map images by ID. Select a thumbnail to see its enlarged preview, dimension, center coordinates, scale and file path. Filters distinguish maps with pixels, blank maps, locked maps and unreadable files. Blank maps may still be used by plugins.

Use Shift-click for a range, Command-click on macOS or Ctrl-click elsewhere for individual maps, or **Select All Shown** for the filtered list. Changing filters clears the selection. **Delete Selected** asks for confirmation and removes only the selected map data files. The map ID counter, items and frames remain in place. Items and plugins referencing deleted IDs may lose their images. **Edit → Undo Last Edit** restores the batch before the next edit or closing the world.

### World cleanup

**World → Cleanup** lists candidate files and estimated sizes. Nothing starts selected. Click a row to inspect its paths. **Select Junk & Empty** adds Finder metadata, zero-byte numbered level temp files and region files with no indexed chunks. Player rows group UUID-based player records, backups, stats and advancements. Resetting these leaves embedded single-player data in level.dat alone. Scoreboard removal clears teams, objectives and scores.

Distant groups include whole neighboring Overworld terrain regions (including diagonals) at least 32,768 blocks from spawn, plus matching entity and POI files. **Show on Map** closes the dialog and takes you to a sample chunk. Check for builds before deleting. Saved Overworld forced chunks are read-only. Groups containing saved tickets are excluded. Unreadable region headers, unknown ticket formats or external chunk files disable distant cleanup.

Back up the world before deleting. The editor scans again before applying your choices. **Edit → Undo Last Edit** restores the batch until the next edit or closing the world.

### World generation

**World → Generation Settings** controls future terrain. Switch a vanilla Overworld between Normal, Large Biomes, Amplified, and Superflat. Superflat lets you choose a biome, lakes, biome features, and layers. You can also edit the seed, structures, and bonus chest. Custom generators retain their terrain configuration. Changes can leave visible borders beside existing terrain.

**Chunk → Generate Chunks** opens a separate map. A block selection on the main map provides the initial rectangle. Click to toggle a chunk, drag to add rectangles, and Shift-drag to remove chunks. You can also enter inclusive chunk coordinates and choose **Add** or **Remove**. Overlapping selections count once. Use **Clear all** to start over.

Generation fills only missing chunks and leaves the world's generation settings unchanged. Large selections run in batches with no fixed chunk-count limit. Allow enough disk space for terrain, temporary files and undo data. The progress window lets you cancel and roll back the entire job. After completion, **Edit → Undo Last Edit** reverts all batches together.

- **Superflat** places exactly the listed layers, starting at Y −64 in the Overworld and Y 0 in the Nether and End. Enter one height and block ID per line, bottom to top. Area generation places blocks and biome data only. For example, this puts the grass surface at Y 63 in the Overworld.

  ```text
  1 minecraft:bedrock
  124 minecraft:stone
  2 minecraft:dirt
  1 minecraft:grass_block
  ```

- **Installed Minecraft** uses vanilla Overworld generation from a local Java Edition 26.1–26.3 release in the standard launcher directory. Choose a version, preset, seed, and structure setting. Only versions with a data version no newer than the save are offered. The helper needs JDK 25 or the launcher's Java 25 runtime and the installed game libraries. It generates a temporary world and imports terrain chunks, including block entities. Server plugins, custom data packs, separate entity files, and blending with existing terrain are outside this workflow.
