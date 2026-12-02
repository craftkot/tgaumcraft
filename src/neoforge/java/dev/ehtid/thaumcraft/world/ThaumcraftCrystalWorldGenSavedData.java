package dev.ehtid.thaumcraft.world;

import net.minecraft.core.HolderLookup;
import net.minecraft.core.registries.Registries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.Tag;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.saveddata.SavedData;

import java.util.LinkedHashSet;
import java.util.Set;

/**
 * Durable retry list for BETA26 crystal generation deferred until cardinal
 * support chunks are already loaded. Stored once in Overworld data and keyed
 * by dimension id plus chunk coordinates so no live ServerLevel reference is
 * serialized and no chunk is force-loaded during restoration.
 */
public final class ThaumcraftCrystalWorldGenSavedData extends SavedData {
    private static final String DATA_NAME = "thaumcraft_crystal_worldgen";
    private static final String TAG_PENDING = "pending";
    private static final String TAG_DIMENSION = "dimension";
    private static final String TAG_X = "x";
    private static final String TAG_Z = "z";

    private static final Factory<ThaumcraftCrystalWorldGenSavedData> FACTORY =
            new Factory<>(ThaumcraftCrystalWorldGenSavedData::new, ThaumcraftCrystalWorldGenSavedData::load);

    private final Set<PendingChunk> pending = new LinkedHashSet<>();

    public record PendingChunk(ResourceKey<Level> dimension, int x, int z) {}

    private ThaumcraftCrystalWorldGenSavedData() {}

    public static ThaumcraftCrystalWorldGenSavedData get(MinecraftServer server) {
        return server.overworld().getDataStorage().computeIfAbsent(FACTORY, DATA_NAME);
    }

    /** Returns the existing file only; it does not create an empty SavedData entry. */
    public static ThaumcraftCrystalWorldGenSavedData getIfPresent(MinecraftServer server) {
        return server.overworld().getDataStorage().get(FACTORY, DATA_NAME);
    }

    public static ThaumcraftCrystalWorldGenSavedData load(
            CompoundTag tag, HolderLookup.Provider registries
    ) {
        ThaumcraftCrystalWorldGenSavedData data = new ThaumcraftCrystalWorldGenSavedData();
        ListTag rows = tag.getList(TAG_PENDING, Tag.TAG_COMPOUND);
        for (int index = 0; index < rows.size(); index++) {
            CompoundTag row = rows.getCompound(index);
            ResourceLocation dimension = ResourceLocation.tryParse(row.getString(TAG_DIMENSION));
            if (dimension == null) continue;
            data.pending.add(new PendingChunk(
                    ResourceKey.create(Registries.DIMENSION, dimension),
                    row.getInt(TAG_X),
                    row.getInt(TAG_Z)
            ));
        }
        return data;
    }

    @Override
    public CompoundTag save(CompoundTag tag, HolderLookup.Provider registries) {
        ListTag rows = new ListTag();
        for (PendingChunk pendingChunk : pending) {
            CompoundTag row = new CompoundTag();
            row.putString(TAG_DIMENSION, pendingChunk.dimension().location().toString());
            row.putInt(TAG_X, pendingChunk.x());
            row.putInt(TAG_Z, pendingChunk.z());
            rows.add(row);
        }
        tag.put(TAG_PENDING, rows);
        return tag;
    }

    public Set<PendingChunk> pendingChunks() {
        return Set.copyOf(pending);
    }

    public boolean contains(ResourceKey<Level> dimension, ChunkPos chunkPos) {
        return pending.contains(new PendingChunk(dimension, chunkPos.x, chunkPos.z));
    }

    void removePending(ResourceKey<Level> dimension, ChunkPos chunkPos) {
        if (pending.remove(new PendingChunk(dimension, chunkPos.x, chunkPos.z))) setDirty();
    }

    void replacePending(Set<PendingChunk> next) {
        if (pending.equals(next)) return;
        pending.clear();
        pending.addAll(next);
        setDirty();
    }
}
