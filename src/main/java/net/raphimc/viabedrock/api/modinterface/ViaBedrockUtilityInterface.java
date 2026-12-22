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
package net.raphimc.viabedrock.api.modinterface;

import com.viaversion.viaversion.api.connection.UserConnection;
import com.viaversion.viaversion.api.minecraft.entities.EntityTypes1_21_11;
import com.viaversion.viaversion.api.minecraft.entitydata.EntityData;
import com.viaversion.viaversion.api.protocol.packet.PacketWrapper;
import com.viaversion.viaversion.api.protocol.packet.PacketType;
import com.viaversion.viaversion.api.protocol.packet.State;
import com.viaversion.viaversion.api.type.Types;
import com.viaversion.viaversion.protocols.v1_21_11to26_1.packet.ClientboundPackets26_1;
import com.viaversion.viaversion.protocols.v1_21_7to1_21_9.packet.ClientboundConfigurationPackets1_21_9;
import net.raphimc.viabedrock.protocol.BedrockProtocol;
import net.raphimc.viabedrock.api.model.entity.CustomEntity;
import net.raphimc.viabedrock.api.model.entity.Entity;
import net.raphimc.viabedrock.protocol.data.enums.bedrock.generated.ActorDataIDs;
import net.raphimc.viabedrock.protocol.model.SkinData;
import net.raphimc.viabedrock.protocol.storage.ChannelStorage;
import net.raphimc.viabedrock.protocol.storage.JavaPlayerStateStorage;
import net.raphimc.viabedrock.protocol.types.primitive.ImageType;

import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;

public class ViaBedrockUtilityInterface {

    // This channel WILL ONLY be used to confirm that ViaBedrockUtility is present, the server will use viabedrockutility:data to respond
    public static final String CONFIRM_CHANNEL = "viabedrockutility:confirm";

    public static final String CHANNEL = "viabedrockutility:data";
    public static final String PLAYER_STATE_CHANNEL = "viabedrockutility:player_state";
    public static final String PLAYER_VISUAL_STATE_V1_CAPABILITY = "viabedrockutility:player_visual_state_v1";
    public static final String PLAYER_ANIMATION_V1_CAPABILITY = "viabedrockutility:player_animation_v1";
    public static final String INPUT_LOCKS_V1_CAPABILITY = "viabedrockutility:input_locks_v1";
    public static final String INPUT_LOCKS_V2_CAPABILITY = "viabedrockutility:input_locks_v2";
    public static final String INPUT_LOCKS_V3_CAPABILITY = "viabedrockutility:input_locks_v3";
    public static final int INPUT_LOCKS_V3_FLAGS = 6 | (1 << 6) | (1 << 8);
    public static final String CUSTOM_ENTITY_MOTION_V1_CAPABILITY = "viabedrockutility:custom_entity_motion_v1";
    public static final String WITHER_SKULL_MOTION_V1_CAPABILITY = "viabedrockutility:wither_skull_motion_v1";
    public static final String CUSTOM_SEAT_OFFSET_V1_CAPABILITY = "viabedrockutility:custom_seat_offset_v1";
    public static final int CUSTOM_SEAT_OFFSET_CLEAR = 0;
    public static final int CUSTOM_SEAT_OFFSET_SET = 1;
    public static final String ENTITY_PROPERTIES_V1_CAPABILITY = "viabedrockutility:entity_properties_v1";
    public static final String CUSTOM_SPECTATOR_PROPERTY = "easecation:custom_spectator";
    /** Client capability: unmapped Bedrock particle effects can use anchor-aware V2 requests. */
    public static final String PARTICLE_RUNTIME_V2_CAPABILITY = "viabedrockutility:particle_runtime_v2";
    static final int MAX_PAYLOAD_SIZE = 1_048_576;
    static final int SKIN_DATA_HEADER_SIZE = Integer.BYTES + 2 * Long.BYTES + Integer.BYTES;
    static final int SKIN_ANIMATION_DATA_HEADER_SIZE = SKIN_DATA_HEADER_SIZE + Integer.BYTES;
    static final int SKIN_DATA_CHUNK_SIZE = MAX_PAYLOAD_SIZE - SKIN_DATA_HEADER_SIZE;
    static final int SKIN_ANIMATION_DATA_CHUNK_SIZE = MAX_PAYLOAD_SIZE - SKIN_ANIMATION_DATA_HEADER_SIZE;

