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

import com.vdurmont.semver4j.Semver;
import com.viaversion.nbt.tag.CompoundTag;
import com.viaversion.nbt.tag.ListTag;
import com.viaversion.nbt.tag.NumberTag;
import com.viaversion.nbt.tag.StringTag;
import com.viaversion.viaversion.api.connection.StoredObject;
import com.viaversion.viaversion.api.connection.UserConnection;
import com.viaversion.viaversion.libs.fastutil.ints.IntIntImmutablePair;
import com.viaversion.viaversion.libs.fastutil.ints.IntIntPair;
import com.viaversion.viaversion.libs.mcstructs.text.TextComponent;
import net.raphimc.viabedrock.protocol.BedrockProtocol;
import net.raphimc.viabedrock.protocol.data.JavaRegistries;
import com.viaversion.viaversion.libs.fastutil.ints.Int2IntMap;
import com.viaversion.viaversion.libs.fastutil.ints.Int2ObjectMap;
import net.raphimc.viabedrock.protocol.data.enums.bedrock.generated.ChatRestrictionLevel;
import net.raphimc.viabedrock.protocol.data.enums.bedrock.generated.GameType;
import net.raphimc.viabedrock.protocol.model.EntityProperties;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

public class GameSessionStorage extends StoredObject {

    private CompoundTag javaRegistries;
    private CompoundTag bedrockBiomeDefinitions = BedrockProtocol.MAPPINGS.getBedrockBiomeDefinitions();
    private final Map<String, IntIntPair> bedrockDimensionDefinitions = new HashMap<>();
    private final Set<String> availableEntityIdentifiers = new HashSet<>(BedrockProtocol.MAPPINGS.getBedrockEntities().keySet());
    private final Map<String, Integer> playerEntityPropertyIndices = new HashMap<>();
    private final Map<String, List<EntityPropertyDefinition>> entityPropertySchemas = new HashMap<>();

    public enum EntityPropertyType {
        INT,
        FLOAT,
        BOOL,
        ENUM;

        static EntityPropertyType fromId(final int id) {
            return switch (id) {
                case 0 -> INT;
                case 1 -> FLOAT;
                case 2 -> BOOL;
                case 3 -> ENUM;
                default -> null;
            };
        }
    }

    public record EntityPropertyDefinition(String name, EntityPropertyType type, List<String> enumValues) {
    }
    private Semver bedrockVanillaVersion;
    private boolean flatGenerator;
    private int movementRewindHistorySize;
    private GameType levelGameType;
    private long levelTime;
    private boolean hardcoreMode;
    private ChatRestrictionLevel chatRestrictionLevel;
    private boolean commandsEnabled;
    private boolean inventoryServerAuthoritative;
    private boolean blockBreakingServerAuthoritative;
    private String serverBrand;

    private boolean immutableWorld;
    private TextComponent deathMessage;

    public GameSessionStorage(final UserConnection user) {
        super(user);

        this.bedrockDimensionDefinitions.put("minecraft:the_nether", new IntIntImmutablePair(0, 128));
    }

    public CompoundTag getJavaRegistries() {
        if (this.javaRegistries == null) {
            this.javaRegistries = JavaRegistries.createJavaRegistries(this, this.user().get(ResourcePackStorage.class));
        }
        return this.javaRegistries;
    }

    public CompoundTag getBedrockBiomeDefinitions() {
        return this.bedrockBiomeDefinitions;
    }

    public void setBedrockBiomeDefinitions(final CompoundTag bedrockBiomeDefinitions) {
        this.bedrockBiomeDefinitions = bedrockBiomeDefinitions;
        this.javaRegistries = null;
    }

    public Map<String, IntIntPair> getBedrockDimensionDefinitions() {
        return this.bedrockDimensionDefinitions;
    }

    public void putBedrockDimensionDefinition(final String dimensionIdentifier, final IntIntPair dimensionDefinition) {
        this.bedrockDimensionDefinitions.put(dimensionIdentifier, dimensionDefinition);
        this.javaRegistries = null;
    }

    public Set<String> getAvailableEntityIdentifiers() {
        return this.availableEntityIdentifiers;
    }

    public void addEntityIdentifier(final String entityIdentifier) {
        this.availableEntityIdentifiers.add(entityIdentifier);
    }

