/*
 * This file is part of ViaBedrock - https://github.com/RaphiMC/ViaBedrock
 * Copyright (C) 2023-2026 RK_01/RaphiMC and contributors
 *
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * This program is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU General Public License for more details.
 *
 * You should have received a copy of the GNU General Public License
 * along with this program.  If not, see <http://www.gnu.org/licenses/>.
 */
package net.raphimc.viabedrock.protocol.storage;

import com.google.common.collect.HashBiMap;
import com.viaversion.nbt.tag.CompoundTag;
import com.viaversion.viaversion.api.minecraft.ChunkPosition;
import com.viaversion.viaversion.connection.UserConnectionImpl;
import io.netty.channel.embedded.EmbeddedChannel;
import net.raphimc.viabedrock.api.chunk.BedrockChunk;
import net.raphimc.viabedrock.api.model.entity.ClientPlayerEntity;
import net.raphimc.viabedrock.protocol.BedrockProtocol;
import net.raphimc.viabedrock.protocol.data.BedrockMappingData;
import net.raphimc.viabedrock.protocol.data.enums.Dimension;
import net.raphimc.viabedrock.protocol.data.generated.java.RegistryKeys;
import net.raphimc.viabedrock.protocol.model.PlayerAbilities;
import net.raphimc.viabedrock.protocol.model.Position3f;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

class ChunkTrackerDirtyQueueTest {

    private EmbeddedChannel channel;
    private JoinGate joinGate;

    @AfterEach
    void tearDown() {
        if (this.joinGate != null) {
            this.joinGate.onRemove();
            this.joinGate = null;
        }
        if (this.channel != null) {
            this.channel.finishAndReleaseAll();
            this.channel = null;
        }
    }

    @Test
    void borderRefixOnSentChunkDoesNotReportUnloadedOrBlockMovement() throws Exception {
        final RecordingChunkTracker tracker = this.createTracker(false);
        final long key = ChunkPosition.chunkKey(0, 0);
        this.loadReadyChunk(tracker, 0, 0, true);

        tracker.markBorderRefixDirty(key);

        assertTrue(tracker.isBorderRefixPending(key));
        assertFalse(tracker.isDirtyPending(key));
        assertFalse(tracker.isInUnloadedChunkSection(new Position3f(8F, 65.62F, 8F)),
                "Already-sent chunk queued only for neighbor border refix must not block player movement");

        tracker.markLevelChunksLoadStartSent();
        tracker.tick();

        assertEquals(List.of(new ChunkPosition(0, 0)), tracker.sentChunks);
        assertFalse(tracker.isBorderRefixPending(key));
    }

    @Test
    void geometryDirtyAndPendingSectionStillReportUnloadedEvenAfterPriorSend() throws Exception {
        final RecordingChunkTracker tracker = this.createTracker(false);
        // nonNullSectionCount = 1 leaves section 0 with pendingBlockUpdates != null
        final BedrockChunk pendingChunk = tracker.createChunk(0, 0, 1);
        assertNotNull(pendingChunk);
        assertTrue(tracker.isInUnloadedChunkSection(new Position3f(8F, -60F + 1.62F, 8F)),
                "Section with pending sub-chunk updates must stay blocked");

        // Fully loaded section, previously sent, then upgraded from border-refix to geometry-dirty
        this.loadReadyChunk(tracker, 1, 0, true);
        final long key1 = ChunkPosition.chunkKey(1, 0);
        tracker.markBorderRefixDirty(key1);
        assertFalse(tracker.isInUnloadedChunkSection(new Position3f(24F, 65.62F, 8F)));

        tracker.markChunkDirty(key1);
        assertFalse(tracker.isBorderRefixPending(key1), "Upgrading to geometry-dirty must clear duplicate border-refix");
        assertTrue(tracker.isDirtyPending(key1));
        assertTrue(tracker.isInUnloadedChunkSection(new Position3f(24F, 65.62F, 8F)),
                "Chunk with newly merged geometry pending send must still block movement");
    }

