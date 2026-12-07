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
import com.viaversion.viaversion.api.minecraft.entities.EntityTypes1_21_11;
import com.viaversion.viaversion.api.minecraft.entitydata.EntityData;
import com.viaversion.viaversion.libs.fastutil.ints.Int2ObjectMap;
import com.viaversion.viaversion.libs.fastutil.ints.Int2ObjectOpenHashMap;
import com.viaversion.viaversion.libs.fastutil.ints.IntArrayList;
import com.viaversion.viaversion.libs.fastutil.longs.Long2ObjectMap;
import com.viaversion.viaversion.libs.fastutil.longs.Long2ObjectOpenHashMap;
import com.viaversion.viaversion.libs.fastutil.longs.LongArrayList;
import com.viaversion.viaversion.libs.fastutil.longs.LongList;
import net.raphimc.viabedrock.api.modinterface.ViaBedrockUtilityInterface;
import net.raphimc.viabedrock.api.model.entity.ClientPlayerEntity;
import net.raphimc.viabedrock.api.model.entity.Entity;
import net.raphimc.viabedrock.api.model.entity.PlayerEntity;
import net.raphimc.viabedrock.experimental.model.PlayerAuthInputContext;
import net.raphimc.viabedrock.experimental.riding.RidingAnchorHelper;
import net.raphimc.viabedrock.protocol.data.enums.bedrock.generated.ActorDataIDs;
import net.raphimc.viabedrock.protocol.data.enums.bedrock.generated.PlayerAuthInputPacket_InputData;
import net.raphimc.viabedrock.protocol.data.enums.java.InputFlag;
import net.raphimc.viabedrock.protocol.data.enums.java.Relative;
import net.raphimc.viabedrock.protocol.model.EntityLink;
import net.raphimc.viabedrock.protocol.model.Position3f;
import net.raphimc.viabedrock.protocol.storage.EntityTracker;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.EnumSet;
import java.util.Set;
import java.util.UUID;

public class RidingTracker extends StoredObject {

    private static final byte LINK_REMOVE = 0;
    private static final byte LINK_RIDE = 1;
    private static final byte LINK_PASSENGER = 2;
    private static final ActorDataIDs SEAT_OFFSET_DATA = ActorDataIDs.RESERVED_056; // Synapse SEAT_OFFSET = 56
    private static final float JAVA_PLAYER_VEHICLE_ATTACHMENT_Y = 0.6F; // PlayerEntity.VEHICLE_ATTACHMENT_POS
    private static final int PENDING_DISMOUNT_TICKS = 10;
    private static final float DIRECT_HEAD_MAX_HORIZONTAL_OFFSET = 0.1F;
    private static final float DIRECT_HEAD_MIN_Y_OFFSET = 0.2F;
    private static final float DIRECT_HEAD_MAX_Y_OFFSET = 0.8F;
    private static final int[] EMPTY_PASSENGERS = new int[0];

    private final Long2ObjectMap<LongList> vehiclePassengers = new Long2ObjectOpenHashMap<>();
    private final Long2ObjectMap<AnchorState> anchorsByPassenger = new Long2ObjectOpenHashMap<>();
    private final Long2ObjectMap<CustomSeatOffsetState> sentCustomSeatOffsets = new Long2ObjectOpenHashMap<>();
    private final Int2ObjectMap<int[]> sentDirectPassengers = new Int2ObjectOpenHashMap<>();
    private final Long2ObjectMap<Position3f> seatOffsets = new Long2ObjectOpenHashMap<>();
    private Long localVehicleUniqueId;
    private boolean ridingShiftDown;
    private Set<InputFlag> lastInputFlags = EnumSet.noneOf(InputFlag.class);
    private Long pendingDismountVehicleUniqueId;
    private int pendingDismountTicks;
    private Position3f serverPlayerPosition;

    public RidingTracker(final UserConnection user) {
        super(user);
    }

    /** 已生成挂点或由 VBU 自定义偏移挂载的乘客由挂载关系决定位置，不能再接受独立的世界坐标更新。 */
    public boolean isAnchoredPassenger(final long uniqueId) {
        final AnchorState anchor = this.anchorsByPassenger.get(uniqueId);
        return (anchor != null && anchor.spawned) || this.sentCustomSeatOffsets.containsKey(uniqueId);
    }

    public boolean hasPassengers(final long vehicleUniqueId) {
        final LongList passengers = this.vehiclePassengers.get(vehicleUniqueId);
        return passengers != null && !passengers.isEmpty();
    }

