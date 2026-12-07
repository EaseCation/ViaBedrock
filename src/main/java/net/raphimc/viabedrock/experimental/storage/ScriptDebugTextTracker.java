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

import com.viaversion.viaversion.api.connection.StoredObject;
import com.viaversion.viaversion.api.connection.UserConnection;
import com.viaversion.viaversion.api.minecraft.Quaternion;
import com.viaversion.viaversion.api.minecraft.Vector3d;
import com.viaversion.viaversion.api.minecraft.Vector3f;
import com.viaversion.viaversion.api.minecraft.entities.EntityTypes1_21_11;
import com.viaversion.viaversion.api.minecraft.entitydata.EntityData;
import com.viaversion.viaversion.api.protocol.packet.PacketWrapper;
import com.viaversion.viaversion.api.type.Type;
import com.viaversion.viaversion.api.type.Types;
import com.viaversion.viaversion.api.type.types.version.VersionedTypes;
import com.viaversion.viaversion.protocols.v1_21_11to26_1.packet.ClientboundPackets26_1;
import net.raphimc.viabedrock.ViaBedrock;
import net.raphimc.viabedrock.api.model.entity.Entity;
import net.raphimc.viabedrock.api.util.TextUtil;
import net.raphimc.viabedrock.experimental.util.ProtocolUtil;
import net.raphimc.viabedrock.protocol.BedrockProtocol;
import net.raphimc.viabedrock.protocol.ClientboundBedrockPackets;
import net.raphimc.viabedrock.protocol.data.enums.bedrock.generated.ScriptModuleDebugUtilities_ScriptDebugShapeType;
import net.raphimc.viabedrock.protocol.data.generated.java.EntityDataFields;
import net.raphimc.viabedrock.protocol.model.Position3f;
import net.raphimc.viabedrock.protocol.storage.EntityTracker;
import net.raphimc.viabedrock.protocol.types.BedrockTypes;
import org.joml.Quaternionf;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.logging.Level;

/**
 * Translates the Bedrock Script Debug Drawer ({@code PRIMITIVE_SHAPES} packet) into Java
 * TEXT_DISPLAY entities, for {@code Text} type shapes only.
 * <p>
 * Bedrock servers (e.g. CodeFunCore via SynapseAPI's {@code addShape}/{@code removeShape})
 * draw floating or fixed-orientation text panels using the Script Debug Drawer. Java edition has
 * no equivalent, so without this translation those panels are invisible to Java clients. Each
 * {@code Text} shape becomes a virtual TEXT_DISPLAY entity, mirroring {@link MultilineNametagTracker}.
 * <p>
 * Non-text shapes (Line/Box/Sphere/Circle/Arrow) are parsed (to keep the multi-entry stream
 * aligned) but otherwise dropped.
 */
public class ScriptDebugTextTracker extends StoredObject {

    static final int DEFAULT_BACKGROUND_COLOR = 0x40000000; // semi-transparent black, like vanilla nametags
    static final int FULL_BRIGHT_OVERRIDE = (15 << 4) | (15 << 20); // Brightness.FULL_BRIGHT.pack()
    static final int UNWRAPPED_LINE_WIDTH = 1024;
    static final byte BILLBOARD_FIXED = 0;
    static final byte BILLBOARD_CENTER = 3; // face camera on all axes
    static final byte STYLE_SEE_THROUGH = 0x02; // render through blocks
    static final float DEFAULT_VIEW_RANGE_BLOCKS = 64.0f; // view_range == 1.0 ~= 64 blocks
    static final float TEXT_DISPLAY_PIXEL_TO_BLOCK = 0.025f;
    static final int TEXT_DISPLAY_LINE_HEIGHT_PX = 10; // Font.lineHeight (9) + 1
    private static final Quaternion IDENTITY_ROTATION = new Quaternion(0F, 0F, 0F, 1F);
    private static final String PASSENGER_SOURCE = "script-debug-text";

    private final Map<Long, ShapeInfo> shapes = new HashMap<>();
    private long tickCounter = 0;

    public ScriptDebugTextTracker(final UserConnection user) {
        super(user);
    }

    // ---- Packet handler registration ----