    @Test
    void unsentDirtyChunksTakeStrictPriorityOverCloserBorderRefixChunks() throws Exception {
        final RecordingChunkTracker tracker = this.createTracker(false);
        tracker.markLevelChunksLoadStartSent();

        // Already-sent chunk right under the player (distance 0) queued for border refix
        this.loadReadyChunk(tracker, 0, 0, true);
        tracker.markBorderRefixDirty(ChunkPosition.chunkKey(0, 0));

        // 10 unsent chunks ahead of the player (distance 1..10)
        for (int z = 1; z <= 10; z++) {
            this.loadReadyChunk(tracker, 0, z, false);
            tracker.markChunkDirty(ChunkPosition.chunkKey(0, z));
        }

        // Tick 1 must spend all MAX_CHUNKS_PER_TICK (8) slots on unsent dirtyChunks, never starved by distance-0 refix
        tracker.tick();
        assertEquals(ChunkTracker.MAX_CHUNKS_PER_TICK, tracker.sentChunks.size());
        assertFalse(tracker.sentChunks.contains(new ChunkPosition(0, 0)),
                "Distance-0 border refix must not starve unsent chunks");
        for (int z = 1; z <= ChunkTracker.MAX_CHUNKS_PER_TICK; z++) {
            assertEquals(new ChunkPosition(0, z), tracker.sentChunks.get(z - 1));
        }
        assertTrue(tracker.isBorderRefixPending(ChunkPosition.chunkKey(0, 0)));

        // Tick 2 drains the remaining 2 unsent chunks first, then drains the border refix in remaining budget
        tracker.sentChunks.clear();
        tracker.tick();
        assertEquals(List.of(
                new ChunkPosition(0, 9),
                new ChunkPosition(0, 10),
                new ChunkPosition(0, 0)
        ), tracker.sentChunks);
        assertFalse(tracker.isBorderRefixPending(ChunkPosition.chunkKey(0, 0)));
    }

    @Test
    void borderRefixDrainRespectsPerTickCapAndGatesUntilLoadStart() throws Exception {
        final RecordingChunkTracker tracker = this.createTracker(false);

        for (int z = 0; z < 6; z++) {
            this.loadReadyChunk(tracker, 0, z, true);
            tracker.markBorderRefixDirty(ChunkPosition.chunkKey(0, z));
        }

        // Before levelChunksLoadStartSent, border refixes must not run
        tracker.tick();
        assertTrue(tracker.sentChunks.isEmpty());

        // After levelChunksLoadStartSent, border refixes drain at most MAX_BORDER_REFIX_CHUNKS_PER_TICK per tick
        tracker.markLevelChunksLoadStartSent();
        tracker.tick();
        assertEquals(ChunkTracker.MAX_BORDER_REFIX_CHUNKS_PER_TICK, tracker.sentChunks.size());
        assertEquals(List.of(
                new ChunkPosition(0, 0),
                new ChunkPosition(0, 1),
                new ChunkPosition(0, 2),
                new ChunkPosition(0, 3)
        ), tracker.sentChunks);

        tracker.sentChunks.clear();
        tracker.tick();
        assertEquals(List.of(new ChunkPosition(0, 4), new ChunkPosition(0, 5)), tracker.sentChunks);
    }

    @Test
    void borderRefixWaitsUntilPlayerCompileNeighborhoodIsSent() throws Exception {
        final RecordingChunkTracker tracker = this.createTracker(true);
        tracker.markLevelChunksLoadStartSent();

        // Send 8 of the 9 chunks in the player 3x3 neighborhood, leaving (1, 1) unsent
        for (int dz = -1; dz <= 1; dz++) {
            for (int dx = -1; dx <= 1; dx++) {
                if (dx == 1 && dz == 1) continue;
                this.loadReadyChunk(tracker, dx, dz, true);
            }
        }
        final long centerKey = ChunkPosition.chunkKey(0, 0);
        tracker.markBorderRefixDirty(centerKey);

        // Neighborhood incomplete -> border refix must wait
        tracker.tick();
        assertTrue(tracker.sentChunks.isEmpty());
        assertTrue(tracker.isBorderRefixPending(centerKey));

        // Completing the 3x3 neighborhood via dirtyChunks allows border refix to drain afterward
        this.loadReadyChunk(tracker, 1, 1, false);
        tracker.markChunkDirty(ChunkPosition.chunkKey(1, 1));
        tracker.tick();
        assertEquals(List.of(new ChunkPosition(1, 1), new ChunkPosition(0, 0)), tracker.sentChunks);
        assertFalse(tracker.isBorderRefixPending(centerKey));
    }