    public Entity localVehicle() {
        if (this.localVehicleUniqueId == null) {
            return null;
        }

        final EntityTracker entityTracker = this.user().get(EntityTracker.class);
        if (entityTracker == null) {
            return null;
        }

        final Entity vehicle = entityTracker.getEntityByUid(this.localVehicleUniqueId);
        if (vehicle == null) {
            this.clearLocalRiding();
        }
        return vehicle;
    }

    public boolean updateRidingShift(final boolean shiftDown) {
        final boolean pressed = shiftDown && !this.ridingShiftDown;
        this.ridingShiftDown = shiftDown;
        return pressed;
    }

    public boolean isLocalRiding() {
        return this.localVehicle() != null;
    }

    public void setLastInputFlags(final Set<InputFlag> inputFlags) {
        this.lastInputFlags = inputFlags.isEmpty() ? EnumSet.noneOf(InputFlag.class) : EnumSet.copyOf(inputFlags);
    }

    public void handleMoveVehicle(final double x, final double y, final double z, final float yaw, final float pitch, final boolean onGround) {
        final Entity vehicle = this.localVehicle();
        final ClientPlayerEntity clientPlayer = this.user().get(EntityTracker.class).getClientPlayer();
        if (vehicle == null || this.localRidingMode(vehicle, clientPlayer) != LocalRidingMode.BOAT_PREDICTED || this.serverPlayerPosition != null) {
            return;
        }

        vehicle.setPosition(new Position3f((float) x, (float) y, (float) z));
        vehicle.setRotation(new Position3f(pitch, yaw, yaw));
        vehicle.setOnGround(onGround);
    }

    public void onPlayerPositionCorrection(final Position3f position) {
        if (this.localVehicleUniqueId != null) {
            this.serverPlayerPosition = position;
        }
    }

    public void reset() {
        this.clearLocalRiding();
        this.vehiclePassengers.clear();
        this.anchorsByPassenger.clear();
        this.sentCustomSeatOffsets.clear();
        this.sentDirectPassengers.clear();
        this.seatOffsets.clear();
        final JavaPassengerTracker passengerTracker = this.user().get(JavaPassengerTracker.class);
        if (passengerTracker != null) {
            passengerTracker.reset();
        }
    }

    public void requestLocalDismount(final Entity vehicle) {
        if (this.localVehicleUniqueId == null || vehicle.uniqueId() != this.localVehicleUniqueId) {
            return;
        }

        this.pendingDismountVehicleUniqueId = vehicle.uniqueId();
        this.pendingDismountTicks = PENDING_DISMOUNT_TICKS;
    }

    public void applyAuthInput(final ClientPlayerEntity clientPlayer, final PlayerAuthInputContext context) {
        final Entity vehicle = this.localVehicle();
        if (vehicle == null) {
            return;
        }

        final LocalRidingMode mode = this.localRidingMode(vehicle, clientPlayer);
        this.removeRidingInputData(clientPlayer);

        if (this.serverPlayerPosition != null) {
            context.setPosition(this.serverPlayerPosition);
            context.setDelta(Position3f.ZERO);
            return;
        }

        if (this.isPendingDismount(vehicle)) {
            context.setPosition(this.dismountPosition(vehicle, clientPlayer));
            context.setDelta(Position3f.ZERO);
            this.tickPendingDismount();
            return;
        }

        context.setPosition(this.authInputPosition(vehicle, clientPlayer, mode));
        context.setDelta(Position3f.ZERO);

        switch (mode) {
            case BOAT_PREDICTED -> {
                this.addMovementInputData(clientPlayer);
                this.addBoatPaddleInputData(clientPlayer);

                clientPlayer.addAuthInputData(PlayerAuthInputPacket_InputData.IsInClientPredictedVehicle);
                context.setPredictedVehicle(vehicle.uniqueId(), vehicle.rotation().x(), vehicle.rotation().y());
            }
            case VIRTUAL_INPUT_ONLY -> this.addMovementInputData(clientPlayer);
        }
    }

    public void handleLink(final EntityLink link) {
        final long vehicleUniqueId = link.fromEntityUniqueId();
        final long passengerUniqueId = link.toEntityUniqueId();
        final byte type = link.type();

        if (type == LINK_REMOVE) {
            final boolean localDismount = this.isLocalPassenger(vehicleUniqueId, passengerUniqueId);
            final Entity vehicle = localDismount ? this.localVehicle() : null;
            this.removePassenger(vehicleUniqueId, passengerUniqueId);
            if (vehicle != null) {
                this.finishLocalDismount(vehicle);
            }
            return;
        }

        if (type != LINK_RIDE && type != LINK_PASSENGER) {
            return;
        }

        this.removePassengerFromOtherVehicles(passengerUniqueId, vehicleUniqueId);
        final LongList passengers = this.vehiclePassengers.computeIfAbsent(vehicleUniqueId, k -> new LongArrayList());
        passengers.rem(passengerUniqueId);
        passengers.add(passengerUniqueId);
        this.updateLocalVehicle(passengerUniqueId, vehicleUniqueId);
        this.refreshVehicle(vehicleUniqueId);
    }