    public static void confirmPresence(final UserConnection user) {
        final PacketWrapper pluginMessage = PacketWrapper.create(customPayloadType(user), user);
        pluginMessage.write(Types.STRING, CHANNEL); // Channel
        pluginMessage.write(Types.INT, PayloadType.CONFIRM.ordinal()); // Type
        pluginMessage.send(BedrockProtocol.class);
    }

    private static PacketType customPayloadType(final UserConnection user) {
        // FINISH_CONFIGURATION advances the outbound stream before its acknowledgement arrives.
        // clientState can still be CONFIGURATION after the client has switched to PLAY.
        return user.getProtocolInfo().getServerState() == State.CONFIGURATION
                ? ClientboundConfigurationPackets1_21_9.CUSTOM_PAYLOAD
                : ClientboundPackets26_1.CUSTOM_PAYLOAD;
    }

    public static void handlePlayerState(final UserConnection user, final byte[] payload) {
        if (user.getProtocolInfo().getClientState() == State.PLAY) {
            user.get(JavaPlayerStateStorage.class).updateFromPayload(payload);
        }
    }

    public static void spawnCustomEntity(final UserConnection user, final UUID uuid, final String identifier, final Map<ActorDataIDs, EntityData> entityData) {
        spawnCustomEntity(user, uuid, identifier, ModelRequestState.from(entityData));
    }

    public static void spawnCustomEntity(final UserConnection user, final UUID uuid, final String identifier, final ModelRequestState state) {
        final PacketWrapper pluginMessage = PacketWrapper.create(ClientboundPackets26_1.CUSTOM_PAYLOAD, user);
        pluginMessage.write(Types.STRING, CHANNEL); // Channel
        pluginMessage.write(Types.INT, PayloadType.MODEL_REQUEST.ordinal()); // Type

        pluginMessage.write(Types.UUID, uuid);
        writeString(pluginMessage, identifier);

        boolean writeBitmask1 = state.flags() != null;
        pluginMessage.write(Types.BOOLEAN, writeBitmask1);
        if (writeBitmask1) {
            pluginMessage.write(Types.LONG, state.flags());
        }
        boolean writeBitmask2 = state.extendedFlags() != null;
        pluginMessage.write(Types.BOOLEAN, writeBitmask2);
        if (writeBitmask2) {
            pluginMessage.write(Types.LONG, state.extendedFlags());
        }

        boolean writeVariant = state.variant() != null;
        pluginMessage.write(Types.BOOLEAN, writeVariant);
        if (writeVariant) {
            pluginMessage.write(Types.INT, state.variant());
        }

        boolean writeMarkVariant = state.markVariant() != null;
        pluginMessage.write(Types.BOOLEAN, writeMarkVariant);
        if (writeMarkVariant) {
            pluginMessage.write(Types.INT, state.markVariant());
        }

        boolean writeSkinId = state.skinId() != null;
        pluginMessage.write(Types.BOOLEAN, writeSkinId);
        if (writeSkinId) {
            pluginMessage.write(Types.INT, state.skinId());
        }

        boolean writeScale = state.scale() != null;
        pluginMessage.write(Types.BOOLEAN, writeScale);
        if (writeScale) {
            pluginMessage.write(Types.FLOAT, state.scale());
        }

        pluginMessage.send(BedrockProtocol.class);
    }

    /** Exact optional MODEL_REQUEST values; equality includes absence versus an explicit zero. */
    public record ModelRequestState(Long flags, Long extendedFlags, Integer variant,
                                    Integer markVariant, Integer skinId, Float scale) {
        public static ModelRequestState from(final Map<ActorDataIDs, EntityData> entityData) {
            return new ModelRequestState(value(entityData, ActorDataIDs.RESERVED_0),
                    value(entityData, ActorDataIDs.RESERVED_092), value(entityData, ActorDataIDs.VARIANT),
                    value(entityData, ActorDataIDs.MARK_VARIANT), value(entityData, ActorDataIDs.SKIN_ID),
                    value(entityData, ActorDataIDs.RESERVED_038));
        }

        private static <T> T value(final Map<ActorDataIDs, EntityData> entityData, final ActorDataIDs id) {
            final EntityData data = entityData.get(id);
            return data == null ? null : data.value();
        }
    }

