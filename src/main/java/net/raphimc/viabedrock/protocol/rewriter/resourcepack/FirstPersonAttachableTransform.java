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
package net.raphimc.viabedrock.protocol.rewriter.resourcepack;

import com.viaversion.viaversion.libs.gson.JsonArray;
import com.viaversion.viaversion.libs.gson.JsonElement;
import com.viaversion.viaversion.libs.gson.JsonObject;
import net.easecation.bedrockmotion.mocha.MoLangEngine;
import org.cube.converter.data.bedrock.BedrockAttachableData;
import org.cube.converter.data.bedrock.BedrockEntityData;
import org.cube.converter.model.element.Parent;
import org.cube.converter.model.impl.bedrock.BedrockGeometryModel;
import org.cube.converter.util.element.Position3V;
import org.joml.Matrix3f;
import org.joml.Matrix4f;
import org.joml.Vector3f;
import team.unnamed.mocha.runtime.Scope;
import team.unnamed.mocha.runtime.value.MutableObjectBinding;
import team.unnamed.mocha.runtime.value.NumberValue;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Converts the resting first person pose of a Bedrock attachable into a Java item display transform.
 * <p>
 * Bedrock authors the attachable's position and rotation relative to the player's animated right item
 * bone, so neither can be copied on its own: the arm pose has to be applied first and the result
 * expressed relative to the point Java renders the main hand item at.
 * <p>
 * All matrices use right-handed, Y-up pixels, which is also the space of the converted Java model.
 * Bedrock pack coordinates only differ from it by a mirrored X axis.
 */
final class FirstPersonAttachableTransform {

    private static final float PIXELS_PER_BLOCK = 16F;
    private static final float JAVA_MODEL_CENTER = 8F;
    private static final float ORTHOGONALITY_TOLERANCE = 1E-3F;
    private static final Scope FIRST_PERSON_SCOPE = createFirstPersonScope();
    private static final Matrix4f ITEM_BONE_TO_JAVA_HAND = createItemBoneToJavaHand();

    private FirstPersonAttachableTransform() {
    }

    /**
     * @param animations Bedrock animation definitions by identifier
     * @param modelScale The scale which restores the original size of the converted Java model
     * @return The Java display transform or null if the attachable has no static first person pose
     */
    static JsonObject toJavaDisplay(final BedrockAttachableData attachable, final BedrockGeometryModel geometry,
                                    final Map<String, JsonObject> animations, final float modelScale) {
        final List<Parent> bones = findSharedBones(geometry);
        if (bones.isEmpty() || !isBoundToHeldItem(bones.get(0))) {
            return null;
        }
        final List<JsonObject> activeAnimations = findActiveAnimations(attachable, animations);

        final Matrix4f transform = new Matrix4f(ITEM_BONE_TO_JAVA_HAND);
        boolean animated = false;
        for (Parent bone : bones) {
            final Vector3f position = new Vector3f();
            final Vector3f rotation = toVector(bone.getRotation()); // The converted Java model only contains the rotation of the cubes
            final Vector3f scale = new Vector3f(1F);
            for (JsonObject animation : activeAnimations) {
                final JsonObject channels = findBone(animation, bone.getName());
                if (channels == null) {
                    continue;
                }
                final Vector3f animatedPosition = readConstant(channels.get("position"), 0F);
                final Vector3f animatedRotation = readConstant(channels.get("rotation"), 0F);
                final Vector3f animatedScale = readConstant(channels.get("scale"), 1F);
                if (animatedPosition == null || animatedRotation == null || animatedScale == null) {
                    return null; // Java display transforms can't be animated
                }
                position.add(animatedPosition);
                rotation.add(animatedRotation);
                scale.mul(animatedScale);
                animated = true;
            }
            applyBone(transform, position, toVector(bone.getPivot()), rotation, scale);
        }
        if (!animated) {
            return null;
        }

        // Java scales the model around its center instead of the model origin
        transform.translate(0F, JAVA_MODEL_CENTER * modelScale, 0F).scale(PIXELS_PER_BLOCK * modelScale);
        return decompose(transform);
    }