    public void onEntityAdded(final Entity entity) {
        this.updateSeatOffset(entity);
    }

    public void onEntityDataChanged(final Entity entity) {
        this.updateSeatOffset(entity);
        this.refreshVehicle(entity.uniqueId());
        for (final Long2ObjectMap.Entry<LongList> entry : this.vehiclePassengers.long2ObjectEntrySet()) {
            if (contains(entry.getValue(), entity.uniqueId())) {
                this.refreshVehicle(entry.getLongKey());
            }
        }
        final AnchorState anchor = this.anchorsByPassenger.get(entity.uniqueId());
        if (anchor != null) {
            this.refreshVehicle(anchor.vehicleUniqueId);
        }
    }

    public void onEntityMoved(final Entity entity) {
        if (this.localVehicleUniqueId != null && this.localVehicleUniqueId == entity.uniqueId()) {
            // A server vehicle update establishes the current ride position after a correction.
            this.serverPlayerPosition = null;
        }
        if (!this.hasPassengers(entity.uniqueId())) {
            return;
        }
        this.refreshVehicle(entity.uniqueId());
    }

    public void onEntityRemoved(final Entity entity) {
        final boolean localVehicleRemoved = this.localVehicleUniqueId != null && this.localVehicleUniqueId == entity.uniqueId();
        final JavaPassengerTracker passengerTracker = this.user().get(JavaPassengerTracker.class);
        final LongList passengers = this.vehiclePassengers.remove(entity.uniqueId());
        if (passengers != null) {
            for (int i = 0; i < passengers.size(); i++) {
                final long passengerUniqueId = passengers.getLong(i);
                this.removeAnchor(passengerUniqueId);
                this.clearCustomSeatOffset(passengerUniqueId);
            }
            this.sentDirectPassengers.remove(entity.javaId());
            if (passengerTracker != null) {
                passengerTracker.clearVehicle(entity.javaId());
            }
        }

        this.removeAnchor(entity.uniqueId());
        this.clearCustomSeatOffset(entity.uniqueId());
        this.seatOffsets.remove(entity.uniqueId());

        final LongList changedVehicles = new LongArrayList();
        for (final Long2ObjectMap.Entry<LongList> entry : this.vehiclePassengers.long2ObjectEntrySet()) {
            if (entry.getValue().rem(entity.uniqueId())) {
                changedVehicles.add(entry.getLongKey());
            }
        }
        for (final long vehicleUniqueId : changedVehicles) {
            final LongList vehiclePassengers = this.vehiclePassengers.get(vehicleUniqueId);
            if (vehiclePassengers != null && vehiclePassengers.isEmpty()) {
                this.vehiclePassengers.remove(vehicleUniqueId);
            }
            this.refreshVehicle(vehicleUniqueId);
        }

        if (localVehicleRemoved) {
            this.finishLocalDismount(entity);
        }
    }

    private void removePassenger(final long vehicleUniqueId, final long passengerUniqueId) {
        final LongList passengers = this.vehiclePassengers.get(vehicleUniqueId);
        if (passengers != null) {
            passengers.rem(passengerUniqueId);
            if (passengers.isEmpty()) {
                this.vehiclePassengers.remove(vehicleUniqueId);
            }
        }
        this.removeAnchor(passengerUniqueId);
        this.clearCustomSeatOffset(passengerUniqueId);
        this.refreshVehicle(vehicleUniqueId);
    }