    public static void registerHandlers(final BedrockProtocol protocol) {
        // PRIMITIVE_SHAPES has no upstream Java mapping, so appendClientbound registers a fresh
        // null-mapped handler. We fully consume the Bedrock packet and cancel (no Java passthrough).
        ProtocolUtil.appendClientbound(protocol, ClientboundBedrockPackets.PRIMITIVE_SHAPES, wrapper -> {
            final ScriptDebugTextTracker tracker = wrapper.user().get(ScriptDebugTextTracker.class);
            if (tracker != null) {
                try {
                    tracker.handlePrimitiveShapes(wrapper);
                } catch (final Exception e) {
                    ViaBedrock.getPlatform().getLogger().log(Level.WARNING, "Failed to handle PRIMITIVE_SHAPES packet", e);
                }
            }
            wrapper.cancel();
        });

        // CHANGE_DIMENSION — clear all tracked shapes (Java client clears all entities on dimension change)
        ProtocolUtil.appendClientbound(protocol, ClientboundBedrockPackets.CHANGE_DIMENSION, wrapper -> {
            final ScriptDebugTextTracker tracker = wrapper.user().get(ScriptDebugTextTracker.class);
            if (tracker != null) {
                tracker.clearAll();
            }
        });
    }

    // ---- Packet parsing (Bedrock 1.26.20 PrimitiveShapesPacket wire format) ----

    void handlePrimitiveShapes(final PacketWrapper wrapper) {
        final int count = wrapper.read(BedrockTypes.UNSIGNED_VAR_INT); // entry count
        for (int i = 0; i < count; i++) {
            final long id = wrapper.read(BedrockTypes.UNSIGNED_VAR_LONG); // shape id
            final Byte typeByte = readOptional(wrapper, Types.BYTE); // optional type (ordinal)
            final Position3f location = readOptional(wrapper, BedrockTypes.POSITION_3F);
            final Float scale = readOptional(wrapper, BedrockTypes.FLOAT_LE);
            final Position3f rotation = readOptional(wrapper, BedrockTypes.POSITION_3F); // Euler [Pitch, Yaw, Roll] in degrees
            final Float totalTimeLeft = readOptional(wrapper, BedrockTypes.FLOAT_LE);
            final Float maxRenderDistance = readOptional(wrapper, BedrockTypes.FLOAT_LE);
            readOptional(wrapper, BedrockTypes.INT_LE); // color — text color is driven by § codes in the text
            readOptional(wrapper, BedrockTypes.VAR_INT); // dimension — single dimension per Java connection
            final Long attachedRuntimeId = readOptional(wrapper, BedrockTypes.UNSIGNED_VAR_LONG);
            wrapper.read(BedrockTypes.UNSIGNED_VAR_INT); // payloadType (always written, ignored — we dispatch on type)

            if (typeByte == null) {
                // Absent type = removal.
                remove(id);
                continue;
            }

            final ScriptModuleDebugUtilities_ScriptDebugShapeType type = ScriptModuleDebugUtilities_ScriptDebugShapeType.getByValue(typeByte & 0xFF);
            if (type == null) {
                // Unknown shape type: we cannot know its payload length, so we cannot safely
                // continue parsing the remaining entries. Abort this packet.
                ViaBedrock.getPlatform().getLogger().log(Level.WARNING, "Unknown debug shape type: " + (typeByte & 0xFF) + ", skipping rest of PRIMITIVE_SHAPES packet");
                return;
            }

            // Read the type-specific payload (must always be consumed to keep the stream aligned).
            String text = null;
            boolean textRotation = false;
            Integer backgroundColor = null;
            boolean depthTest = false;
            switch (type) {
                case Text -> {
                    text = wrapper.read(BedrockTypes.STRING); // text (not optional)
                    textRotation = wrapper.read(Types.BOOLEAN);
                    backgroundColor = readOptional(wrapper, BedrockTypes.INT_LE);
                    depthTest = wrapper.read(Types.BOOLEAN);
                    wrapper.read(Types.BOOLEAN); // showBackface
                    wrapper.read(Types.BOOLEAN); // showTextBackface
                }
                case Arrow -> {
                    readOptional(wrapper, BedrockTypes.POSITION_3F); // lineEndLocation
                    readOptional(wrapper, BedrockTypes.FLOAT_LE); // arrowHeadLength
                    readOptional(wrapper, BedrockTypes.FLOAT_LE); // arrowHeadRadius
                    readOptional(wrapper, Types.BYTE); // numSegments
                }
                case Box -> wrapper.read(BedrockTypes.POSITION_3F); // boxBound
                case Line -> wrapper.read(BedrockTypes.POSITION_3F); // lineEndLocation
                case Sphere, Circle -> wrapper.read(Types.BYTE); // numSegments
            }

            if (type == ScriptModuleDebugUtilities_ScriptDebugShapeType.Text) {
                upsertText(id, location, scale, rotation, totalTimeLeft, maxRenderDistance, attachedRuntimeId,
                        text != null ? text : "", textRotation, backgroundColor, depthTest);
            } else {
                // Non-text shape: not rendered. If this id previously held a text display, remove it.
                if (shapes.containsKey(id)) {
                    remove(id);
                }
            }
        }
    }