    static Set<String> getActiveAnimationIdentifiers(final BedrockAttachableData attachable) {
        final Set<String> identifiers = new HashSet<>();
        if (attachable.getScripts() == null) {
            return identifiers;
        }
        for (BedrockEntityData.Scripts.Animate animate : attachable.getScripts().animates()) {
            final String identifier = attachable.getAnimations().get(animate.name());
            if (identifier != null && isActiveInFirstPerson(animate.expression())) {
                identifiers.add(identifier);
            }
        }
        return identifiers;
    }

    private static List<JsonObject> findActiveAnimations(final BedrockAttachableData attachable, final Map<String, JsonObject> animations) {
        final List<JsonObject> activeAnimations = new ArrayList<>();
        for (String identifier : getActiveAnimationIdentifiers(attachable)) {
            final JsonObject animation = animations.get(identifier);
            if (animation != null) {
                activeAnimations.add(animation);
            }
        }
        return activeAnimations;
    }

    private static boolean isActiveInFirstPerson(final String expression) {
        if (expression.isBlank()) {
            return true;
        }
        try {
            return MoLangEngine.eval(FIRST_PERSON_SCOPE, expression).getAsBoolean();
        } catch (Throwable e) {
            return false;
        }
    }

    /**
     * Java only supports a single transform for the whole model, so only the bones which move every cube are relevant.
     *
     * @return The bones which are a parent of all cubes (or contain all of them), ordered from the root to the leaf
     */
    private static List<Parent> findSharedBones(final BedrockGeometryModel geometry) {
        final Map<String, Parent> bonesByName = new HashMap<>();
        for (Parent bone : geometry.getParents()) {
            bonesByName.put(normalize(bone.getName()), bone);
        }

        List<Parent> sharedBones = null;
        for (Parent bone : geometry.getParents()) {
            if (bone.getCubes().isEmpty()) {
                continue;
            }
            final List<Parent> chain = new ArrayList<>();
            for (Parent next = bone; next != null && !chain.contains(next); next = bonesByName.get(normalize(next.getParent()))) {
                chain.add(0, next);
            }
            if (sharedBones == null) {
                sharedBones = chain;
            } else {
                sharedBones.retainAll(chain);
            }
        }
        return sharedBones != null ? sharedBones : List.of();
    }

    /**
     * Geometry without an explicit binding is positioned in player space instead of relative to the item bone.
     */
    private static boolean isBoundToHeldItem(final Parent rootBone) {
        final String binding = normalize(rootBone.getBinding());
        return binding.contains("item_slot_to_bone_name") || binding.replace("'", "").trim().equals("rightitem");
    }

    private static JsonObject findBone(final JsonObject animation, final String boneName) {
        final JsonElement bones = animation.get("bones");
        if (bones == null || !bones.isJsonObject()) {
            return null;
        }
        for (Map.Entry<String, JsonElement> entry : bones.getAsJsonObject().entrySet()) {
            if (entry.getValue().isJsonObject() && normalize(entry.getKey()).equals(normalize(boneName))) {
                return entry.getValue().getAsJsonObject();
            }
        }
        return null;
    }

    /**
     * @return The value of the channel or null if it's not constant
     */
    private static Vector3f readConstant(final JsonElement channel, final float defaultValue) {
        if (channel == null) {
            return new Vector3f(defaultValue);
        }
        try {
            if (channel.isJsonPrimitive()) {
                return new Vector3f(channel.getAsFloat());
            } else if (channel.isJsonArray() && channel.getAsJsonArray().size() == 3) {
                final JsonArray array = channel.getAsJsonArray();
                return new Vector3f(array.get(0).getAsFloat(), array.get(1).getAsFloat(), array.get(2).getAsFloat());
            }
        } catch (NumberFormatException | UnsupportedOperationException | IllegalStateException ignored) { // MoLang expression or malformed value
        }
        return null;
    }

