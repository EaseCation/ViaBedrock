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
package net.raphimc.viabedrock.experimental.storage;

import com.viaversion.viaversion.api.Via;
import com.viaversion.viaversion.api.ViaManager;
import com.viaversion.viaversion.api.connection.UserConnection;
import com.viaversion.viaversion.api.minecraft.entities.EntityTypes1_21_11;
import com.viaversion.viaversion.api.minecraft.entitydata.EntityData;
import com.viaversion.viaversion.api.protocol.Protocol;
import com.viaversion.viaversion.api.protocol.ProtocolManager;
import com.viaversion.viaversion.api.protocol.packet.PacketType;
import com.viaversion.viaversion.api.protocol.packet.PacketWrapper;
import com.viaversion.viaversion.api.type.Types;
import com.viaversion.viaversion.api.type.types.version.VersionedTypes;
import com.viaversion.viaversion.connection.UserConnectionImpl;
import com.viaversion.viaversion.protocol.packet.PacketWrapperImpl;
import com.viaversion.viaversion.protocols.v1_21_11to26_1.packet.ClientboundPackets26_1;
import io.netty.channel.embedded.EmbeddedChannel;
import net.raphimc.viabedrock.api.model.entity.Entity;
import net.raphimc.viabedrock.protocol.BedrockProtocol;
import net.raphimc.viabedrock.protocol.data.BedrockMappingData;
import net.raphimc.viabedrock.protocol.data.enums.bedrock.generated.ActorDataIDs;
import net.raphimc.viabedrock.protocol.data.generated.java.EntityDataFields;
import net.raphimc.viabedrock.protocol.model.Position3f;
import net.raphimc.viabedrock.protocol.storage.EntityTracker;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Field;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static net.raphimc.viabedrock.experimental.storage.MultilineNametagTracker.PlayerNametagRenderState.HIDDEN_NORMAL;
import static net.raphimc.viabedrock.experimental.storage.MultilineNametagTracker.PlayerNametagRenderState.HIDDEN_SNEAKING;
import static net.raphimc.viabedrock.experimental.storage.MultilineNametagTracker.PlayerNametagRenderState.VISIBLE_NORMAL;
import static net.raphimc.viabedrock.experimental.storage.MultilineNametagTracker.PlayerNametagRenderState.VISIBLE_SNEAKING;
import static org.junit.jupiter.api.Assertions.assertAll;
import static org.junit.jupiter.api.Assertions.assertEquals;

class MultilineNametagTrackerTest {

    @Test
    void keepsNormalNametagsVisibleAtAnyVanillaRenderDistance() {
        assertAll(
                () -> assertState(VISIBLE_NORMAL, false, false, false, 0D),
                () -> assertState(VISIBLE_NORMAL, false, false, false, 1024D),
                () -> assertState(VISIBLE_NORMAL, false, false, false, Double.POSITIVE_INFINITY)
        );
    }

    @Test
    void appliesTheExactSneakingDistanceBoundary() {
        assertAll(
                () -> assertState(VISIBLE_SNEAKING, true, false, false, Math.nextDown(1024D)),
                () -> assertState(VISIBLE_SNEAKING, true, false, false, 1024D),
                () -> assertState(HIDDEN_SNEAKING, true, false, false, Math.nextUp(1024D))
        );
    }

    @Test
    void hidesInvisiblePlayersFromNormalViewers() {
        assertAll(
                () -> assertState(HIDDEN_NORMAL, false, true, false, 0D),
                () -> assertState(HIDDEN_SNEAKING, true, true, false, 0D),
                () -> assertState(HIDDEN_SNEAKING, true, true, false, 2048D)
        );
    }

    @Test
    void letsSpectatorsSeeInvisiblePlayersWhilePreservingSneakingRules() {
        assertAll(
                () -> assertState(VISIBLE_NORMAL, false, true, true, 2048D),
                () -> assertState(VISIBLE_SNEAKING, true, true, true, 1024D),
                () -> assertState(HIDDEN_SNEAKING, true, true, true, Math.nextUp(1024D))
        );
    }

