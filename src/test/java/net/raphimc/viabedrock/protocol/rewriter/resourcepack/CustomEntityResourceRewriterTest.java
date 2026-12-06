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

import net.raphimc.viabedrock.ViaBedrock;
import net.raphimc.viabedrock.ViaBedrockConfig;
import net.raphimc.viabedrock.api.resourcepack.ResourcePack;
import net.raphimc.viabedrock.api.resourcepack.content.InMemoryContent;
import net.raphimc.viabedrock.api.resourcepack.http.RemotePackServiceClient;
import net.raphimc.viabedrock.protocol.rewriter.ResourcePackRewriter;
import net.raphimc.viabedrock.protocol.storage.ResourcePackStorage;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.lang.reflect.Field;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.logging.Logger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class CustomEntityResourceRewriterTest {

    @Test
    void generatesCustomEntityModelsWhenEnabledAndSkipsWhenDisabled() throws Exception {
        final ResourcePackStorage storage = new ResourcePackStorage(List.of(new ResourcePack(createEntityPack())));

        final CustomEntityResourceRewriter enabledRewriter = new CustomEntityResourceRewriter(() -> true);
        final InMemoryContent enabledOutput = new InMemoryContent();
        enabledRewriter.apply(storage, enabledOutput);

        assertTrue(enabledOutput.contains("assets/viabedrock/textures/item/entities/entity/test_egg.png"));
        assertTrue(enabledOutput.contains("assets/viabedrock/items/entities/ec/test_egg.json"));
        assertTrue(enabledOutput.contains("assets/viabedrock/models/entities/ec/test_egg/default_default.json"));
        assertTrue(enabledOutput.contains("assets/viabedrock/models/entities/ec/test_egg/ec/test_egg_default_default_body.json"));

        final CustomEntityResourceRewriter disabledRewriter = new CustomEntityResourceRewriter(() -> false);
        final InMemoryContent disabledOutput = new InMemoryContent();
        disabledRewriter.apply(storage, disabledOutput);

        assertEquals(0, disabledOutput.size());
        assertNotEquals(enabledRewriter.artifactFingerprint(), disabledRewriter.artifactFingerprint());
        assertEquals("2", enabledRewriter.artifactFingerprint());
        assertEquals("2:disabled", disabledRewriter.artifactFingerprint());
    }

    @Test
    void changesRewriterFingerprintAndRemoteLookupKeyWhenConfigToggleChanges(@TempDir final Path tempDir) throws Exception {
        final Field configField = ViaBedrock.class.getDeclaredField("config");
        configField.setAccessible(true);
        final Object previousConfig = configField.get(null);

        final Path enabledConfigFile = tempDir.resolve("enabled.yml");
        Files.writeString(enabledConfigFile, "enable-custom-entity-item-models: true\n");
        final ViaBedrockConfig enabledConfig = new ViaBedrockConfig(enabledConfigFile.toFile(), Logger.getAnonymousLogger());
        enabledConfig.reload();

        final Path disabledConfigFile = tempDir.resolve("disabled.yml");
        Files.writeString(disabledConfigFile, "enable-custom-entity-item-models: false\n");
        final ViaBedrockConfig disabledConfig = new ViaBedrockConfig(disabledConfigFile.toFile(), Logger.getAnonymousLogger());
        disabledConfig.reload();

        final String announcementFingerprint = "a".repeat(64);
        try {
            configField.set(null, enabledConfig);
            final String enabledFingerprint = ResourcePackRewriter.rewriterFingerprint();
            final String enabledLookupKey = RemotePackServiceClient.computeLookupKey(announcementFingerprint, true);

            configField.set(null, disabledConfig);
            final String disabledFingerprint = ResourcePackRewriter.rewriterFingerprint();
            final String disabledLookupKey = RemotePackServiceClient.computeLookupKey(announcementFingerprint, true);

            assertNotEquals(enabledFingerprint, disabledFingerprint);
            assertNotEquals(enabledLookupKey, disabledLookupKey);

            final ResourcePackStorage storage = new ResourcePackStorage(List.of(new ResourcePack(createEntityPack())));
            final InMemoryContent disabledOutput = new InMemoryContent();
            new CustomEntityResourceRewriter().apply(storage, disabledOutput);
            assertFalse(disabledOutput.contains("assets/viabedrock/textures/item/entities/entity/test_egg.png"));
            assertEquals(0, disabledOutput.size());
        } finally {
            configField.set(null, previousConfig);
        }
    }

    private static InMemoryContent createEntityPack() throws Exception {
        final InMemoryContent content = new InMemoryContent();
        content.put("manifest.json", """
                {
                  "format_version": 2,
                  "header": {
                    "uuid": "00000000-0000-0000-0000-000000000042",
                    "name": "Custom Entity Fixture",
                    "version": [1, 0, 0]
                  }
                }
                """.getBytes(StandardCharsets.UTF_8));
        content.put("entity/test_egg.entity.json", """
                {
                  "format_version": "1.10.0",
                  "minecraft:client_entity": {
                    "description": {
                      "identifier": "ec:test_egg",
                      "textures": {
                        "default": "textures/entity/test_egg"
                      },
                      "geometry": {
                        "default": "geometry.test_egg"
                      }
                    }
                  }
                }
                """.getBytes(StandardCharsets.UTF_8));
        content.put("models/entity/test_egg.geo.json", """
                {
                  "format_version": "1.12.0",
                  "minecraft:geometry": [
                    {
                      "description": {
                        "identifier": "geometry.test_egg",
                        "texture_width": 16,
                        "texture_height": 16
                      },
                      "bones": [
                        {
                          "name": "body",
                          "pivot": [0, 0, 0],
                          "cubes": [
                            {
                              "origin": [-4, 0, -4],
                              "size": [8, 8, 8],
                              "uv": [0, 0]
                            }
                          ]
                        }
                      ]
                    }
                  ]
                }
                """.getBytes(StandardCharsets.UTF_8));
        final BufferedImage image = new BufferedImage(16, 16, BufferedImage.TYPE_INT_ARGB);
        image.setRGB(0, 0, 0xFFFF0000);
        final ByteArrayOutputStream baos = new ByteArrayOutputStream();
        ImageIO.write(image, "png", baos);
        content.put("textures/entity/test_egg.png", baos.toByteArray());
        return content;
    }

}
