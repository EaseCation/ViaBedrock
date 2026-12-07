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
import com.viaversion.viaversion.api.minecraft.Quaternion;
import com.viaversion.viaversion.api.minecraft.Vector3f;
import com.viaversion.viaversion.api.minecraft.entities.EntityTypes1_21_11;
import com.viaversion.viaversion.api.minecraft.entitydata.EntityData;
import com.viaversion.viaversion.api.protocol.Protocol;
import com.viaversion.viaversion.api.protocol.ProtocolManager;
import com.viaversion.viaversion.api.protocol.packet.PacketType;
import com.viaversion.viaversion.api.protocol.packet.PacketWrapper;
import com.viaversion.viaversion.api.type.Type;
import com.viaversion.viaversion.api.type.Types;
import com.viaversion.viaversion.api.type.types.version.VersionedTypes;
import com.viaversion.viaversion.connection.UserConnectionImpl;
import com.viaversion.viaversion.protocol.packet.PacketWrapperImpl;
import com.viaversion.viaversion.protocols.v1_21_11to26_1.packet.ClientboundPackets26_1;
import io.netty.buffer.ByteBuf;
import io.netty.buffer.Unpooled;
import io.netty.channel.embedded.EmbeddedChannel;
import net.raphimc.viabedrock.api.util.TextUtil;
import net.raphimc.viabedrock.protocol.BedrockProtocol;
import net.raphimc.viabedrock.protocol.ClientboundBedrockPackets;
import net.raphimc.viabedrock.protocol.data.BedrockMappingData;
import net.raphimc.viabedrock.protocol.data.enums.bedrock.generated.ScriptModuleDebugUtilities_ScriptDebugShapeType;
import net.raphimc.viabedrock.protocol.data.generated.java.EntityDataFields;
import net.raphimc.viabedrock.protocol.model.Position3f;
import net.raphimc.viabedrock.protocol.storage.EntityTracker;
import net.raphimc.viabedrock.protocol.types.BedrockTypes;
import org.joml.Quaternionf;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Field;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class ScriptDebugTextTrackerTest {

    private static final List<String> TEXT_DISPLAY_FIELDS = List.of(
            EntityDataFields.TEXT,
            EntityDataFields.LINE_WIDTH,
            EntityDataFields.BILLBOARD_RENDER_CONSTRAINTS,
            EntityDataFields.BRIGHTNESS_OVERRIDE,
            EntityDataFields.BACKGROUND_COLOR,
            EntityDataFields.TEXT_OPACITY,
            EntityDataFields.VIEW_RANGE,
            EntityDataFields.STYLE_FLAGS,
            EntityDataFields.SCALE,
            EntityDataFields.LEFT_ROTATION,
            EntityDataFields.TRANSLATION
    );

    @Test
    void fixedOrientationFacesBedrockNormalAndReaderRightVectorWithoutFlipping() throws Exception {
        final float[][] cases = {
                // yawDeg, expectedNormalX, expectedNormalZ, expectedRightX, expectedRightZ
                {0F, 0F, 1F, 1F, 0F},
                {90F, -1F, 0F, 0F, 1F},
                {180F, 0F, -1F, -1F, 0F},
                {-90F, 1F, 0F, 0F, -1F},
        };
        try (Fixture fixture = new Fixture()) {
            for (int i = 0; i < cases.length; i++) {
                final float yaw = cases[i][0];
                fixture.packets.clear();
                fixture.sendText(10L + i, new Position3f(10F, 70F, -2F), 1.5F, new Position3f(0F, yaw, 0F),
                        48F, "§a§l120", true, 0x00000000, true);

                final Map<String, Object> meta = fixture.lastMetadata();
                assertEquals(ScriptDebugTextTracker.BILLBOARD_FIXED, meta.get(EntityDataFields.BILLBOARD_RENDER_CONSTRAINTS));
                final Quaternion q = (Quaternion) meta.get(EntityDataFields.LEFT_ROTATION);
                assertNotNull(q);

                // In Java DisplayRenderer, an unrotated TEXT_DISPLAY has front normal +Z and text left->right +X.
                final Quaternionf joml = new Quaternionf(q.x(), q.y(), q.z(), q.w());
                final org.joml.Vector3f front = joml.transform(new org.joml.Vector3f(0F, 0F, 1F));
                final org.joml.Vector3f right = joml.transform(new org.joml.Vector3f(1F, 0F, 0F));
                assertEquals(cases[i][1], front.x, 1e-4F, "front.x for yaw=" + yaw);
                assertEquals(0F, front.y, 1e-4F, "front.y for yaw=" + yaw);
                assertEquals(cases[i][2], front.z, 1e-4F, "front.z for yaw=" + yaw);
                assertEquals(cases[i][3], right.x, 1e-4F, "right.x for yaw=" + yaw);
                assertEquals(0F, right.y, 1e-4F, "right.y for yaw=" + yaw);
                assertEquals(cases[i][4], right.z, 1e-4F, "right.z for yaw=" + yaw);
            }
        }
    }

    @Test
    void updatesTextAndStyleInPlaceWithoutRespawningOrFlickering() throws Exception {
        try (Fixture fixture = new Fixture()) {
            fixture.sendText(42L, new Position3f(-2.6F, 72F, 12.88F), 11.625F, new Position3f(0F, 180F, 0F),
                    64F, "§f§l2:30", true, 0x00000000, true);
            assertEquals(1, fixture.count(ClientboundPackets26_1.ADD_ENTITY));
            assertEquals(1, fixture.count(ClientboundPackets26_1.SET_ENTITY_DATA));
            final int javaId = fixture.last(ClientboundPackets26_1.ADD_ENTITY).get(Types.VAR_INT, 0);
            fixture.packets.clear();

            // Exact same payload should emit nothing.
            fixture.sendText(42L, new Position3f(-2.6F, 72F, 12.88F), 11.625F, new Position3f(0F, 180F, 0F),
                    64F, "§f§l2:30", true, 0x00000000, true);
            assertTrue(fixture.packets.isEmpty());

            // Next second of countdown: same id & position, new text -> in-place SET_ENTITY_DATA only.
            fixture.sendText(42L, new Position3f(-2.6F, 72F, 12.88F), 11.625F, new Position3f(0F, 180F, 0F),
                    64F, "§f§l2:29", true, 0x00000000, true);
            assertEquals(0, fixture.count(ClientboundPackets26_1.REMOVE_ENTITIES));
            assertEquals(0, fixture.count(ClientboundPackets26_1.ADD_ENTITY));
            assertEquals(1, fixture.count(ClientboundPackets26_1.SET_ENTITY_DATA));
            assertEquals(javaId, fixture.last(ClientboundPackets26_1.SET_ENTITY_DATA).get(Types.VAR_INT, 0));
            assertEquals(TextUtil.stringToNbt("§f§l2:29"), fixture.lastMetadata().get(EntityDataFields.TEXT));
            fixture.packets.clear();

            // Changing rotation or backgroundColor must not be ignored by ShapeInfo.matches().
            fixture.sendText(42L, new Position3f(-2.6F, 72F, 12.88F), 11.625F, new Position3f(0F, 90F, 0F),
                    64F, "§f§l2:29", true, 0x20000000, false);
            assertEquals(0, fixture.count(ClientboundPackets26_1.REMOVE_ENTITIES));
            assertEquals(0, fixture.count(ClientboundPackets26_1.ADD_ENTITY));
            assertEquals(1, fixture.count(ClientboundPackets26_1.SET_ENTITY_DATA));
            final Map<String, Object> updated = fixture.lastMetadata();
            assertEquals(0x20000000, updated.get(EntityDataFields.BACKGROUND_COLOR));
            assertEquals(ScriptDebugTextTracker.STYLE_SEE_THROUGH, updated.get(EntityDataFields.STYLE_FLAGS));
            fixture.packets.clear();

            // Changing world position respawns cleanly.
            fixture.sendText(42L, new Position3f(-1.6F, 72F, 12.88F), 11.625F, new Position3f(0F, 90F, 0F),
                    64F, "§f§l2:29", true, 0x20000000, false);
            assertEquals(1, fixture.count(ClientboundPackets26_1.REMOVE_ENTITIES));
            assertEquals(1, fixture.count(ClientboundPackets26_1.ADD_ENTITY));
            assertEquals(1, fixture.count(ClientboundPackets26_1.SET_ENTITY_DATA));
        }
    }

    @Test
    void calibratesTransparentBackgroundDepthTestFullBrightAndVerticalCentering() throws Exception {
        try (Fixture fixture = new Fixture()) {
            // Single-line 15.5x night gate wall timer: transparent bg, depth test ON.
            fixture.sendText(1L, new Position3f(0F, 72F, 10F), 15.5F, new Position3f(0F, 180F, 0F),
                    64F, "§f§l2:30", true, 0x00000000, true);
            final Map<String, Object> gateMeta = fixture.lastMetadata();
            assertEquals(0x00000000, gateMeta.get(EntityDataFields.BACKGROUND_COLOR));
            assertEquals((byte) 0, gateMeta.get(EntityDataFields.STYLE_FLAGS));
            assertEquals(ScriptDebugTextTracker.FULL_BRIGHT_OVERRIDE, gateMeta.get(EntityDataFields.BRIGHTNESS_OVERRIDE));
            assertEquals(new Vector3f(15.5F, 15.5F, 15.5F), gateMeta.get(EntityDataFields.SCALE));
            // Single line height = (1*10 - 1) * 0.025 * 15.5 = 3.4875 blocks -> center offset = -1.74375 blocks.
            final Vector3f gateTrans = (Vector3f) gateMeta.get(EntityDataFields.TRANSLATION);
            assertEquals(0F, gateTrans.x(), 1e-5F);
            assertEquals(-1.74375F, gateTrans.y(), 1e-5F);
            assertEquals(0F, gateTrans.z(), 1e-5F);

            fixture.packets.clear();
            // 3-line floating text with default background & depth test OFF (see-through) & billboarding.
            fixture.sendText(2L, new Position3f(0F, 70F, 0F), 2.0F, null,
                    32F, "Line1\nLine2\nLine3", false, null, false);
            final Map<String, Object> multiMeta = fixture.lastMetadata();
            assertEquals(ScriptDebugTextTracker.BILLBOARD_CENTER, multiMeta.get(EntityDataFields.BILLBOARD_RENDER_CONSTRAINTS));
            assertEquals(ScriptDebugTextTracker.DEFAULT_BACKGROUND_COLOR, multiMeta.get(EntityDataFields.BACKGROUND_COLOR));
            assertEquals(ScriptDebugTextTracker.STYLE_SEE_THROUGH, multiMeta.get(EntityDataFields.STYLE_FLAGS));
            assertEquals(0.5F, (Float) multiMeta.get(EntityDataFields.VIEW_RANGE), 1e-5F);
            // 3 lines height = (3*10 - 1) * 0.025 * 2.0 = 1.45 blocks -> center offset = -0.725 blocks.
            final Vector3f multiTrans = (Vector3f) multiMeta.get(EntityDataFields.TRANSLATION);
            assertEquals(0F, multiTrans.x(), 1e-5F);
            assertEquals(-0.725F, multiTrans.y(), 1e-5F);
            assertEquals(0F, multiTrans.z(), 1e-5F);
        }
    }

    private static final class Fixture implements AutoCloseable {
        final EmbeddedChannel channel = new EmbeddedChannel();
        final UserConnectionImpl user = new UserConnectionImpl(this.channel);
        final List<PacketWrapper> packets = new ArrayList<>();
        final ScriptDebugTextTracker tracker;
        private final Field managerField = Via.class.getDeclaredField("manager");
        private final Field fieldsField = BedrockMappingData.class.getDeclaredField("javaEntityDataFields");
        private final Field displayIdField = EntityTypes1_21_11.class.getDeclaredField("id");
        private final int previousDisplayId;
        private final Object previousManager;
        private final Object previousFields;

        Fixture() throws Exception {
            this.managerField.setAccessible(true);
            this.fieldsField.setAccessible(true);
            this.displayIdField.setAccessible(true);
            this.previousDisplayId = this.displayIdField.getInt(EntityTypes1_21_11.TEXT_DISPLAY);
            this.previousManager = this.managerField.get(null);
            this.previousFields = this.fieldsField.get(BedrockProtocol.MAPPINGS);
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
            this.managerField.set(null, manager);
            this.displayIdField.setInt(EntityTypes1_21_11.TEXT_DISPLAY, 1);
            this.fieldsField.set(BedrockProtocol.MAPPINGS, Map.of(EntityTypes1_21_11.TEXT_DISPLAY, TEXT_DISPLAY_FIELDS));

            this.user.getStoredObjects().put(EntityTracker.class, new EntityTracker(this.user));
            this.user.put(new JavaPassengerTracker(this.user));
            this.tracker = new ScriptDebugTextTracker(this.user);
            this.user.put(this.tracker);
        }

        void sendText(final long id, final Position3f location, final Float scale, final Position3f rotation,
                      final Float maxRenderDistance, final String text, final boolean textRotation,
                      final Integer backgroundColor, final boolean depthTest) {
            final ByteBuf buf = Unpooled.buffer();
            try {
                BedrockTypes.UNSIGNED_VAR_INT.write(buf, 1); // count
                BedrockTypes.UNSIGNED_VAR_LONG.write(buf, id);
                writeOptional(buf, (byte) ScriptModuleDebugUtilities_ScriptDebugShapeType.Text.getValue(), Types.BYTE);
                writeOptional(buf, location, BedrockTypes.POSITION_3F);
                writeOptional(buf, scale, BedrockTypes.FLOAT_LE);
                writeOptional(buf, rotation, BedrockTypes.POSITION_3F);
                writeOptional(buf, Float.MAX_VALUE, BedrockTypes.FLOAT_LE); // totalTimeLeft
                writeOptional(buf, maxRenderDistance, BedrockTypes.FLOAT_LE);
                writeOptional(buf, null, BedrockTypes.INT_LE); // color
                writeOptional(buf, 0, BedrockTypes.VAR_INT); // dimension
                writeOptional(buf, null, BedrockTypes.UNSIGNED_VAR_LONG); // attachedRuntimeId
                BedrockTypes.UNSIGNED_VAR_INT.write(buf, 0); // payloadType
                BedrockTypes.STRING.write(buf, text);
                Types.BOOLEAN.write(buf, textRotation);
                writeOptional(buf, backgroundColor, BedrockTypes.INT_LE);
                Types.BOOLEAN.write(buf, depthTest);
                Types.BOOLEAN.write(buf, false); // showBackface
                Types.BOOLEAN.write(buf, false); // showTextBackface

                final PacketWrapper wrapper = new PacketWrapperImpl(ClientboundBedrockPackets.PRIMITIVE_SHAPES, buf, this.user);
                this.tracker.handlePrimitiveShapes(wrapper);
            } finally {
                buf.release();
            }
        }

        private static <T> void writeOptional(final ByteBuf buf, final T value, final Type<T> type) {
            Types.BOOLEAN.write(buf, value != null);
            if (value != null) {
                type.write(buf, value);
            }
        }

        long count(final ClientboundPackets26_1 type) {
            return this.packets.stream().filter(p -> p.getPacketType() == type).count();
        }

        PacketWrapper last(final ClientboundPackets26_1 type) {
            for (int i = this.packets.size() - 1; i >= 0; i--) {
                if (this.packets.get(i).getPacketType() == type) {
                    return this.packets.get(i);
                }
            }
            fail("Missing packet " + type);
            return null;
        }

        Map<String, Object> lastMetadata() {
            final PacketWrapper wrapper = last(ClientboundPackets26_1.SET_ENTITY_DATA);
            final List<EntityData> list = wrapper.get(VersionedTypes.V26_1.entityDataList, 0);
            final Map<String, Object> result = new HashMap<>();
            for (final EntityData entry : list) {
                result.put(TEXT_DISPLAY_FIELDS.get(entry.id()), entry.getValue());
            }
            return result;
        }

        @Override
        public void close() throws Exception {
            this.displayIdField.setInt(EntityTypes1_21_11.TEXT_DISPLAY, this.previousDisplayId);
            this.fieldsField.set(BedrockProtocol.MAPPINGS, this.previousFields);
            this.managerField.set(null, this.previousManager);
            this.channel.finishAndReleaseAll();
        }
    }
}