    public static void sendSkin(final UserConnection user, final UUID uuid, final SkinData skin) {
        if (skin.skinData() == null) {
            return;
        }

        final boolean hasGeometry = !skin.geometryData().isEmpty() && !skin.geometryData().toLowerCase(Locale.ROOT).equals("null");
        final byte[] skinData = ImageType.getImageData(skin.skinData());
        final int chunkCount = (int) Math.ceil(skinData.length / (double) SKIN_DATA_CHUNK_SIZE);

        {
            final PacketWrapper pluginMessage = PacketWrapper.create(ClientboundPackets26_1.CUSTOM_PAYLOAD, user);
            pluginMessage.write(Types.STRING, CHANNEL); // Channel
            pluginMessage.write(Types.INT, PayloadType.SKIN_INFORMATION.ordinal());
            pluginMessage.write(Types.UUID, uuid);
            pluginMessage.write(Types.INT, skin.skinData().getWidth());
            pluginMessage.write(Types.INT, skin.skinData().getHeight());

            writeString(pluginMessage, skin.skinResourcePatch());
            pluginMessage.write(Types.BOOLEAN, hasGeometry);
            if (hasGeometry) {
                writeString(pluginMessage, skin.geometryData());
            }

            pluginMessage.write(Types.INT, chunkCount);
            pluginMessage.scheduleSend(BedrockProtocol.class);
        }
        for (int i = 0; i < chunkCount; i++) {
            final PacketWrapper pluginMessage = PacketWrapper.create(ClientboundPackets26_1.CUSTOM_PAYLOAD, user);
            pluginMessage.write(Types.STRING, CHANNEL); // Channel
            pluginMessage.write(Types.INT, PayloadType.SKIN_DATA.ordinal());
            pluginMessage.write(Types.UUID, uuid);
            pluginMessage.write(Types.INT, i);
            if (chunkCount == 1) { // Fast path
                pluginMessage.write(Types.REMAINING_BYTES, skinData);
            } else {
                pluginMessage.write(Types.REMAINING_BYTES, Arrays.copyOfRange(skinData, i * SKIN_DATA_CHUNK_SIZE, Math.min((i + 1) * SKIN_DATA_CHUNK_SIZE, skinData.length)));
            }
            pluginMessage.scheduleSend(BedrockProtocol.class);
        }
        if (skin.capeData() != null) {
            final byte[] capeData = ImageType.getImageData(skin.capeData());

            final PacketWrapper pluginMessage = PacketWrapper.create(ClientboundPackets26_1.CUSTOM_PAYLOAD, user);
            pluginMessage.write(Types.STRING, CHANNEL); // Channel
            pluginMessage.write(Types.INT, PayloadType.CAPE.ordinal());
            pluginMessage.write(Types.UUID, uuid);
            pluginMessage.write(Types.INT, skin.capeData().getWidth());
            pluginMessage.write(Types.INT, skin.capeData().getHeight());
            writeString(pluginMessage, skin.capeId());
            pluginMessage.write(Types.INT, capeData.length);
            pluginMessage.write(Types.REMAINING_BYTES, capeData);
            pluginMessage.scheduleSend(BedrockProtocol.class);
        }
        if (skin.animations() != null && !skin.animations().isEmpty()) {
            for (int animIndex = 0; animIndex < skin.animations().size(); animIndex++) {
                final SkinData.AnimationData anim = skin.animations().get(animIndex);
                if (anim.image() == null) continue;

                final byte[] animData = ImageType.getImageData(anim.image());
                final int animChunkCount = (int) Math.ceil(animData.length / (double) SKIN_ANIMATION_DATA_CHUNK_SIZE);

                {
                    final PacketWrapper pluginMessage = PacketWrapper.create(ClientboundPackets26_1.CUSTOM_PAYLOAD, user);
                    pluginMessage.write(Types.STRING, CHANNEL);
                    pluginMessage.write(Types.INT, PayloadType.SKIN_ANIMATION_INFO.ordinal());
                    pluginMessage.write(Types.UUID, uuid);
                    pluginMessage.write(Types.INT, animIndex);
                    pluginMessage.write(Types.INT, anim.type());
                    pluginMessage.write(Types.FLOAT, anim.frames());
                    pluginMessage.write(Types.INT, anim.expression());
                    pluginMessage.write(Types.INT, anim.image().getWidth());
                    pluginMessage.write(Types.INT, anim.image().getHeight());
                    pluginMessage.write(Types.INT, animChunkCount);
                    pluginMessage.scheduleSend(BedrockProtocol.class);
                }
                for (int i = 0; i < animChunkCount; i++) {
                    final PacketWrapper pluginMessage = PacketWrapper.create(ClientboundPackets26_1.CUSTOM_PAYLOAD, user);
                    pluginMessage.write(Types.STRING, CHANNEL);
                    pluginMessage.write(Types.INT, PayloadType.SKIN_ANIMATION_DATA.ordinal());
                    pluginMessage.write(Types.UUID, uuid);
                    pluginMessage.write(Types.INT, animIndex);
                    pluginMessage.write(Types.INT, i);
                    if (animChunkCount == 1) {
                        pluginMessage.write(Types.REMAINING_BYTES, animData);
                    } else {
                        pluginMessage.write(Types.REMAINING_BYTES, Arrays.copyOfRange(animData, i * SKIN_ANIMATION_DATA_CHUNK_SIZE, Math.min((i + 1) * SKIN_ANIMATION_DATA_CHUNK_SIZE, animData.length)));
                    }
                    pluginMessage.scheduleSend(BedrockProtocol.class);
                }
            }
        }
    }