    public void setPlayerEntityProperties(final CompoundTag propertiesTag) {
        this.playerEntityPropertyIndices.clear();
        this.playerEntityPropertyIndices.putAll(parsePlayerEntityPropertyIndices(propertiesTag));
        this.registerEntityPropertySchema(propertiesTag);
    }

    public void registerEntityPropertySchema(final CompoundTag propertiesTag) {
        if (propertiesTag == null) {
            return;
        }
        final String entityIdentifier = propertiesTag.getString("type");
        if (entityIdentifier == null || entityIdentifier.isBlank()) {
            return;
        }
        final List<EntityPropertyDefinition> schema = parseEntityPropertySchema(propertiesTag);
        this.entityPropertySchemas.put(entityIdentifier, schema);
        if ("minecraft:player".equals(entityIdentifier)) {
            this.playerEntityPropertyIndices.clear();
            for (int index = 0; index < schema.size(); index++) {
                final EntityPropertyDefinition definition = schema.get(index);
                if (definition != null) {
                    this.playerEntityPropertyIndices.put(definition.name(), index);
                }
            }
        }
    }

    static List<EntityPropertyDefinition> parseEntityPropertySchema(final CompoundTag propertiesTag) {
        final ListTag<CompoundTag> properties = propertiesTag.getListTag("properties", CompoundTag.class);
        if (properties == null || properties.isEmpty()) {
            return List.of();
        }
        final List<EntityPropertyDefinition> definitions = new ArrayList<>(properties.size());
        for (int index = 0; index < properties.size(); index++) {
            final CompoundTag entry = properties.get(index);
            final String name = entry != null ? entry.getString("name") : null;
            final NumberTag typeTag = entry != null ? entry.getNumberTag("type") : null;
            final EntityPropertyType type = typeTag != null ? EntityPropertyType.fromId(typeTag.asInt()) : null;
            if (name == null || name.isBlank() || type == null) {
                // 保留槽位下标，确保后续属性的线协议索引不发生偏移。
                definitions.add(null);
                continue;
            }
            final List<String> enumValues;
            if (type == EntityPropertyType.ENUM) {
                final ListTag<StringTag> enumTag = entry.getListTag("enum", StringTag.class);
                if (enumTag != null && !enumTag.isEmpty()) {
                    final List<String> values = new ArrayList<>(enumTag.size());
                    for (StringTag valueTag : enumTag) {
                        values.add(valueTag.getValue());
                    }
                    enumValues = List.copyOf(values);
                } else {
                    enumValues = List.of();
                }
            } else {
                enumValues = List.of();
            }
            definitions.add(new EntityPropertyDefinition(name, type, enumValues));
        }
        return Collections.unmodifiableList(definitions);
    }

    public List<EntityPropertyDefinition> getEntityPropertySchema(final String entityIdentifier) {
        if (entityIdentifier == null) {
            return List.of();
        }
        return this.entityPropertySchemas.getOrDefault(entityIdentifier, List.of());
    }

    public Map<String, Object> resolveEntityProperties(final String entityIdentifier, final EntityProperties properties) {
        return resolveEntityProperties(this.getEntityPropertySchema(entityIdentifier), properties);
    }

    static Map<String, Object> resolveEntityProperties(final List<EntityPropertyDefinition> schema, final EntityProperties properties) {
        if (properties == null || schema == null || schema.isEmpty()) {
            return Map.of();
        }
        final Map<String, Object> resolved = new LinkedHashMap<>();
        for (Int2IntMap.Entry entry : properties.intProperties().int2IntEntrySet()) {
            final int index = entry.getIntKey();
            if (index < 0 || index >= schema.size()) {
                continue;
            }
            final EntityPropertyDefinition definition = schema.get(index);
            if (definition == null) {
                continue;
            }
            final int rawValue = entry.getIntValue();
            switch (definition.type()) {
                case INT -> resolved.put(definition.name(), rawValue);
                case BOOL -> resolved.put(definition.name(), rawValue != 0);
                case ENUM -> {
                    if (rawValue >= 0 && rawValue < definition.enumValues().size()) {
                        resolved.put(definition.name(), definition.enumValues().get(rawValue));
                    }
                }
                case FLOAT -> {
                }
            }
        }
        for (Int2ObjectMap.Entry<Float> entry : properties.floatProperties().int2ObjectEntrySet()) {
            final int index = entry.getIntKey();
            if (index < 0 || index >= schema.size()) {
                continue;
            }
            final EntityPropertyDefinition definition = schema.get(index);
            final Float rawValue = entry.getValue();
            if (definition == null || definition.type() != EntityPropertyType.FLOAT
                    || rawValue == null || !Float.isFinite(rawValue)) {
                continue;
            }
            resolved.put(definition.name(), rawValue);
        }
        return resolved;
    }