    private void refreshVehicle(final long vehicleUniqueId) {
        final JavaPassengerTracker passengerTracker = this.user().get(JavaPassengerTracker.class);
        final EntityTracker entityTracker = this.user().get(EntityTracker.class);
        if (passengerTracker == null || entityTracker == null) {
            return;
        }

        final Entity vehicle = entityTracker.getEntityByUid(vehicleUniqueId);
        if (vehicle == null) {
            return;
        }

        final LongList passengerUids = this.vehiclePassengers.get(vehicleUniqueId);
        if (passengerUids == null || passengerUids.isEmpty()) {
            this.sendDirectPassengersIfChanged(passengerTracker, vehicle.javaId(), EMPTY_PASSENGERS);
            return;
        }

        final boolean usesVanillaRiding = usesVanillaRiding(vehicle.javaType());
        final boolean usesCustomSeatOffset = !usesVanillaRiding
                && ViaBedrockUtilityInterface.supportsCustomSeatOffset(this.user());
        final IntArrayList directPassengerJavaIds = new IntArrayList(passengerUids.size());
        final List<Entity> directFallbackPassengers = new ArrayList<>();
        final List<Entity> anchoredPassengers = new ArrayList<>();

        for (int i = 0; i < passengerUids.size(); i++) {
            final long passengerUniqueId = passengerUids.getLong(i);
            final Entity passenger = entityTracker.getEntityByUid(passengerUniqueId);
            if (passenger == null) {
                continue;
            }
            if (usesVanillaRiding) {
                this.removeAnchor(passengerUniqueId);
                this.clearCustomSeatOffset(passengerUniqueId);
                directPassengerJavaIds.add(passenger.javaId());
            } else if (usesCustomSeatOffset) {
                this.removeAnchor(passengerUniqueId);
                // Send CUSTOM_SEAT_OFFSET before SET_PASSENGERS so startRiding positions the passenger immediately.
                this.syncCustomSeatOffset(vehicle, passenger);
                directPassengerJavaIds.add(passenger.javaId());
            } else if (this.canRideDirectly(vehicle, passenger)) {
                this.removeAnchor(passengerUniqueId);
                this.clearCustomSeatOffset(passengerUniqueId);
                directPassengerJavaIds.add(passenger.javaId());
                directFallbackPassengers.add(passenger);
            } else {
                this.clearCustomSeatOffset(passengerUniqueId);
                anchoredPassengers.add(passenger);
            }
        }

        this.sendDirectPassengersIfChanged(passengerTracker, vehicle.javaId(), directPassengerJavaIds.toIntArray());
        if (usesVanillaRiding) {
            return;
        }

        for (final Entity passenger : directFallbackPassengers) {
            this.updateLockedPassengerRotation(vehicle, passenger);
        }
        for (final Entity passenger : anchoredPassengers) {
            this.ensureAnchor(vehicle, passenger);
        }
    }

    private void sendDirectPassengersIfChanged(final JavaPassengerTracker passengerTracker, final int vehicleJavaId,
                                               final int[] directPassengerJavaIds) {
        final int[] previous = this.sentDirectPassengers.get(vehicleJavaId);
        if (directPassengerJavaIds.length == 0) {
            if (previous == null) {
                return;
            }
            this.sentDirectPassengers.remove(vehicleJavaId);
            passengerTracker.setBedrockPassengers(vehicleJavaId);
            return;
        }
        if (previous != null && Arrays.equals(previous, directPassengerJavaIds)) {
            return;
        }
        this.sentDirectPassengers.put(vehicleJavaId, directPassengerJavaIds.clone());
        passengerTracker.setBedrockPassengers(vehicleJavaId, directPassengerJavaIds);
    }

    private void syncCustomSeatOffset(final Entity vehicle, final Entity passenger) {
        final Position3f rawOffset = this.rawSeatOffset(passenger);
        final float carrierEyeY = vehicle instanceof PlayerEntity ? vehicle.eyeOffset() : 0F;
        final float passengerEyeY = passenger instanceof PlayerEntity ? passenger.eyeOffset() : 0F;
        final float offsetX = rawOffset.x();
        final float offsetY = rawOffset.y() + carrierEyeY - passengerEyeY;
        final float offsetZ = rawOffset.z();
        final boolean lockRotation = this.isLockedPassengerRotation(passenger);
        final float rotationOffsetDegrees = lockRotation ? this.seatRotationOffsetDegrees(passenger) : 0F;
        final CustomSeatOffsetState desired = new CustomSeatOffsetState(
                passenger.javaUuid(), offsetX, offsetY, offsetZ, lockRotation, rotationOffsetDegrees);
        final CustomSeatOffsetState previous = this.sentCustomSeatOffsets.get(passenger.uniqueId());
        if (desired.equals(previous)) {
            return;
        }
        this.sentCustomSeatOffsets.put(passenger.uniqueId(), desired);
        ViaBedrockUtilityInterface.sendCustomSeatOffset(
                this.user(), passenger.javaUuid(), offsetX, offsetY, offsetZ, lockRotation, rotationOffsetDegrees);
    }

    private void clearCustomSeatOffset(final long passengerUniqueId) {
        final CustomSeatOffsetState previous = this.sentCustomSeatOffsets.remove(passengerUniqueId);
        if (previous != null) {
            ViaBedrockUtilityInterface.clearCustomSeatOffset(this.user(), previous.passengerUuid());
        }
    }