    @Test
    void unloadAndResetClearBorderRefixAndReblockResetNeighborhood() throws Exception {
        final RecordingChunkTracker tracker = this.createTracker(true);
        final long key0 = ChunkPosition.chunkKey(0, 0);
        final long key1 = ChunkPosition.chunkKey(1, 0);
        this.loadReadyChunk(tracker, 0, 0, true);
        this.loadReadyChunk(tracker, 1, 0, true);

        tracker.markBorderRefixDirty(key0);
        tracker.markBorderRefixDirty(key1);
        assertTrue(tracker.isBorderRefixPending(key0));
        assertTrue(tracker.isBorderRefixPending(key1));

        // Unloading clears border-refix obligation
        tracker.unloadChunk(new ChunkPosition(1, 0));
        assertFalse(tracker.isBorderRefixPending(key1));

        // Unsent chunks cannot be enqueued for border refix
        this.loadReadyChunk(tracker, 2, 0, false);
        tracker.markBorderRefixDirty(ChunkPosition.chunkKey(2, 0));
        assertFalse(tracker.isBorderRefixPending(ChunkPosition.chunkKey(2, 0)));

        // Reset clears border refix and marks player neighborhood geometry-dirty (blocking movement until re-sent)
        tracker.resetJavaChunkLoading();
        assertFalse(tracker.isBorderRefixPending(key0));
        assertTrue(tracker.isDirtyPending(key0));
        assertTrue(tracker.isInUnloadedChunkSection(new Position3f(8F, 65.62F, 8F)));
    }

    private void loadReadyChunk(final RecordingChunkTracker tracker, final int chunkX, final int chunkZ, final boolean sentToJava) {
        final BedrockChunk chunk = tracker.createChunk(chunkX, chunkZ, 0);
        assertNotNull(chunk);
        if (sentToJava) {
            tracker.recordJavaChunkSent(ChunkPosition.chunkKey(chunkX, chunkZ));
        }
    }

    private RecordingChunkTracker createTracker(final boolean withEntityTracker) throws ReflectiveOperationException {
        this.channel = new EmbeddedChannel();
        final UserConnectionImpl user = new UserConnectionImpl(this.channel);
        final CompoundTag dimension = new CompoundTag();
        dimension.putInt("min_y", -64);
        dimension.putInt("height", 384);
        final CompoundTag dimensions = new CompoundTag();
        dimensions.put(Dimension.OVERWORLD.getKey(), dimension);
        final CompoundTag biomes = new CompoundTag();
        biomes.put("minecraft:plains", new CompoundTag());
        final CompoundTag registries = new CompoundTag();
        registries.put(RegistryKeys.DIMENSION_TYPE, dimensions);
        registries.put(RegistryKeys.WORLDGEN_BIOME, biomes);

        final Field entities = BedrockMappingData.class.getDeclaredField("bedrockEntities");
        entities.setAccessible(true);
        final Object previousEntities = entities.get(BedrockProtocol.MAPPINGS);
        try {
            entities.set(BedrockProtocol.MAPPINGS, HashBiMap.create());
            user.getStoredObjects().put(GameSessionStorage.class, new GameSessionStorage(user) {
                @Override
                public CompoundTag getJavaRegistries() {
                    return registries;
                }
            });
            if (withEntityTracker) {
                final ClientPlayerEntity clientPlayer = new ClientPlayerEntity(
                        user, 1L, UUID.randomUUID(), new PlayerAbilities(1L, (byte) 0, (byte) 0, new HashMap<>()));
                clientPlayer.setPosition(new Position3f(8F, 65.62F, 8F));
                user.getStoredObjects().put(EntityTracker.class, new EntityTracker(user) {
                    @Override
                    public ClientPlayerEntity getClientPlayer() {
                        return clientPlayer;
                    }
                });
            }
        } finally {
            entities.set(BedrockProtocol.MAPPINGS, previousEntities);
        }
        this.joinGate = new JoinGate(user);
        user.put(this.joinGate);
        user.put(new ClientSettingsStorage("en_us", 12, 0, true, (short) 0, 1, false, true, 0));
        final RecordingChunkTracker tracker = new RecordingChunkTracker(user, Dimension.OVERWORLD);
        user.put(tracker);
        return tracker;
    }

    private static final class RecordingChunkTracker extends ChunkTracker {
        final List<ChunkPosition> sentChunks = new ArrayList<>();

        RecordingChunkTracker(final UserConnectionImpl user, final Dimension dimension) {
            super(user, dimension);
        }

        @Override
        public void sendChunk(final int chunkX, final int chunkZ) {
            this.sentChunks.add(new ChunkPosition(chunkX, chunkZ));
            this.recordJavaChunkSent(ChunkPosition.chunkKey(chunkX, chunkZ));
        }

        @Override
        public void sendCurrentCacheSettingsToJava() {
            // No-op in unit test without full protocol pipeline
        }
    }
}