    static Map<String, Integer> parsePlayerEntityPropertyIndices(final CompoundTag propertiesTag) {
        final Map<String, Integer> indices = new HashMap<>();
        if (propertiesTag == null || !"minecraft:player".equals(propertiesTag.getString("type"))) {
            return indices;
        }

        final ListTag<CompoundTag> properties = propertiesTag.getListTag("properties", CompoundTag.class);
        if (properties == null) {
            return indices;
        }
        for (int index = 0; index < properties.size(); index++) {
            final String name = properties.get(index).getString("name");
            if (name != null && !name.isBlank()) {
                indices.put(name, index);
            }
        }
        return indices;
    }

    public int getPlayerEntityPropertyIndex(final String name) {
        return this.playerEntityPropertyIndices.getOrDefault(name, -1);
    }

    public Semver getBedrockVanillaVersion() {
        return this.bedrockVanillaVersion;
    }

    public void setBedrockVanillaVersion(final Semver bedrockVanillaVersion) {
        this.bedrockVanillaVersion = bedrockVanillaVersion;
    }

    public boolean isFlatGenerator() {
        return this.flatGenerator;
    }

    public void setFlatGenerator(final boolean flatGenerator) {
        this.flatGenerator = flatGenerator;
    }

    public int getMovementRewindHistorySize() {
        return this.movementRewindHistorySize;
    }

    public void setMovementRewindHistorySize(final int movementRewindHistorySize) {
        this.movementRewindHistorySize = movementRewindHistorySize;
    }

    public GameType getLevelGameType() {
        return this.levelGameType;
    }

    public void setLevelGameType(final GameType levelGameType) {
        this.levelGameType = levelGameType;
    }

    public long getLevelTime() {
        return this.levelTime;
    }

    public void setLevelTime(final long levelTime) {
        this.levelTime = levelTime;
    }

    public boolean isHardcoreMode() {
        return this.hardcoreMode;
    }

    public void setHardcoreMode(final boolean hardcoreMode) {
        this.hardcoreMode = hardcoreMode;
    }

    public ChatRestrictionLevel getChatRestrictionLevel() {
        return this.chatRestrictionLevel;
    }

    public void setChatRestrictionLevel(final ChatRestrictionLevel chatRestrictionLevel) {
        this.chatRestrictionLevel = chatRestrictionLevel;
    }

    public boolean areCommandsEnabled() {
        return this.commandsEnabled;
    }

    public void setCommandsEnabled(final boolean commandsEnabled) {
        this.commandsEnabled = commandsEnabled;
    }

    public boolean isInventoryServerAuthoritative() {
        return this.inventoryServerAuthoritative;
    }

    public void setInventoryServerAuthoritative(final boolean inventoryServerAuthoritative) {
        this.inventoryServerAuthoritative = inventoryServerAuthoritative;
    }

    public boolean isBlockBreakingServerAuthoritative() {
        return this.blockBreakingServerAuthoritative;
    }

    public void setBlockBreakingServerAuthoritative(final boolean blockBreakingServerAuthoritative) {
        this.blockBreakingServerAuthoritative = blockBreakingServerAuthoritative;
    }

    public String getServerBrand() {
        return this.serverBrand;
    }

    public void setServerBrand(final String serverBrand) {
        this.serverBrand = serverBrand;
    }

    public boolean isImmutableWorld() {
        return this.immutableWorld;
    }

    public void setImmutableWorld(final boolean immutableWorld) {
        this.immutableWorld = immutableWorld;
    }

    public TextComponent getDeathMessage() {
        return this.deathMessage;
    }

    public void setDeathMessage(final TextComponent deathMessage) {
        this.deathMessage = deathMessage;
    }

}