    private void ensureAnchor(final Entity vehicle, final Entity passenger) {
        final EntityTracker entityTracker = this.user().get(EntityTracker.class);
        final JavaPassengerTracker passengerTracker = this.user().get(JavaPassengerTracker.class);
        if (entityTracker == null || passengerTracker == null) {
            return;
        }

        AnchorState anchor = this.anchorsByPassenger.get(passenger.uniqueId());
        if (anchor == null) {
            anchor = new AnchorState(
                    entityTracker.getNextJavaEntityId(),
                    UUID.nameUUIDFromBytes(("viabedrock:riding-anchor:" + passenger.uniqueId()).getBytes(StandardCharsets.UTF_8)),
                    vehicle.uniqueId());
            this.anchorsByPassenger.put(passenger.uniqueId(), anchor);
        }
        anchor.vehicleUniqueId = vehicle.uniqueId();

        final Position3f rawOffset = this.rawSeatOffset(passenger);
        final float anchorYOffset = this.passengerAnchorYOffset(passenger);
        // Seat metadata is relative to the Bedrock network origin, including the carrier base offset.
        final Position3f vehiclePosition = vehicle.position();
        final Position3f position = vehiclePosition.add(this.seatOffset(vehicle, passenger, rawOffset, anchorYOffset));
        if (!anchor.spawned) {
            RidingAnchorHelper.spawn(this.user(), anchor.javaId, anchor.uuid, position);
            anchor.spawned = true;
        }
        if (anchor.attachedPassengerJavaId != passenger.javaId()) {
            anchor.attachedPassengerJavaId = passenger.javaId();
            passengerTracker.setBedrockPassengers(anchor.javaId, passenger.javaId());
        }
        // Force the client to recalculate the passenger position after the relation and zero-height anchor data arrive.
        RidingAnchorHelper.move(this.user(), anchor.javaId, position, vehicle.rotation(), vehicle.isOnGround());
        this.updateLockedPassengerRotation(vehicle, passenger);
    }

    private boolean isLockedPassengerRotation(final Entity passenger) {
        final EntityData lockData = passenger.entityData().get(ActorDataIDs.SEAT_LOCK_PASSENGER_ROTATION);
        final EntityData degreesData = passenger.entityData().get(ActorDataIDs.SEAT_LOCK_PASSENGER_ROTATION_DEGREES);
        return lockData != null && lockData.getValue() instanceof Number lock && lock.intValue() != 0
                && degreesData != null && degreesData.getValue() instanceof Number degrees && degrees.floatValue() == 0F;
    }

    private float seatRotationOffsetDegrees(final Entity passenger) {
        final EntityData offsetData = passenger.entityData().get(ActorDataIDs.SEAT_ROTATION_OFFSET);
        final EntityData offsetDegreesData = passenger.entityData().get(ActorDataIDs.SEAT_ROTATION_OFFSET_DEGREES);
        if (offsetData != null && offsetData.getValue() instanceof Number offset && offset.intValue() != 0
                && offsetDegreesData != null && offsetDegreesData.getValue() instanceof Number offsetDegrees) {
            return offsetDegrees.floatValue();
        }
        return 0F;
    }

    private void updateLockedPassengerRotation(final Entity vehicle, final Entity passenger) {
        if (!this.isLockedPassengerRotation(passenger)) {
            return;
        }

        final float yaw = vehicle.rotation().y() + this.seatRotationOffsetDegrees(passenger);
        if (passenger.rotation().y() == yaw) {
            return;
        }

        passenger.setRotation(new Position3f(passenger.rotation().x(), yaw, yaw));
        RidingAnchorHelper.rotatePassenger(this.user(), passenger.javaId(), passenger.rotation(), passenger.isOnGround());
    }

    private void removeAnchor(final long passengerUniqueId) {
        final AnchorState anchor = this.anchorsByPassenger.remove(passengerUniqueId);
        if (anchor == null || !anchor.spawned) {
            return;
        }

        final JavaPassengerTracker passengerTracker = this.user().get(JavaPassengerTracker.class);
        if (passengerTracker != null) {
            passengerTracker.clearVehicle(anchor.javaId);
        }
        RidingAnchorHelper.remove(this.user(), anchor.javaId);
    }