    private static void writeString(final PacketWrapper wrapper, final String s) {
        if (s == null) {
            throw new IllegalArgumentException("ViaBedrockUtility strings cannot be null");
        }
        final byte[] bytes = s.getBytes(StandardCharsets.UTF_8);
        if (bytes.length > MAX_PAYLOAD_SIZE) {
            throw new IllegalArgumentException("ViaBedrockUtility string exceeds " + MAX_PAYLOAD_SIZE + " bytes");
        }
        wrapper.write(Types.INT, bytes.length);
        wrapper.write(Types.REMAINING_BYTES, bytes);
    }

    private enum PayloadType {
        CONFIRM, MODEL_REQUEST, ANIMATE,
        CAPE, SKIN_INFORMATION, SKIN_DATA,
        SKIN_ANIMATION_INFO, SKIN_ANIMATION_DATA,
        SPAWN_PARTICLE, SPAWN_PARTICLE_V2,
        PLAYER_VISUAL_STATE, PLAYER_ANIMATE, INPUT_LOCKS, CUSTOM_ENTITY_MOTION, INPUT_LOCKS_V2, INPUT_LOCKS_V3, CUSTOM_SEAT_OFFSET, ENTITY_PROPERTIES
    }

    /** 确认新代理能区分普通移动与瞬移，旧代理不会误启用客户端插值。 */
    public static void confirmCustomEntityMotion(final UserConnection user) {
        if (!supportsCustomEntityMotion(user)) {
            return;
        }
        final PacketWrapper confirmation = PacketWrapper.create(customPayloadType(user), user);
        confirmation.write(Types.STRING, CHANNEL);
        confirmation.write(Types.INT, PayloadType.CUSTOM_ENTITY_MOTION.ordinal());
        confirmation.write(Types.UNSIGNED_BYTE, (short) 0);
        confirmation.send(BedrockProtocol.class);
    }

    public static void confirmWitherSkullMotion(final UserConnection user) {
        if (!supportsWitherSkullMotion(user)) {
            return;
        }
        final PacketWrapper confirmation = PacketWrapper.create(customPayloadType(user), user);
        confirmation.write(Types.STRING, CHANNEL);
        confirmation.write(Types.INT, PayloadType.CUSTOM_ENTITY_MOTION.ordinal());
        confirmation.write(Types.UNSIGNED_BYTE, (short) 2);
        confirmation.send(BedrockProtocol.class);
    }

    /** 保留已协商实体的瞬移语义，普通移动仍通过原生位置包插值。 */
    public static boolean writeCustomEntityTeleport(final PacketWrapper wrapper, final Entity entity,
                                                    final boolean teleported) {
        if (!teleported) {
            return false;
        }
        final int action;
        if (entity instanceof CustomEntity && supportsCustomEntityMotion(wrapper.user())) {
            action = 1;
        } else if (entity.javaType() == EntityTypes1_21_11.WITHER_SKULL && entity.usesVanillaJavaType()
                && supportsWitherSkullMotion(wrapper.user())) {
            action = 3;
        } else {
            return false;
        }
        wrapper.clearPacket();
        wrapper.setPacketType(ClientboundPackets26_1.CUSTOM_PAYLOAD);
        wrapper.write(Types.STRING, CHANNEL);
        wrapper.write(Types.INT, PayloadType.CUSTOM_ENTITY_MOTION.ordinal());
        wrapper.write(Types.UNSIGNED_BYTE, (short) action);
        wrapper.write(Types.UUID, entity.javaUuid());
        wrapper.write(Types.DOUBLE, (double) entity.position().x());
        wrapper.write(Types.DOUBLE, (double) entity.position().y() - entity.eyeOffset());
        wrapper.write(Types.DOUBLE, (double) entity.position().z());
        wrapper.write(Types.FLOAT, entity.rotation().y());
        wrapper.write(Types.FLOAT, entity.rotation().x());
        wrapper.write(Types.BOOLEAN, entity.isOnGround());
        return true;
    }

