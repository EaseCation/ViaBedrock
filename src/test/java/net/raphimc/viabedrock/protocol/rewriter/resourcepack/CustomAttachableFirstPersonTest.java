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
import com.viaversion.viaversion.libs.gson.JsonObject;
import net.raphimc.viabedrock.api.resourcepack.ResourcePack;
import net.raphimc.viabedrock.api.resourcepack.content.InMemoryContent;
import net.raphimc.viabedrock.protocol.storage.ResourcePackStorage;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

class CustomAttachableFirstPersonTest {

    private static final String BOUND = "\"binding\":\"q.item_slot_to_bone_name(c.item_slot)\",";
    private static final String STATIC_TOOL = "\"position\":[1,-2,3],\"rotation\":[85,-46,131],\"scale\":0.5";

    @Test
    void firstPersonUsesTheAnimatedPoseAndOtherViewsKeepTheirScale() {
        final JsonObject display = convert(BOUND, STATIC_TOOL);
        for (String hand : List.of("firstperson_righthand", "firstperson_lefthand")) {
            // Calculated independently in Bedrock's mirrored coordinate system
            assertVector(display, hand, "rotation", 170.066F, 2.55F, 164.875F);
            assertVector(display, hand, "translation", 0.13F, -9.074F, -2.965F);
            assertVector(display, hand, "scale", 0.5F, 0.5F, 0.5F);
        }
        for (String view : List.of("thirdperson_righthand", "thirdperson_lefthand", "head", "gui", "ground", "fixed")) {
            assertUnchanged(display, view);
        }
    }

    @Test
    void staticRotationOfASharedBoneIsPartOfThePose() {
        final JsonObject staticRotation = convert(BOUND, "\"rotation\":[0,90,0],", "\"scale\":0.5");
        final JsonObject animatedRotation = convert(BOUND, "\"rotation\":[0,90,0],\"scale\":0.5");
        assertEquals(animatedRotation.get("firstperson_righthand"), staticRotation.get("firstperson_righthand"));
        assertUnchanged(staticRotation, "thirdperson_righthand");
    }

    @Test
    void animationOfASingleDetailDoesNotAffectTheWholeModel() {
        final JsonObject display = convert(BOUND, STATIC_TOOL + "},\"detail\":{\"rotation\":{\"0.0\":[0,0,0],\"1.0\":[0,360,0]},\"scale\":3");
        assertVector(display, "firstperson_righthand", "scale", 0.5F, 0.5F, 0.5F);
    }

    @Test
    void poseWhichCannotBeExpressedInJavaKeepsTheOldTransform() {
        assertUnchanged(convert(BOUND, "\"scale\":\"query.life_time\""), "firstperson_righthand");
        assertUnchanged(convert(BOUND, "\"scale\":0"), "firstperson_righthand");
        assertUnchanged(convert(BOUND, "\"scale\":-1"), "firstperson_righthand");
        assertUnchanged(convert(BOUND, "\"position\":[0,null,0]"), "firstperson_righthand");
        assertUnchanged(convert("", STATIC_TOOL), "firstperson_righthand");
    }

    private static void assertUnchanged(final JsonObject display, final String view) {
        assertFalse(display.getAsJsonObject(view).has("rotation"), view);
        assertFalse(display.getAsJsonObject(view).has("translation"), view);
        assertVector(display, view, "scale", 1F, 1F, 1F);
    }

    private static void assertVector(final JsonObject display, final String view, final String key, final float x, final float y, final float z) {
        final JsonArray vector = display.getAsJsonObject(view).getAsJsonArray(key);
        assertEquals(x, vector.get(0).getAsFloat(), 0.002F, view + " " + key + " x");
        assertEquals(y, vector.get(1).getAsFloat(), 0.002F, view + " " + key + " y");
        assertEquals(z, vector.get(2).getAsFloat(), 0.002F, view + " " + key + " z");
    }

    private static JsonObject convert(final String binding, final String toolChannels) {
        return convert(binding, "", toolChannels);
    }

    private static JsonObject convert(final String binding, final String toolBone, final String toolChannels) {
        final InMemoryContent input = new InMemoryContent();
        input.putString("manifest.json", """
                {"format_version":2,"header":{"name":"attachable-first-person-test","description":"attachable-first-person-test",
                "uuid":"3c1c4e0f-6f0b-4a51-9b0f-1f6f3b1d9a77","version":[1,0,0],"min_engine_version":[1,21,0]}}
                """);
        input.putString("attachables/bat.json", """
                {"format_version":"1.10.0","minecraft:attachable":{"description":{"identifier":"test:bat",
                "materials":{"default":"entity_alphatest"},"textures":{"default":"textures/entity/bat"},
                "geometry":{"default":"geometry.test.bat"},"render_controllers":[],
                "animations":{"first":"animation.test.bat.first_person","third":"animation.test.bat.third_person"},
                "scripts":{"animate":[{"first":"context.is_first_person"},{"third":"!context.is_first_person"}]}}}}
                """);
        input.putString("animations/bat.animation.json", """
                {"format_version":"1.8.0","animations":{
                "animation.test.bat.first_person":{"loop":true,"bones":{"root":{"position":[0,24,0]},"tool":{%s}}},
                "animation.test.bat.third_person":{"loop":true,"bones":{"tool":{"scale":7}}}}}
                """.formatted(toolChannels));
        input.putString("models/entity/bat.geo.json", """
                {"format_version":"1.16.0","minecraft:geometry":[{"description":{"identifier":"geometry.test.bat",
                "texture_width":16,"texture_height":16},"bones":[{"name":"root",%s"pivot":[0,0,0]},
                {"name":"tool","parent":"root",%s"pivot":[2,8,-1],"cubes":[{"origin":[0,0,0],"size":[2,2,2],"uv":[0,0]}]},
                {"name":"detail","parent":"tool","pivot":[0,2,0],"cubes":[{"origin":[0,2,0],"size":[1,1,1],"uv":[0,0]}]}]}]}
                """.formatted(binding, toolBone));
        final ResourcePackStorage storage = ResourcePackStorage.createUnshared(List.of(new ResourcePack(input)));
        final InMemoryContent output = new InMemoryContent();
        new CustomAttachableResourceRewriter().apply(storage, output);
        return output.getJson("assets/viabedrock/models/attachables/test/bat/default.json").getAsJsonObject("display");
    }

}