    private void removePassengerFromOtherVehicles(final long passengerUniqueId, final long newVehicleUniqueId) {
        final LongList changedVehicles = new LongArrayList();
        for (final Long2ObjectMap.Entry<LongList> entry : this.vehiclePassengers.long2ObjectEntrySet()) {
            if (entry.getLongKey() != newVehicleUniqueId && entry.getValue().rem(passengerUniqueId)) {
                changedVehicles.add(entry.getLongKey());
            }
        }
        for (final long vehicleUniqueId : changedVehicles) {
            final LongList passengers = this.vehiclePassengers.get(vehicleUniqueId);
            if (passengers != null && passengers.isEmpty()) {
                this.vehiclePassengers.remove(vehicleUniqueId);
            }
            this.refreshVehicle(vehicleUniqueId);
        }
    }

    private void updateSeatOffset(final Entity entity) {
        final EntityData data = entity.entityData().get(SEAT_OFFSET_DATA);
        if (data != null && data.getValue() instanceof Position3f offset) {
            this.seatOffsets.put(entity.uniqueId(), offset);
        }
    }

    private Position3f rawSeatOffset(final Entity passenger) {
        final Position3f offset = this.seatOffsets.get(passenger.uniqueId());
        if (offset == null) {
            return Position3f.ZERO;
        }
        return offset;
    }

    private boolean canRideDirectly(final Entity vehicle, final Entity passenger) {
        final Position3f offset = this.rawSeatOffset(passenger);
        if (this.isLocalPlayer(vehicle) && offset.x() == 0F && offset.y() == 0F && offset.z() == 0F) {
            return true;
        }
        // Fallback for non-VBU Java clients: mount overhead-carried passengers directly onto the player
        // so high-speed movement does not trail behind a detached TEXT_DISPLAY anchor.
        return vehicle instanceof PlayerEntity
                && Math.abs(offset.x()) <= DIRECT_HEAD_MAX_HORIZONTAL_OFFSET
                && Math.abs(offset.z()) <= DIRECT_HEAD_MAX_HORIZONTAL_OFFSET
                && offset.y() >= DIRECT_HEAD_MIN_Y_OFFSET
                && offset.y() <= DIRECT_HEAD_MAX_Y_OFFSET;
    }

    private Position3f seatOffset(final Entity vehicle, final Entity passenger, final Position3f offset, final float anchorYOffset) {
        // Bedrock seat offsets are local to the vehicle; anchors need absolute Java coordinates.
        final double yaw = Math.toRadians(vehicle.rotation().y());
        final float sin = (float) Math.sin(yaw);
        final float cos = (float) Math.cos(yaw);
        final float y = offset.y() + anchorYOffset;
        return new Position3f(
                offset.x() * cos - offset.z() * sin,
                y,
                offset.x() * sin + offset.z() * cos);
    }

    private float passengerAnchorYOffset(final Entity passenger) {
        if (passenger instanceof PlayerEntity) {
            // Bedrock player positions are network/base-offset coordinates (Nukkit EntityHuman#getBaseOffset = 1.62).
            // Java then subtracts the player's vehicle attachment from the anchor when applying SET_PASSENGERS.
            return JAVA_PLAYER_VEHICLE_ATTACHMENT_Y - passenger.eyeOffset();
        }
        return 0F;
    }

    private Position3f authInputPosition(final Entity vehicle, final ClientPlayerEntity clientPlayer, final LocalRidingMode mode) {
        final Position3f vehiclePosition = vehicle.position();
        if (mode == LocalRidingMode.VIRTUAL_INPUT_ONLY) {
            final Position3f seatPosition = vehiclePosition.add(this.seatOffset(vehicle, clientPlayer, this.rawSeatOffset(clientPlayer), 0F));
            return new Position3f(seatPosition.x(), seatPosition.y() + clientPlayer.eyeOffset(), seatPosition.z());
        }

        return new Position3f(vehiclePosition.x(), vehiclePosition.y() + clientPlayer.eyeOffset(), vehiclePosition.z());
    }

    private Position3f dismountPosition(final Entity vehicle, final ClientPlayerEntity clientPlayer) {
        if (this.serverPlayerPosition != null) {
            return this.serverPlayerPosition;
        }

        final Position3f vehiclePosition = vehicle.position();
        final Position3f seatPosition = vehiclePosition.add(this.seatOffset(vehicle, clientPlayer, this.rawSeatOffset(clientPlayer), 0F));
        return new Position3f(seatPosition.x(), seatPosition.y() + clientPlayer.eyeOffset(), seatPosition.z());
    }

    private LocalRidingMode localRidingMode(final Entity vehicle, final ClientPlayerEntity clientPlayer) {
        return localRidingMode(vehicle.javaType(), this.isControllingPassenger(vehicle.uniqueId(), clientPlayer.uniqueId()));
    }

