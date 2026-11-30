package dev.anya.easierstarter.core;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import org.junit.jupiter.api.Test;

import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class SourceMappingTest {
    @Test void everySourceValueIsCopiedWithoutChangingOrderingFormsOrBehavior() throws Exception {
        byte[] sourceBytes = Files.readAllBytes(Path.of("evidence/source/starters.json"));
        assertEquals("591835a82ae1bfdc72ef8e07292eae6ea82cd9cd2c2f5971bc41263907d24e6d",
                HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(sourceBytes)));
        JsonObject source = JsonParser.parseString(new String(sourceBytes, StandardCharsets.UTF_8)).getAsJsonObject();
        Roster preset;
        try (InputStream in = getClass().getResourceAsStream("/presets/unyielding.json")) {
            assertNotNull(in);
            preset = RosterCodec.decode(in.readAllBytes());
        }
        assertEquals(source.get("allowStarterOnJoin").getAsBoolean(), preset.allowStarterOnJoin());
        assertEquals(source.get("promptStarterOnceOnly").getAsBoolean(), preset.promptStarterOnceOnly());
        assertEquals(source.get("useConfigStarters").getAsBoolean(), preset.useConfigStarters());
        JsonArray groups = source.getAsJsonArray("starters");
        assertEquals(16, groups.size());
        assertEquals(groups.size(), preset.regions().size());
        int count = 0;
        for (int i = 0; i < groups.size(); i++) {
            JsonObject before = groups.get(i).getAsJsonObject();
            Roster.Region after = preset.regions().get(i);
            assertEquals(before.get("name").getAsString(), after.name(), "region index " + i);
            assertEquals(before.get("order").getAsInt(), after.order(), after.name());
            assertEquals(before.get("displayName").getAsString(), after.displayName(), after.name());
            assertEquals(before.get("randomStarter").getAsBoolean(), after.randomStarter(), after.name());
            JsonArray pokemon = before.getAsJsonArray("pokemon");
            assertEquals(pokemon.size(), after.entries().size(), after.name());
            for (int j = 0; j < pokemon.size(); j++) {
                assertEquals(pokemon.get(j).getAsString(), after.entries().get(j).properties(),
                        after.name() + " slot " + (j + 1));
                count++;
            }
        }
        assertEquals(153, count);
        assertEquals(List.of("Kanto", "Kanto 2", "Johto", "Johto 2", "Johto 3", "Hoenn", "Hoenn 2",
                "Hoenn 3", "Sinnoh", "Sinnoh 2", "Unova", "Unova2", "Kalos", "Alola", "Galar", "Paldea"),
                preset.regions().stream().map(Roster.Region::name).toList());
        assertEquals("Vulpix Alolan level=10", preset.regions().get(13).entries().getFirst().properties());
        assertEquals("Zorua level=10 Hisuian", preset.regions().get(14).entries().getLast().properties());
        assertTrue(preset.regions().getLast().randomStarter());
        assertTrue(preset.regions().subList(0, 15).stream().noneMatch(Roster.Region::randomStarter));
    }
}