    private static boolean supportsCustomEntityMotion(final UserConnection user) {
        final ChannelStorage channels = user.get(ChannelStorage.class);
        return channels != null && channels.hasChannel(CONFIRM_CHANNEL)
                && channels.hasChannel(CUSTOM_ENTITY_MOTION_V1_CAPABILITY);
    }

    private static boolean supportsWitherSkullMotion(final UserConnection user) {
        final ChannelStorage channels = user.get(ChannelStorage.class);
        return channels != null && channels.hasChannel(CONFIRM_CHANNEL)
                && channels.hasChannel(WITHER_SKULL_MOTION_V1_CAPABILITY);
    }

    public static boolean supportsCustomSeatOffset(final UserConnection user) {
        final ChannelStorage channels = user.get(ChannelStorage.class);
        return channels != null && channels.hasChannel(CONFIRM_CHANNEL)
                && channels.hasChannel(CUSTOM_SEAT_OFFSET_V1_CAPABILITY);
    }

    public static boolean supportsEntityProperties(final UserConnection user) {
        final ChannelStorage channels = user.get(ChannelStorage.class);
        return channels != null && channels.hasChannel(CONFIRM_CHANNEL)
                && channels.hasChannel(ENTITY_PROPERTIES_V1_CAPABILITY);
    }

    static final int MAX_ENTITY_PROPERTIES_PER_PACKET = 256;
    static final int MAX_ENTITY_PROPERTY_STRING_BYTES = 1024;

    public static boolean sendEntityProperties(final UserConnection user, final UUID entityUuid,
                                               final Map<String, Object> properties) {
        if (!supportsEntityProperties(user) || entityUuid == null || properties == null || properties.isEmpty()) {
            return false;
        }
        // 与 VBU 解码器上限对齐：过滤异常超长键/值并按 256 项分批发送，避免上游异常包导致客户端断连
        final Map<String, Object> batch = new LinkedHashMap<>();
        boolean sent = false;
        for (Map.Entry<String, Object> entry : properties.entrySet()) {
            final String name = entry.getKey();
            final Object value = entry.getValue();
            if (!isValidEntityPropertyEntry(name, value)) {
                continue;
            }
            batch.put(name, value);
            if (batch.size() >= MAX_ENTITY_PROPERTIES_PER_PACKET) {
                final PacketWrapper pluginMessage = PacketWrapper.create(ClientboundPackets26_1.CUSTOM_PAYLOAD, user);
                writeEntityProperties(pluginMessage, entityUuid, batch);
                pluginMessage.send(BedrockProtocol.class);
                batch.clear();
                sent = true;
            }
        }
        if (!batch.isEmpty()) {
            final PacketWrapper pluginMessage = PacketWrapper.create(ClientboundPackets26_1.CUSTOM_PAYLOAD, user);
            writeEntityProperties(pluginMessage, entityUuid, batch);
            pluginMessage.send(BedrockProtocol.class);
            sent = true;
        }
        return sent;
    }

    private static boolean isValidEntityPropertyEntry(final String name, final Object value) {
        if (name == null || name.isEmpty() || name.getBytes(StandardCharsets.UTF_8).length > MAX_ENTITY_PROPERTY_STRING_BYTES) {
            return false;
        }
        if (value instanceof Boolean || value instanceof Integer) {
            return true;
        }
        if (value instanceof Float number) {
            return Float.isFinite(number);
        }
        if (value instanceof String text) {
            return text.getBytes(StandardCharsets.UTF_8).length <= MAX_ENTITY_PROPERTY_STRING_BYTES;
        }
        return false;
    }