    static LocalRidingMode localRidingMode(final EntityTypes1_21_11 type, final boolean controllingPassenger) {
        if (!controllingPassenger) {
            return LocalRidingMode.PASSENGER_ONLY;
        }
        if (usesBoatRiding(type)) {
            return LocalRidingMode.BOAT_PREDICTED;
        }
        if (type.isOrHasParent(EntityTypes1_21_11.ABSTRACT_MINECART) || !usesVanillaRiding(type)) {
            return LocalRidingMode.VIRTUAL_INPUT_ONLY;
        }
        return LocalRidingMode.PASSENGER_ONLY;
    }

    private boolean isControllingPassenger(final long vehicleUniqueId, final long passengerUniqueId) {
        final LongList passengers = this.vehiclePassengers.get(vehicleUniqueId);
        return passengers != null && !passengers.isEmpty() && passengers.getLong(0) == passengerUniqueId;
    }

    private void addMovementInputData(final ClientPlayerEntity clientPlayer) {
        if (this.lastInputFlags.contains(InputFlag.FORWARD)) {
            clientPlayer.addAuthInputData(PlayerAuthInputPacket_InputData.Up);
        }
        if (this.lastInputFlags.contains(InputFlag.BACKWARD)) {
            clientPlayer.addAuthInputData(PlayerAuthInputPacket_InputData.Down);
        }
        if (this.lastInputFlags.contains(InputFlag.LEFT)) {
            clientPlayer.addAuthInputData(PlayerAuthInputPacket_InputData.Left);
        }
        if (this.lastInputFlags.contains(InputFlag.RIGHT)) {
            clientPlayer.addAuthInputData(PlayerAuthInputPacket_InputData.Right);
        }
        if (this.lastInputFlags.contains(InputFlag.JUMP)) {
            clientPlayer.addAuthInputData(PlayerAuthInputPacket_InputData.JumpDown, PlayerAuthInputPacket_InputData.Jumping, PlayerAuthInputPacket_InputData.WantUp, PlayerAuthInputPacket_InputData.JumpCurrentRaw);
        }
        if (this.lastInputFlags.contains(InputFlag.SHIFT)) {
            clientPlayer.addAuthInputData(PlayerAuthInputPacket_InputData.SneakDown, PlayerAuthInputPacket_InputData.Sneaking, PlayerAuthInputPacket_InputData.WantDown, PlayerAuthInputPacket_InputData.SneakCurrentRaw);
        }
    }

    private void addBoatPaddleInputData(final ClientPlayerEntity clientPlayer) {
        final boolean left = this.lastInputFlags.contains(InputFlag.LEFT);
        final boolean right = this.lastInputFlags.contains(InputFlag.RIGHT);
        if (!left && !right && (this.lastInputFlags.contains(InputFlag.FORWARD) || this.lastInputFlags.contains(InputFlag.BACKWARD))) {
            clientPlayer.addAuthInputData(PlayerAuthInputPacket_InputData.PaddlingLeft, PlayerAuthInputPacket_InputData.PaddlingRight);
            return;
        }

        // Bedrock paddle flags describe the oar being used: row right to turn left, row left to turn right.
        if (left) {
            clientPlayer.addAuthInputData(PlayerAuthInputPacket_InputData.PaddlingRight);
        }
        if (right) {
            clientPlayer.addAuthInputData(PlayerAuthInputPacket_InputData.PaddlingLeft);
        }
    }

    private void removeRidingInputData(final ClientPlayerEntity clientPlayer) {
        clientPlayer.authInputData().remove(PlayerAuthInputPacket_InputData.Up);
        clientPlayer.authInputData().remove(PlayerAuthInputPacket_InputData.Down);
        clientPlayer.authInputData().remove(PlayerAuthInputPacket_InputData.Left);
        clientPlayer.authInputData().remove(PlayerAuthInputPacket_InputData.Right);
        clientPlayer.authInputData().remove(PlayerAuthInputPacket_InputData.JumpDown);
        clientPlayer.authInputData().remove(PlayerAuthInputPacket_InputData.Jumping);
        clientPlayer.authInputData().remove(PlayerAuthInputPacket_InputData.WantUp);
        clientPlayer.authInputData().remove(PlayerAuthInputPacket_InputData.JumpCurrentRaw);
        clientPlayer.authInputData().remove(PlayerAuthInputPacket_InputData.SneakDown);
        clientPlayer.authInputData().remove(PlayerAuthInputPacket_InputData.Sneaking);
        clientPlayer.authInputData().remove(PlayerAuthInputPacket_InputData.WantDown);
        clientPlayer.authInputData().remove(PlayerAuthInputPacket_InputData.SneakCurrentRaw);
        clientPlayer.authInputData().remove(PlayerAuthInputPacket_InputData.PaddlingLeft);
        clientPlayer.authInputData().remove(PlayerAuthInputPacket_InputData.PaddlingRight);
    }

