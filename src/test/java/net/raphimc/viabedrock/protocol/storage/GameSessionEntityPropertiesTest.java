package net.raphimc.viabedrock.protocol.storage;

import com.viaversion.nbt.tag.CompoundTag;
import com.viaversion.nbt.tag.IntTag;
import com.viaversion.nbt.tag.ListTag;
import com.viaversion.nbt.tag.StringTag;
import com.viaversion.viaversion.libs.fastutil.ints.Int2IntMap;
import com.viaversion.viaversion.libs.fastutil.ints.Int2IntOpenHashMap;
import com.viaversion.viaversion.libs.fastutil.ints.Int2ObjectMap;
import com.viaversion.viaversion.libs.fastutil.ints.Int2ObjectOpenHashMap;
import net.raphimc.viabedrock.protocol.model.EntityProperties;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class GameSessionEntityPropertiesTest {

    @Test
    void parsesAndResolvesIntFloatBoolAndEnumProperties() {
        final CompoundTag schemaTag = new CompoundTag();
        schemaTag.putString("type", "easecation:rl_ghosarea_boss_babylon");
        final ListTag<CompoundTag> list = new ListTag<>(CompoundTag.class);
        list.add(propertyTag("easecation:dash_stage", 0, List.of()));
        list.add(propertyTag("easecation:dash_time", 1, List.of()));
        list.add(propertyTag("easecation:effects_paused", 2, List.of()));
        list.add(propertyTag("easecation:phase_tag", 3, List.of("p1", "p2", "p3")));
        schemaTag.put("properties", list);

        final List<GameSessionStorage.EntityPropertyDefinition> schema =
                GameSessionStorage.parseEntityPropertySchema(schemaTag);

        final Int2IntMap intProps = new Int2IntOpenHashMap();
        intProps.put(0, 1);
        intProps.put(2, 1);
        intProps.put(3, 2);
        intProps.put(99, 5); // out-of-range index ignored

        final Int2ObjectMap<Float> floatProps = new Int2ObjectOpenHashMap<>();
        floatProps.put(1, Float.valueOf(0.75F));
        floatProps.put(0, Float.valueOf(1.5F)); // type mismatch ignored

        final Map<String, Object> resolved = GameSessionStorage.resolveEntityProperties(
                schema,
                new EntityProperties(intProps, floatProps));

        assertEquals(1, resolved.get("easecation:dash_stage"));
        assertEquals(0.75F, resolved.get("easecation:dash_time"));
        assertEquals(Boolean.TRUE, resolved.get("easecation:effects_paused"));
        assertEquals("p3", resolved.get("easecation:phase_tag"));
        assertEquals(4, resolved.size());
    }

    @Test
    void skipsNonFiniteFloatAndOutOfRangeEnumValues() {
        final CompoundTag schemaTag = new CompoundTag();
        schemaTag.putString("type", "easecation:rl_ghosarea_boss_babylon_spear_formation");
        final ListTag<CompoundTag> list = new ListTag<>(CompoundTag.class);
        list.add(propertyTag("easecation:spear_time", 1, List.of()));
        list.add(propertyTag("easecation:variant_enum", 3, List.of("a", "b")));
        schemaTag.put("properties", list);

        final List<GameSessionStorage.EntityPropertyDefinition> schema =
                GameSessionStorage.parseEntityPropertySchema(schemaTag);

        final Int2IntMap intProps = new Int2IntOpenHashMap();
        intProps.put(1, 5);
        final Int2ObjectMap<Float> floatProps = new Int2ObjectOpenHashMap<>();
        floatProps.put(0, Float.valueOf(Float.NaN));

        final Map<String, Object> resolved = GameSessionStorage.resolveEntityProperties(
                schema,
                new EntityProperties(intProps, floatProps));
        assertTrue(resolved.isEmpty());
    }

    private static CompoundTag propertyTag(final String name, final int type, final List<String> enumValues) {
        final CompoundTag tag = new CompoundTag();
        tag.putString("name", name);
        tag.put("type", new IntTag(type));
        if (!enumValues.isEmpty()) {
            final ListTag<StringTag> enums = new ListTag<>(StringTag.class);
            for (String value : enumValues) {
                enums.add(new StringTag(value));
            }
            tag.put("enum", enums);
        }
        return tag;
    }
}