    static void writeEntityProperties(final PacketWrapper pluginMessage, final UUID entityUuid,
                                      final Map<String, Object> properties) {
        if (entityUuid == null) {
            throw new IllegalArgumentException("Entity properties UUID cannot be null");
        }
        if (properties == null || properties.isEmpty()) {
            throw new IllegalArgumentException("Entity properties map cannot be null or empty");
        }
        if (properties.size() > MAX_ENTITY_PROPERTIES_PER_PACKET) {
            throw new IllegalArgumentException("Entity properties count exceeds limit: " + properties.size());
        }
        pluginMessage.write(Types.STRING, CHANNEL);
        pluginMessage.write(Types.INT, PayloadType.ENTITY_PROPERTIES.ordinal());
        pluginMessage.write(Types.UUID, entityUuid);
        pluginMessage.write(Types.INT, properties.size());
        for (Map.Entry<String, Object> entry : properties.entrySet()) {
            final String name = entry.getKey();
            if (name == null || name.isEmpty() || name.getBytes(StandardCharsets.UTF_8).length > MAX_ENTITY_PROPERTY_STRING_BYTES) {
                throw new IllegalArgumentException("Invalid entity property name: " + name);
            }
            writeString(pluginMessage, name);
            final Object value = entry.getValue();
            if (value instanceof Boolean flag) {
                pluginMessage.write(Types.UNSIGNED_BYTE, (short) 0);
                pluginMessage.write(Types.BOOLEAN, flag);
            } else if (value instanceof Integer number) {
                pluginMessage.write(Types.UNSIGNED_BYTE, (short) 1);
                pluginMessage.write(Types.INT, number);
            } else if (value instanceof Float number) {
                if (!Float.isFinite(number)) {
                    throw new IllegalArgumentException("Non-finite float entity property: " + name);
                }
                pluginMessage.write(Types.UNSIGNED_BYTE, (short) 2);
                pluginMessage.write(Types.FLOAT, number);
            } else if (value instanceof String text) {
                if (text.getBytes(StandardCharsets.UTF_8).length > MAX_ENTITY_PROPERTY_STRING_BYTES) {
                    throw new IllegalArgumentException("Oversize string entity property: " + name);
                }
                pluginMessage.write(Types.UNSIGNED_BYTE, (short) 3);
                writeString(pluginMessage, text);
            } else {
                throw new IllegalArgumentException("Unsupported entity property value for " + name + ": " + value);
            }
        }
    }

    public static boolean sendCustomSeatOffset(final UserConnection user, final UUID passengerUuid,
                                               final float offsetX, final float offsetY, final float offsetZ,
                                               final boolean lockRotation, final float rotationOffsetDegrees) {
        if (!supportsCustomSeatOffset(user)) {
            return false;
        }
        final PacketWrapper pluginMessage = PacketWrapper.create(ClientboundPackets26_1.CUSTOM_PAYLOAD, user);
        writeCustomSeatOffset(pluginMessage, passengerUuid, offsetX, offsetY, offsetZ, lockRotation, rotationOffsetDegrees);
        pluginMessage.send(BedrockProtocol.class);
        return true;
    }

    static void writeCustomSeatOffset(final PacketWrapper pluginMessage, final UUID passengerUuid,
                                      final float offsetX, final float offsetY, final float offsetZ,
                                      final boolean lockRotation, final float rotationOffsetDegrees) {
        if (passengerUuid == null) {
            throw new IllegalArgumentException("Custom seat offset passenger UUID cannot be null");
        }
        if (!Float.isFinite(offsetX) || !Float.isFinite(offsetY) || !Float.isFinite(offsetZ)
                || !Float.isFinite(rotationOffsetDegrees)) {
            throw new IllegalArgumentException("Custom seat offset contains a non-finite component");
        }
        pluginMessage.write(Types.STRING, CHANNEL);
        pluginMessage.write(Types.INT, PayloadType.CUSTOM_SEAT_OFFSET.ordinal());
        pluginMessage.write(Types.UNSIGNED_BYTE, (short) CUSTOM_SEAT_OFFSET_SET);
        pluginMessage.write(Types.UUID, passengerUuid);
        pluginMessage.write(Types.FLOAT, offsetX);
        pluginMessage.write(Types.FLOAT, offsetY);
        pluginMessage.write(Types.FLOAT, offsetZ);
        pluginMessage.write(Types.BOOLEAN, lockRotation);
        pluginMessage.write(Types.FLOAT, rotationOffsetDegrees);
    }

    public static boolean clearCustomSeatOffset(final UserConnection user, final UUID passengerUuid) {
        if (!supportsCustomSeatOffset(user)) {
            return false;
        }
        final PacketWrapper pluginMessage = PacketWrapper.create(ClientboundPackets26_1.CUSTOM_PAYLOAD, user);
        writeClearCustomSeatOffset(pluginMessage, passengerUuid);
        pluginMessage.send(BedrockProtocol.class);
        return true;
    }

    static void writeClearCustomSeatOffset(final PacketWrapper pluginMessage, final UUID passengerUuid) {
        if (passengerUuid == null) {
            throw new IllegalArgumentException("Custom seat offset passenger UUID cannot be null");
        }
        pluginMessage.write(Types.STRING, CHANNEL);
        pluginMessage.write(Types.INT, PayloadType.CUSTOM_SEAT_OFFSET.ordinal());
        pluginMessage.write(Types.UNSIGNED_BYTE, (short) CUSTOM_SEAT_OFFSET_CLEAR);
        pluginMessage.write(Types.UUID, passengerUuid);
    }