    private static <T> T readOptional(final PacketWrapper wrapper, final Type<T> type) {
        return wrapper.read(Types.BOOLEAN) ? wrapper.read(type) : null;
    }

    // ---- Shape lifecycle ----

    private void upsertText(final long id, final Position3f location, final Float scale, final Position3f rotation,
                            final Float totalTimeLeft, final Float maxRenderDistance, final Long attachedRuntimeId,
                            final String text, final boolean textRotation, final Integer backgroundColor, final boolean depthTest) {
        final ShapeInfo existing = shapes.get(id);
        if (TextUtil.stripFormatting(text).isEmpty() && !text.contains("\n")) {
            if (existing != null) {
                remove(id);
            }
            return;
        }
        final Long expiryTick = computeExpiryTick(totalTimeLeft);
        if (existing != null) {
            if (existing.matches(text, scale, location, rotation, maxRenderDistance, attachedRuntimeId, textRotation, backgroundColor, depthTest)) {
                existing.expiryTick = expiryTick;
                return; // unchanged re-send — nothing to do
            }
            if (Objects.equals(existing.attachedRuntimeId, attachedRuntimeId)
                    && (existing.attachedHostJavaId != -1 || Objects.equals(existing.location, location))) {
                // In-place metadata update avoids destroying/respawning entities every second (e.g. countdown timers).
                existing.updateInPlace(text, scale, location, rotation, maxRenderDistance, textRotation, backgroundColor, depthTest, expiryTick);
                sendEntityData(existing, existing.attachedHostJavaId != -1);
                return;
            }
            remove(id);
        }
        create(id, location, scale, rotation, expiryTick, maxRenderDistance, attachedRuntimeId, text, textRotation, backgroundColor, depthTest);
    }

    private void create(final long id, final Position3f location, final Float scale, final Position3f rotation,
                        final Long expiryTick, final Float maxRenderDistance, final Long attachedRuntimeId,
                        final String text, final boolean textRotation, final Integer backgroundColor, final boolean depthTest) {
        final EntityTracker entityTracker = this.user().get(EntityTracker.class);
        if (entityTracker == null) return;

        final int javaId = entityTracker.getNextJavaEntityId();
        final UUID uuid = UUID.randomUUID();
        final ShapeInfo info = new ShapeInfo(javaId, uuid, text, scale, location, rotation, maxRenderDistance,
                attachedRuntimeId, textRotation, backgroundColor, depthTest, expiryTick);

        // Resolve attachment: if attached to a (known) entity, ride it via SET_PASSENGERS so the
        // client keeps it in sync; otherwise spawn at the shape's absolute world location.
        double spawnX = location != null ? location.x() : 0;
        double spawnY = location != null ? location.y() : 0;
        double spawnZ = location != null ? location.z() : 0;
        int hostJavaId = -1;
        if (attachedRuntimeId != null) {
            final Entity host = entityTracker.getEntityByRid(attachedRuntimeId);
            if (host != null) {
                hostJavaId = host.javaId();
                final Position3f hostPos = host.position();
                if (hostPos != null) {
                    spawnX = hostPos.x();
                    spawnY = hostPos.y();
                    spawnZ = hostPos.z();
                }
            }
        }
        info.attachedHostJavaId = hostJavaId;
        shapes.put(id, info);

        final PacketWrapper addEntity = PacketWrapper.create(ClientboundPackets26_1.ADD_ENTITY, this.user());
        addEntity.write(Types.VAR_INT, javaId); // entity id
        addEntity.write(Types.UUID, uuid); // uuid
        addEntity.write(Types.VAR_INT, EntityTypes1_21_11.TEXT_DISPLAY.getId()); // type id
        addEntity.write(Types.DOUBLE, spawnX); // x
        addEntity.write(Types.DOUBLE, spawnY); // y
        addEntity.write(Types.DOUBLE, spawnZ); // z
        addEntity.write(Types.MOVEMENT_VECTOR, Vector3d.ZERO); // velocity
        addEntity.write(Types.BYTE, (byte) 0); // pitch
        addEntity.write(Types.BYTE, (byte) 0); // yaw
        addEntity.write(Types.BYTE, (byte) 0); // head yaw
        addEntity.write(Types.VAR_INT, 0); // data
        addEntity.send(BedrockProtocol.class);

        sendEntityData(info, hostJavaId != -1);

        if (hostJavaId != -1) {
            refreshHostPassengers(hostJavaId);
        }
    }