    @Test
    void restoresTheCurrentSneakingStateAfterInvisibilityEnds() {
        assertAll(
                () -> assertState(VISIBLE_SNEAKING, true, false, false, 900D),
                () -> assertState(HIDDEN_SNEAKING, true, false, false, 1100D)
        );
    }

    @Test
    void mapsStatesToTheExpectedArmorStandMetadata() {
        assertAll(
                () -> assertEquals((byte) 0x20, VISIBLE_NORMAL.sharedFlags),
                () -> assertEquals((byte) 0x22, VISIBLE_SNEAKING.sharedFlags),
                () -> assertEquals((byte) 0x20, HIDDEN_NORMAL.sharedFlags),
                () -> assertEquals((byte) 0x22, HIDDEN_SNEAKING.sharedFlags),
                () -> assertEquals(true, VISIBLE_NORMAL.nameVisible),
                () -> assertEquals(true, VISIBLE_SNEAKING.nameVisible),
                () -> assertEquals(false, HIDDEN_NORMAL.nameVisible),
                () -> assertEquals(false, HIDDEN_SNEAKING.nameVisible)
        );
    }

    @Test
    void spawnsNonPlayerMultilineTextDisplayWithFullBrightOverride() throws Exception {
        final List<String> textDisplayFields = List.of(
                EntityDataFields.TEXT,
                EntityDataFields.BILLBOARD_RENDER_CONSTRAINTS,
                EntityDataFields.BRIGHTNESS_OVERRIDE,
                EntityDataFields.TRANSLATION,
                EntityDataFields.BACKGROUND_COLOR,
                EntityDataFields.TEXT_OPACITY,
                EntityDataFields.VIEW_RANGE,
                EntityDataFields.STYLE_FLAGS
        );
        final List<String> hostEntityFields = List.of(
                EntityDataFields.CUSTOM_NAME,
                EntityDataFields.CUSTOM_NAME_VISIBLE
        );

        final EmbeddedChannel channel = new EmbeddedChannel();
        final UserConnectionImpl user = new UserConnectionImpl(channel);
        final List<PacketWrapper> packets = new ArrayList<>();
        final Field managerField = Via.class.getDeclaredField("manager");
        final Field fieldsField = BedrockMappingData.class.getDeclaredField("javaEntityDataFields");
        final Field displayIdField = EntityTypes1_21_11.class.getDeclaredField("id");
        managerField.setAccessible(true);
        fieldsField.setAccessible(true);
        displayIdField.setAccessible(true);
        final int previousDisplayId = displayIdField.getInt(EntityTypes1_21_11.TEXT_DISPLAY);
        final Object previousManager = managerField.get(null);
        final Object previousFields = fieldsField.get(BedrockProtocol.MAPPINGS);
        try {
            final ProtocolManager protocolManager = (ProtocolManager) Proxy.newProxyInstance(
                    ProtocolManager.class.getClassLoader(), new Class[]{ProtocolManager.class}, (proxy, method, args) -> {
                        if (method.getName().equals("createPacketWrapper")) {
                            return new PacketWrapperImpl((PacketType) args[0], null, (UserConnection) args[2]) {
                                @Override
                                public void send(final Class<? extends Protocol> protocol, final boolean skipCurrentPipeline) {
                                    packets.add(this);
                                }
                            };
                        }
                        throw new UnsupportedOperationException(method.getName());
                    });
            final ViaManager manager = (ViaManager) Proxy.newProxyInstance(
                    ViaManager.class.getClassLoader(), new Class[]{ViaManager.class}, (proxy, method, args) -> {
                        if (method.getName().equals("getProtocolManager")) {
                            return protocolManager;
                        }
                        throw new UnsupportedOperationException(method.getName());
                    });
            managerField.set(null, manager);
            displayIdField.setInt(EntityTypes1_21_11.TEXT_DISPLAY, 1);
            fieldsField.set(BedrockProtocol.MAPPINGS, Map.of(
                    EntityTypes1_21_11.TEXT_DISPLAY, textDisplayFields,
                    EntityTypes1_21_11.VILLAGER, hostEntityFields
            ));

            user.getStoredObjects().put(EntityTracker.class, new EntityTracker(user));
            user.put(new JavaPassengerTracker(user));
            final MultilineNametagTracker tracker = new MultilineNametagTracker(user);
            user.put(tracker);

            final Entity host = new Entity(user, 100L, 100L, "minecraft:villager", 50, UUID.randomUUID(), EntityTypes1_21_11.VILLAGER);
            host.setPosition(new Position3f(10F, 65F, -5F));
            host.entityData().put(ActorDataIDs.NAME, new EntityData(ActorDataIDs.NAME.getValue(), VersionedTypes.V26_1.entityDataTypes().stringType, "§6§lShop\n§eClick to open"));
            host.entityData().put(ActorDataIDs.NAMETAG_ALWAYS_SHOW, new EntityData(ActorDataIDs.NAMETAG_ALWAYS_SHOW.getValue(), VersionedTypes.V26_1.entityDataTypes().byteType, (byte) 1));

            tracker.handleEntityDataUpdate(host);

            final PacketWrapper addDisplay = packets.stream()
                    .filter(p -> p.getPacketType() == ClientboundPackets26_1.ADD_ENTITY)
                    .findFirst()
                    .orElseThrow(() -> new AssertionError("Expected ADD_ENTITY for TEXT_DISPLAY"));
            final int displayJavaId = addDisplay.get(Types.VAR_INT, 0);

            final PacketWrapper displayMetaPacket = packets.stream()
                    .filter(p -> p.getPacketType() == ClientboundPackets26_1.SET_ENTITY_DATA)
                    .filter(p -> p.get(Types.VAR_INT, 0) == displayJavaId)
                    .findFirst()
                    .orElseThrow(() -> new AssertionError("Expected SET_ENTITY_DATA for TEXT_DISPLAY"));

            final Map<String, Object> meta = new HashMap<>();
            for (final EntityData entry : displayMetaPacket.get(VersionedTypes.V26_1.entityDataList, 0)) {
                meta.put(textDisplayFields.get(entry.id()), entry.getValue());
            }

            assertEquals((15 << 4) | (15 << 20), meta.get(EntityDataFields.BRIGHTNESS_OVERRIDE),
                    "Multiline TEXT_DISPLAY must emit full-bright BRIGHTNESS_OVERRIDE");
            assertEquals((byte) 3, meta.get(EntityDataFields.BILLBOARD_RENDER_CONSTRAINTS));
            assertEquals(0x40000000, meta.get(EntityDataFields.BACKGROUND_COLOR));
            assertEquals((byte) -1, meta.get(EntityDataFields.TEXT_OPACITY));
            assertEquals(1.0f, meta.get(EntityDataFields.VIEW_RANGE));
            assertEquals((byte) 0x02, meta.get(EntityDataFields.STYLE_FLAGS));
        } finally {
            displayIdField.setInt(EntityTypes1_21_11.TEXT_DISPLAY, previousDisplayId);
            fieldsField.set(BedrockProtocol.MAPPINGS, previousFields);
            managerField.set(null, previousManager);
            channel.finishAndReleaseAll();
        }
    }

    private static void assertState(final MultilineNametagTracker.PlayerNametagRenderState expected,
                                    final boolean hostSneaking,
                                    final boolean hostInvisible,
                                    final boolean viewerSpectator,
                                    final double distanceSquared) {
        assertEquals(expected, MultilineNametagTracker.resolvePlayerRenderState(
                hostSneaking, hostInvisible, viewerSpectator, distanceSquared));
    }

}