    public static boolean sendInputLocks(final UserConnection user, final int flags, final boolean immobile) {
        final PacketWrapper pluginMessage = PacketWrapper.create(ClientboundPackets26_1.CUSTOM_PAYLOAD, user);
        if (!writeInputLocks(pluginMessage, flags, immobile)) return false;
        pluginMessage.send(BedrockProtocol.class);
        return true;
    }

    /** 新客户端原子接收权限与定身，v1只降级为禁用输入，不能改写历史位的语义。 */
    static boolean writeInputLocks(final PacketWrapper pluginMessage, final int flags, final boolean immobile) {
        final UserConnection user = pluginMessage.user();
        final ChannelStorage channels = user.get(ChannelStorage.class);
        if (channels == null) return false;
        final boolean v3 = channels.hasChannel(INPUT_LOCKS_V3_CAPABILITY);
        final boolean v2 = v3 || channels.hasChannel(INPUT_LOCKS_V2_CAPABILITY);
        if (!v2 && !channels.hasChannel(INPUT_LOCKS_V1_CAPABILITY)) return false;
        pluginMessage.write(Types.STRING, CHANNEL);
        pluginMessage.write(Types.INT, v3 ? PayloadType.INPUT_LOCKS_V3.ordinal() : v2 ? PayloadType.INPUT_LOCKS_V2.ordinal() : PayloadType.INPUT_LOCKS.ordinal());
        pluginMessage.write(Types.INT, (flags & (v3 ? INPUT_LOCKS_V3_FLAGS : 6)) | (!v2 && immobile ? 4 : 0));
        if (v2) pluginMessage.write(Types.BOOLEAN, immobile);
        return true;
    }

    public static void sendPlayerVisualState(final UserConnection user, final UUID uuid, final boolean customSpectator) {
        final ChannelStorage channels = user.get(ChannelStorage.class);
        if (channels == null || !channels.hasChannel(PLAYER_VISUAL_STATE_V1_CAPABILITY)) {
            return;
        }

        final PacketWrapper pluginMessage = PacketWrapper.create(ClientboundPackets26_1.CUSTOM_PAYLOAD, user);
        pluginMessage.write(Types.STRING, CHANNEL);
        pluginMessage.write(Types.INT, PayloadType.PLAYER_VISUAL_STATE.ordinal());
        pluginMessage.write(Types.UUID, uuid);
        pluginMessage.write(Types.UNSIGNED_BYTE, (short) (customSpectator ? 1 : 0));
        pluginMessage.scheduleSend(BedrockProtocol.class);
    }

    public static void spawnParticle(final UserConnection user, final String identifier, final float x, final float y, final float z) {
        spawnParticle(user, identifier, x, y, z, null);
    }

    public static void spawnParticle(final UserConnection user, final String identifier, final float x, final float y, final float z, final String molangVarsJson) {
        java.util.logging.Logger.getLogger("ViaBedrock").log(java.util.logging.Level.FINE, "[Particle:L2] Sending SPAWN_PARTICLE payload: " + identifier + " at (" + x + ", " + y + ", " + z + ") molang=" + (molangVarsJson != null));
        final PacketWrapper pluginMessage = PacketWrapper.create(ClientboundPackets26_1.CUSTOM_PAYLOAD, user);
        pluginMessage.write(Types.STRING, CHANNEL);
        pluginMessage.write(Types.INT, PayloadType.SPAWN_PARTICLE.ordinal());
        writeString(pluginMessage, identifier);
        pluginMessage.write(Types.FLOAT, x);
        pluginMessage.write(Types.FLOAT, y);
        pluginMessage.write(Types.FLOAT, z);
        if (molangVarsJson != null && !molangVarsJson.isEmpty()) {
            pluginMessage.write(Types.BOOLEAN, true);
            writeString(pluginMessage, molangVarsJson);
        } else {
            pluginMessage.write(Types.BOOLEAN, false);
        }
        pluginMessage.scheduleSend(BedrockProtocol.class);
    }