    private void sendEntityData(final ShapeInfo info, final boolean attached) {
        final List<EntityData> data = new ArrayList<>();
        final float effectiveScale = effectiveScale(info.scale);

        // TEXT — content (TextUtil restores § color codes and \n line breaks into a component)
        data.add(new EntityData(textDisplayIndex(EntityDataFields.TEXT), VersionedTypes.V26_1.entityDataTypes().componentType, TextUtil.stringToNbt(info.text)));

        // LINE_WIDTH — avoid unintended Java 200px wrapping on pre-formatted multiline boards.
        data.add(new EntityData(textDisplayIndex(EntityDataFields.LINE_WIDTH), VersionedTypes.V26_1.entityDataTypes().varIntType, UNWRAPPED_LINE_WIDTH));

        // BILLBOARD — Bedrock text faces the camera unless useRotation is set.
        data.add(new EntityData(textDisplayIndex(EntityDataFields.BILLBOARD_RENDER_CONSTRAINTS), VersionedTypes.V26_1.entityDataTypes().byteType, info.textRotation ? BILLBOARD_FIXED : BILLBOARD_CENTER));

        // BRIGHTNESS_OVERRIDE — Bedrock debug drawer text is always full-bright regardless of block light.
        data.add(new EntityData(textDisplayIndex(EntityDataFields.BRIGHTNESS_OVERRIDE), VersionedTypes.V26_1.entityDataTypes().varIntType, FULL_BRIGHT_OVERRIDE));

        // BACKGROUND_COLOR — explicit override (including 0x00000000 for fully transparent) or default.
        data.add(new EntityData(textDisplayIndex(EntityDataFields.BACKGROUND_COLOR), VersionedTypes.V26_1.entityDataTypes().varIntType, info.backgroundColor != null ? info.backgroundColor : DEFAULT_BACKGROUND_COLOR));

        // TEXT_OPACITY — fully opaque.
        data.add(new EntityData(textDisplayIndex(EntityDataFields.TEXT_OPACITY), VersionedTypes.V26_1.entityDataTypes().byteType, (byte) -1));

        // VIEW_RANGE — Bedrock maximumRenderDistance is in blocks; Java view_range is a multiplier of ~64 blocks.
        final float viewRange = info.maxRenderDistance != null && info.maxRenderDistance > 0 ? info.maxRenderDistance / DEFAULT_VIEW_RANGE_BLOCKS : 1.0f;
        data.add(new EntityData(textDisplayIndex(EntityDataFields.VIEW_RANGE), VersionedTypes.V26_1.entityDataTypes().floatType, viewRange));

        // STYLE_FLAGS — see_through when the shape always renders (depthTest == false).
        // Do not set FLAG_USE_DEFAULT_BACKGROUND (0x04) so transparent BACKGROUND_COLOR == 0 takes effect.
        data.add(new EntityData(textDisplayIndex(EntityDataFields.STYLE_FLAGS), VersionedTypes.V26_1.entityDataTypes().byteType, info.depthTest ? (byte) 0 : STYLE_SEE_THROUGH));

        // SCALE — always emitted so in-place updates can reset scale back to 1.0.
        data.add(new EntityData(textDisplayIndex(EntityDataFields.SCALE), VersionedTypes.V26_1.entityDataTypes().vector3FType, new Vector3f(effectiveScale, effectiveScale, effectiveScale)));

        // LEFT_ROTATION — apply full floating-point Euler orientation when fixed; identity when billboarding.
        final Quaternionf leftRotationJoml = info.textRotation ? toJavaTextQuaternion(info.rotation) : new Quaternionf();
        final Quaternion leftRotation = info.textRotation
                ? new Quaternion(leftRotationJoml.x, leftRotationJoml.y, leftRotationJoml.z, leftRotationJoml.w)
                : IDENTITY_ROTATION;
        data.add(new EntityData(textDisplayIndex(EntityDataFields.LEFT_ROTATION), VersionedTypes.V26_1.entityDataTypes().quaternionType, leftRotation));

        // TRANSLATION — compensate Java TEXT_DISPLAY's bottom-edge anchor to Bedrock's center anchor.
        final Vector3f translation = computeTranslation(info.text, effectiveScale, info.location, info.textRotation, leftRotationJoml, attached);
        data.add(new EntityData(textDisplayIndex(EntityDataFields.TRANSLATION), VersionedTypes.V26_1.entityDataTypes().vector3FType, translation));

        final PacketWrapper setEntityData = PacketWrapper.create(ClientboundPackets26_1.SET_ENTITY_DATA, this.user());
        setEntityData.write(Types.VAR_INT, info.javaId);
        setEntityData.write(VersionedTypes.V26_1.entityDataList, data);
        setEntityData.send(BedrockProtocol.class);
    }