    private void updateLocalVehicle(final long passengerUniqueId, final long vehicleUniqueId) {
        final EntityTracker entityTracker = this.user().get(EntityTracker.class);
        if (entityTracker == null) {
            return;
        }

        final Entity clientPlayer = entityTracker.getClientPlayer();
        if (clientPlayer != null && clientPlayer.uniqueId() == passengerUniqueId) {
            if (this.localVehicleUniqueId == null || this.localVehicleUniqueId != vehicleUniqueId) {
                this.serverPlayerPosition = null;
            }
            this.localVehicleUniqueId = vehicleUniqueId;
            this.clearPendingDismount();
        }
    }

    private void clearLocalRiding() {
        this.localVehicleUniqueId = null;
        this.ridingShiftDown = false;
        this.lastInputFlags = EnumSet.noneOf(InputFlag.class);
        this.serverPlayerPosition = null;
        this.clearPendingDismount();
    }

    private boolean isLocalPassenger(final long vehicleUniqueId, final long passengerUniqueId) {
        if (this.localVehicleUniqueId == null || this.localVehicleUniqueId != vehicleUniqueId) {
            return false;
        }

        final EntityTracker entityTracker = this.user().get(EntityTracker.class);
        final ClientPlayerEntity clientPlayer = entityTracker != null ? entityTracker.getClientPlayer() : null;
        return clientPlayer != null && clientPlayer.uniqueId() == passengerUniqueId;
    }

    private void finishLocalDismount(final Entity vehicle) {
        if (this.localVehicleUniqueId == null || this.localVehicleUniqueId != vehicle.uniqueId()) {
            return;
        }

        final ClientPlayerEntity clientPlayer = this.user().get(EntityTracker.class).getClientPlayer();
        final Position3f position = this.dismountPosition(vehicle, clientPlayer);
        this.clearLocalRiding();
        // Java keeps the client-side passenger attachment position after a server-driven unlink.
        clientPlayer.setPosition(position);
        clientPlayer.beginPositionSync(Relative.ROTATION);
    }

    private boolean isPendingDismount(final Entity vehicle) {
        return this.pendingDismountVehicleUniqueId != null && this.pendingDismountVehicleUniqueId == vehicle.uniqueId();
    }

    private void tickPendingDismount() {
        if (this.pendingDismountVehicleUniqueId != null && --this.pendingDismountTicks <= 0) {
            this.clearPendingDismount();
        }
    }

    private void clearPendingDismount() {
        this.pendingDismountVehicleUniqueId = null;
        this.pendingDismountTicks = 0;
    }

    private boolean isLocalPlayer(final Entity entity) {
        final EntityTracker entityTracker = this.user().get(EntityTracker.class);
        if (entityTracker == null) {
            return false;
        }

        final Entity clientPlayer = entityTracker.getClientPlayer();
        return clientPlayer != null && clientPlayer == entity;
    }

    private static boolean usesVanillaRiding(final EntityTypes1_21_11 type) {
        return usesBoatRiding(type)
                || type.isOrHasParent(EntityTypes1_21_11.ABSTRACT_HORSE)
                || type.isOrHasParent(EntityTypes1_21_11.ABSTRACT_MINECART)
                || type == EntityTypes1_21_11.PIG
                || type == EntityTypes1_21_11.STRIDER;
    }

    private static boolean usesBoatRiding(final EntityTypes1_21_11 type) {
        return type.isOrHasParent(EntityTypes1_21_11.ABSTRACT_BOAT);
    }

    private static boolean contains(final LongList list, final long value) {
        for (int i = 0; i < list.size(); i++) {
            if (list.getLong(i) == value) {
                return true;
            }
        }
        return false;
    }

    private static final class AnchorState {
        final int javaId;
        final UUID uuid;
        long vehicleUniqueId;
        boolean spawned;
        int attachedPassengerJavaId = -1;

        AnchorState(final int javaId, final UUID uuid, final long vehicleUniqueId) {
            this.javaId = javaId;
            this.uuid = uuid;
            this.vehicleUniqueId = vehicleUniqueId;
        }
    }

    private record CustomSeatOffsetState(
            UUID passengerUuid,
            float offsetX,
            float offsetY,
            float offsetZ,
            boolean lockRotation,
            float rotationOffsetDegrees
    ) {
    }

    enum LocalRidingMode {
        BOAT_PREDICTED,
        VIRTUAL_INPUT_ONLY,
        PASSENGER_ONLY
    }

}