    /**
     * Sends a V2 particle request without reinterpreting SpawnParticleEffect coordinates. XYZ is
     * absolute for a world anchor and an entity-local offset for an entity anchor.
     */
    public static void spawnParticleV2(final UserConnection user, final String identifier,
                                       final int anchorKind, final UUID ownerUuid,
                                       final float x, final float y, final float z,
                                       final String molangVarsJson) {
        if (anchorKind < 0 || anchorKind > 1) {
            throw new IllegalArgumentException("Unsupported particle anchor kind: " + anchorKind);
        }
        if ((anchorKind == 0) != (ownerUuid == null)) {
            throw new IllegalArgumentException("Particle anchor kind and owner UUID are inconsistent");
        }
        if (!Float.isFinite(x) || !Float.isFinite(y) || !Float.isFinite(z)) {
            throw new IllegalArgumentException("Particle position contains a non-finite component");
        }
        final PacketWrapper pluginMessage = PacketWrapper.create(ClientboundPackets26_1.CUSTOM_PAYLOAD, user);
        pluginMessage.write(Types.STRING, CHANNEL);
        pluginMessage.write(Types.INT, PayloadType.SPAWN_PARTICLE_V2.ordinal());
        writeString(pluginMessage, identifier);
        pluginMessage.write(Types.UNSIGNED_BYTE, (short) anchorKind);
        pluginMessage.write(Types.BOOLEAN, ownerUuid != null);
        if (ownerUuid != null) pluginMessage.write(Types.UUID, ownerUuid);
        pluginMessage.write(Types.FLOAT, x);
        pluginMessage.write(Types.FLOAT, y);
        pluginMessage.write(Types.FLOAT, z);
        if (molangVarsJson != null && !molangVarsJson.isEmpty()) {
            pluginMessage.write(Types.BOOLEAN, true);
            writeString(pluginMessage, molangVarsJson);
        } else {
            pluginMessage.write(Types.BOOLEAN, false);
        }
        pluginMessage.scheduleSend(BedrockProtocol.class);
    }

    public static void sendAnimateEntity(final UserConnection user, final UUID uuid, final String animationName) {
        final PacketWrapper pluginMessage = PacketWrapper.create(ClientboundPackets26_1.CUSTOM_PAYLOAD, user);
        writeAnimateEntity(pluginMessage, uuid, animationName);
        pluginMessage.scheduleSend(BedrockProtocol.class);
    }

    public static void sendPlayerAnimation(final UserConnection user, final UUID uuid, final String animationName,
                                           final String nextState, final String stopExpression, final int stopExpressionVersion,
                                           final String controller, final float blendOutTime) {
        final PacketWrapper pluginMessage = PacketWrapper.create(ClientboundPackets26_1.CUSTOM_PAYLOAD, user);
        writePlayerAnimation(pluginMessage, uuid, animationName, nextState, stopExpression, stopExpressionVersion, controller, blendOutTime);
        pluginMessage.scheduleSend(BedrockProtocol.class);
    }

    static void writePlayerAnimation(final PacketWrapper pluginMessage, final UUID uuid, final String animationName,
                                     final String nextState, final String stopExpression, final int stopExpressionVersion,
                                     final String controller, final float blendOutTime) {
        final ChannelStorage channels = pluginMessage.user().get(ChannelStorage.class);
        if (channels == null || !channels.hasChannel(PLAYER_ANIMATION_V1_CAPABILITY)) {
            writeAnimateEntity(pluginMessage, uuid, animationName);
            return;
        }
        if (!Float.isFinite(blendOutTime) || blendOutTime < 0F) {
            throw new IllegalArgumentException("Player animation blend out time must be finite and non-negative");
        }
        long payloadSize = Integer.BYTES + 2 * Long.BYTES + 4 * Integer.BYTES + Integer.BYTES + Float.BYTES;
        for (final String value : new String[]{animationName, nextState, stopExpression, controller}) {
            if (value == null) {
                throw new IllegalArgumentException("Player animation strings cannot be null");
            }
            payloadSize += value.getBytes(StandardCharsets.UTF_8).length;
        }
        if (payloadSize > MAX_PAYLOAD_SIZE) {
            throw new IllegalArgumentException("Player animation payload exceeds " + MAX_PAYLOAD_SIZE + " bytes");
        }

        pluginMessage.write(Types.STRING, CHANNEL);
        pluginMessage.write(Types.INT, PayloadType.PLAYER_ANIMATE.ordinal());
        pluginMessage.write(Types.UUID, uuid);
        writeString(pluginMessage, animationName);
        writeString(pluginMessage, nextState);
        writeString(pluginMessage, stopExpression);
        pluginMessage.write(Types.INT, stopExpressionVersion);
        writeString(pluginMessage, controller);
        pluginMessage.write(Types.FLOAT, blendOutTime);
    }

    static void writeAnimateEntity(final PacketWrapper pluginMessage, final UUID uuid, final String animationName) {
        pluginMessage.write(Types.STRING, CHANNEL); // Channel
        pluginMessage.write(Types.INT, PayloadType.ANIMATE.ordinal()); // Type
        pluginMessage.write(Types.UUID, uuid);
        writeString(pluginMessage, animationName);
    }
}