    /**
     * Converts Bedrock Shape Euler rotation {@code [Pitch, Yaw, Roll]} (degrees) into the Java
     * {@code TEXT_DISPLAY} {@code LEFT_ROTATION} quaternion.
     * <p>
     * In Java's {@code DisplayRenderer}, an unrotated {@code TEXT_DISPLAY} has its readable front
     * face normal pointing along {@code +Z} and left-to-right text along {@code +X}, and
     * {@code BILLBOARD_FIXED} applies {@code rotationYXZ(-toRadians(yaw), +toRadians(pitch), 0)}.
     * Thus {@code yaw = 0} faces {@code +Z}, {@code yaw = 180} faces {@code -Z}, and for any yaw
     * the front normal is {@code (-sin(yaw), 0, cos(yaw))}, matching Bedrock entity/plaque yaw.
     */
    static Quaternionf toJavaTextQuaternion(final Position3f rotation) {
        if (rotation == null) {
            return new Quaternionf();
        }
        final float pitchRad = (float) Math.toRadians(rotation.x());
        final float yawRad = (float) Math.toRadians(rotation.y());
        final float rollRad = (float) Math.toRadians(rotation.z());
        return new Quaternionf().rotationYXZ(-yawRad, pitchRad, rollRad);
    }

    static float verticalCenterOffset(final String text, final float scale) {
        final int lines = countLines(text);
        final float totalHeightBlocks = (lines * TEXT_DISPLAY_LINE_HEIGHT_PX - 1) * TEXT_DISPLAY_PIXEL_TO_BLOCK * scale;
        return -0.5f * totalHeightBlocks;
    }

    static int countLines(final String text) {
        if (text == null || text.isEmpty()) {
            return 1;
        }
        int lines = 1;
        for (int i = 0; i < text.length(); i++) {
            if (text.charAt(i) == '\n') {
                lines++;
            }
        }
        return lines;
    }

    private static float effectiveScale(final Float scale) {
        return scale != null && scale > 0F && Float.isFinite(scale) ? scale : 1.0F;
    }

    private static Vector3f computeTranslation(final String text, final float effectiveScale,
                                               final Position3f location, final boolean textRotation,
                                               final Quaternionf leftRotationJoml, final boolean attached) {
        final float centerY = verticalCenterOffset(text, effectiveScale);
        final org.joml.Vector3f centerOffset = new org.joml.Vector3f(0F, centerY, 0F);
        if (textRotation) {
            // Transformation order is T(translation) * R(leftRotation) * S(scale), so rotate the
            // local vertical centering shift into entity space for tilted/rolled fixed plaques.
            leftRotationJoml.transform(centerOffset);
        }
        if (attached && location != null) {
            return new Vector3f(location.x() + centerOffset.x, location.y() + centerOffset.y, location.z() + centerOffset.z);
        }
        return new Vector3f(centerOffset.x, centerOffset.y, centerOffset.z);
    }

    private Long computeExpiryTick(final Float totalTimeLeft) {
        if (totalTimeLeft != null && totalTimeLeft > 0 && totalTimeLeft < Float.MAX_VALUE) {
            return tickCounter + Math.round(totalTimeLeft * 20.0);
        }
        return null;
    }

    private void remove(final long id) {
        final ShapeInfo info = shapes.remove(id);
        if (info == null) return;
        if (info.attachedHostJavaId != -1) {
            refreshHostPassengers(info.attachedHostJavaId);
        }
        final PacketWrapper removeEntities = PacketWrapper.create(ClientboundPackets26_1.REMOVE_ENTITIES, this.user());
        removeEntities.write(Types.VAR_INT_ARRAY_PRIMITIVE, new int[]{info.javaId});
        removeEntities.send(BedrockProtocol.class);
    }

