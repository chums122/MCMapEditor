// Launched as Java source with the selected Minecraft installation on its own classpath.
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Optional;
import java.util.concurrent.ForkJoinPool;
import net.minecraft.SharedConstants;
import net.minecraft.commands.Commands;
import net.minecraft.core.HolderLookup;
import net.minecraft.core.registries.Registries;
import net.minecraft.gametest.framework.GameTestServer;
import net.minecraft.nbt.NbtIo;
import net.minecraft.server.Bootstrap;
import net.minecraft.server.WorldLoader;
import net.minecraft.server.WorldStem;
import net.minecraft.server.packs.repository.PackRepository;
import net.minecraft.server.packs.repository.ServerPacksSource;
import net.minecraft.server.permissions.LevelBasedPermissionSet;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.LevelSettings;
import net.minecraft.world.level.WorldDataConfiguration;
import net.minecraft.world.level.chunk.storage.SerializableChunkData;
import net.minecraft.world.level.levelgen.WorldGenSettings;
import net.minecraft.world.level.levelgen.WorldOptions;
import net.minecraft.world.level.levelgen.presets.WorldPresets;
import net.minecraft.world.level.storage.LevelDataAndDimensions.WorldDataAndGenSettings;
import net.minecraft.world.level.storage.LevelStorageSource;
import net.minecraft.world.level.storage.PrimaryLevelData;

class TerrainWorker {
    public static void main(String[] args) {
        try {
            generate(args);
            System.exit(0);
        } catch (Throwable error) {
            error.printStackTrace();
            System.exit(1);
        }
    }

    // The worldgen registry accessor was renamed in 26.3.
    private static HolderLookup.Provider registries(WorldLoader.DataLoadContext context) {
        try {
            for (var component : context.getClass().getRecordComponents()) {
                if (component.getType() == HolderLookup.Provider.class) {
                    return (HolderLookup.Provider) component.getAccessor().invoke(context);
                }
            }
            throw new IllegalStateException("Missing world generation registries");
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException(e);
        }
    }

    private static void generate(String[] args) throws Exception {
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
        var storage = LevelStorageSource.createDefault(Path.of("saves")).createAccess("scratch");
        var packs = ServerPacksSource.createPackRepository(storage);
        var config = new WorldLoader.InitConfig(
                new WorldLoader.PackConfig(packs, WorldDataConfiguration.DEFAULT, false, true),
                Commands.CommandSelection.DEDICATED, LevelBasedPermissionSet.OWNER);
        var preset = switch (args[0]) {
            case "NORMAL" -> WorldPresets.NORMAL;
            case "LARGE_BIOMES" -> WorldPresets.LARGE_BIOMES;
            case "AMPLIFIED" -> WorldPresets.AMPLIFIED;
            default -> throw new IllegalArgumentException(args[0]);
        };
        var options = new WorldOptions(Long.parseLong(args[1]), Boolean.parseBoolean(args[2]), false);
        var pool = ForkJoinPool.commonPool();
        var stem = WorldLoader.load(config, context -> {
            var dimensions = registries(context).lookupOrThrow(Registries.WORLD_PRESET)
                    .getOrThrow(preset).value().createWorldDimensions();
            var baked = dimensions.bake(context.datapackDimensions().lookupOrThrow(Registries.LEVEL_STEM));
            var settings = new LevelSettings("scratch", GameType.CREATIVE, LevelSettings.DifficultySettings.DEFAULT,
                    false, WorldDataConfiguration.DEFAULT);
            var data = new PrimaryLevelData(settings, baked.specialWorldProperty(), baked.lifecycle());
            return new WorldLoader.DataLoadOutput<>(new WorldDataAndGenSettings(data,
                    new WorldGenSettings(options, dimensions)), baked.dimensionsRegistryAccess());
        }, WorldStem::new, pool, pool).get();

        // Supply our seeded WorldStem instead of the built-in flat test world. Never run the
        // server tick loop, open a network listener, or give Minecraft the actual save path.
        var constructor = GameTestServer.class.getDeclaredConstructor(Thread.class,
                LevelStorageSource.LevelStorageAccess.class, PackRepository.class, WorldStem.class,
                Optional.class, boolean.class, int.class);
        constructor.setAccessible(true);
        var server = constructor.newInstance(Thread.currentThread(), storage, packs, stem, Optional.empty(), false, 1);
        var init = GameTestServer.class.getDeclaredMethod("initServer");
        init.setAccessible(true);
        init.invoke(server);
        var level = server.overworld();
        if (level.getSeed() != options.seed()) throw new IllegalStateException("Seed mismatch");
        int exported = 0;
        for (String line : Files.readAllLines(Path.of("chunks.txt"))) {
            String[] coords = line.split(" ");
            var chunk = level.getChunk(Integer.parseInt(coords[0]), Integer.parseInt(coords[1]));
            NbtIo.writeCompressed(SerializableChunkData.copyOf(level, chunk).write(), Path.of(line + ".nbt"));
            // Expire temporary chunk tickets on long runs without ticking blocks or mobs.
            if (++exported % 32 == 0) {
                Files.writeString(Path.of("progress.txt"), Integer.toString(exported));
                level.getChunkSource().tick(() -> true, false);
            }
        }
    }
}