    private static void applyBone(final Matrix4f transform, final Vector3f position, final Vector3f pivot, final Vector3f rotation, final Vector3f scale) {
        transform.translate(-position.x, position.y, position.z)
                .translate(-pivot.x, pivot.y, pivot.z)
                .rotateZYX((float) Math.toRadians(rotation.z), (float) Math.toRadians(-rotation.y), (float) Math.toRadians(-rotation.x))
                .scale(scale)
                .translate(pivot.x, -pivot.y, -pivot.z);
    }

    private static JsonObject decompose(final Matrix4f transform) {
        final Matrix3f linear = transform.get3x3(new Matrix3f());
        if (!(linear.determinant() > 0F)) {
            return null; // Collapsed or mirrored by a negative scale
        }
        final Vector3f x = linear.getColumn(0, new Vector3f());
        final Vector3f y = linear.getColumn(1, new Vector3f());
        final Vector3f z = linear.getColumn(2, new Vector3f());
        final Vector3f scale = new Vector3f(x.length(), y.length(), z.length());
        x.div(scale.x);
        y.div(scale.y);
        z.div(scale.z);
        if (Math.abs(x.dot(y)) > ORTHOGONALITY_TOLERANCE || Math.abs(x.dot(z)) > ORTHOGONALITY_TOLERANCE || Math.abs(y.dot(z)) > ORTHOGONALITY_TOLERANCE) {
            return null; // Sheared by a non-uniform scale on a parent bone
        }

        final Vector3f rotation = new Matrix3f(x, y, z).getEulerAnglesXYZ(new Vector3f());
        final Vector3f translation = transform.getTranslation(new Vector3f()).mul(PIXELS_PER_BLOCK);
        if (!rotation.isFinite() || !translation.isFinite()) {
            return null;
        }
        final JsonObject display = new JsonObject();
        display.add("rotation", toJson(rotation.mul((float) (180D / Math.PI))));
        display.add("translation", toJson(translation));
        display.add("scale", toJson(scale));
        return display;
    }

    private static JsonArray toJson(final Vector3f vector) {
        final JsonArray array = new JsonArray();
        array.add(vector.x);
        array.add(vector.y);
        array.add(vector.z);
        return array;
    }

    private static Vector3f toVector(final Position3V position) {
        return new Vector3f(position.getX(), position.getY(), position.getZ());
    }

    private static String normalize(final String name) {
        return name != null ? name.toLowerCase(Locale.ROOT) : "";
    }

    private static Scope createFirstPersonScope() {
        final MutableObjectBinding context = new MutableObjectBinding();
        context.set("is_first_person", NumberValue.of(1D));
        final Scope scope = Scope.create();
        scope.set("context", context);
        scope.set("c", context);
        return scope;
    }

    /**
     * Vanilla Bedrock pose of the right item bone in first person (see animation.player.first_person.empty_hand) while
     * the player isn't moving or attacking, relative to the point where Java renders the main hand item.
     */
    private static Matrix4f createItemBoneToJavaHand() {
        final Matrix4f transform = new Matrix4f()
                .translate(-0.56F, 0.52F, 0.72F) // ItemInHandRenderer#applyItemArmTransform
                .scale(1F / PIXELS_PER_BLOCK)
                .rotateY((float) Math.PI) // The first person arm is posed in front of the model, which faces the other way
                .translate(0F, -27.41F, 0F); // Camera height
        applyBone(transform, new Vector3f(13.5F, -10F, 12F), new Vector3f(-5F, 22F, 0F), new Vector3f(95F, -45F, 115F), new Vector3f(1F));
        return transform
                .translate(6F, 15F, 0F) // Right item bone pivot including its animated offset
                .translate(0F, -24F, 0F); // Origin of geometry bound to a player bone
    }

}