    public void clearAll() {
        // Java client clears all entities on dimension change, so just drop tracking state.
        shapes.clear();
        final JavaPassengerTracker passengerTracker = this.user().get(JavaPassengerTracker.class);
        if (passengerTracker != null) {
            passengerTracker.clearSource(PASSENGER_SOURCE);
        }
    }

    // ---- Tick (finite lifespan expiry) ----

    public void tick() {
        tickCounter++;
        if (shapes.isEmpty()) return;
        List<Long> expired = null;
        for (final Map.Entry<Long, ShapeInfo> entry : shapes.entrySet()) {
            final Long expiryTick = entry.getValue().expiryTick;
            if (expiryTick != null && tickCounter >= expiryTick) {
                if (expired == null) expired = new ArrayList<>();
                expired.add(entry.getKey());
            }
        }
        if (expired != null) {
            for (final Long id : expired) {
                remove(id);
            }
        }
    }

    // ---- Helpers ----

    private void refreshHostPassengers(final int vehicleJavaId) {
        final int[] passengerJavaIds = shapes.values().stream()
                .filter(shape -> shape.attachedHostJavaId == vehicleJavaId)
                .mapToInt(shape -> shape.javaId)
                .toArray();
        final JavaPassengerTracker passengerTracker = this.user().get(JavaPassengerTracker.class);
        if (passengerTracker != null) {
            passengerTracker.setVirtualPassengers(PASSENGER_SOURCE, vehicleJavaId, passengerJavaIds);
        }
    }

    private static int textDisplayIndex(final String fieldName) {
        final int index = BedrockProtocol.MAPPINGS.getJavaEntityDataFields()
                .get(EntityTypes1_21_11.TEXT_DISPLAY).indexOf(fieldName);
        if (index == -1) {
            throw new IllegalStateException("Unknown TEXT_DISPLAY entity data field: " + fieldName);
        }
        return index;
    }

    // ---- Inner classes ----

    private static final class ShapeInfo {
        final int javaId;
        final UUID uuid;
        final Long attachedRuntimeId;
        String text;
        Float scale;
        Position3f location;
        Position3f rotation;
        Float maxRenderDistance;
        boolean textRotation;
        Integer backgroundColor;
        boolean depthTest;
        int attachedHostJavaId = -1;
        Long expiryTick; // null = infinite

        ShapeInfo(final int javaId, final UUID uuid, final String text, final Float scale, final Position3f location,
                  final Position3f rotation, final Float maxRenderDistance, final Long attachedRuntimeId,
                  final boolean textRotation, final Integer backgroundColor, final boolean depthTest, final Long expiryTick) {
            this.javaId = javaId;
            this.uuid = uuid;
            this.text = text;
            this.scale = scale;
            this.location = location;
            this.rotation = rotation;
            this.maxRenderDistance = maxRenderDistance;
            this.attachedRuntimeId = attachedRuntimeId;
            this.textRotation = textRotation;
            this.backgroundColor = backgroundColor;
            this.depthTest = depthTest;
            this.expiryTick = expiryTick;
        }

        boolean matches(final String text, final Float scale, final Position3f location, final Position3f rotation,
                        final Float maxRenderDistance, final Long attachedRuntimeId, final boolean textRotation,
                        final Integer backgroundColor, final boolean depthTest) {
            return Objects.equals(this.text, text)
                    && Objects.equals(this.scale, scale)
                    && Objects.equals(this.location, location)
                    && Objects.equals(this.rotation, rotation)
                    && Objects.equals(this.maxRenderDistance, maxRenderDistance)
                    && Objects.equals(this.attachedRuntimeId, attachedRuntimeId)
                    && this.textRotation == textRotation
                    && Objects.equals(this.backgroundColor, backgroundColor)
                    && this.depthTest == depthTest;
        }

        void updateInPlace(final String text, final Float scale, final Position3f location, final Position3f rotation,
                           final Float maxRenderDistance, final boolean textRotation, final Integer backgroundColor,
                           final boolean depthTest, final Long expiryTick) {
            this.text = text;
            this.scale = scale;
            this.location = location;
            this.rotation = rotation;
            this.maxRenderDistance = maxRenderDistance;
            this.textRotation = textRotation;
            this.backgroundColor = backgroundColor;
            this.depthTest = depthTest;
            this.expiryTick = expiryTick;
        }
    }

}
