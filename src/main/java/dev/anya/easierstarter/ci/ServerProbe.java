package dev.anya.easierstarter.ci;

import com.cobblemon.mod.common.Cobblemon;
import com.google.gson.GsonBuilder;
import dev.anya.easierstarter.EasierStarter;
import dev.anya.easierstarter.integration.CobblemonAdapter;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.Map;
import net.minecraft.server.level.ServerPlayer;
import net.neoforged.bus.api.EventPriority;
import net.neoforged.neoforge.common.NeoForge;
import net.neoforged.neoforge.event.entity.player.PlayerEvent;

/** Server-side observation of the actual loopback client; excluded from the shipped JAR. */
public final class ServerProbe {
    private ServerProbe() {}
    public static void initialize() {
        if ("1".equals(System.getenv("EASIER_STARTER_RECONNECT"))) {
            UnyieldingReconnectServer.initialize();
            return;
        }
        if (Boolean.getBoolean("easierstarter.ci.server"))
            NeoForge.EVENT_BUS.addListener(EventPriority.HIGHEST, ServerProbe::logout);
    }
    private static void logout(PlayerEvent.PlayerLoggedOutEvent event) {
        if (!(event.getEntity() instanceof ServerPlayer player) || !"EasierCIBot".equals(player.getGameProfile().getName())) return;
        Map<String, Object> result = new LinkedHashMap<>();
        try {
            result.put("packagedArtifact", PackagedArtifactEvidence.verify());
            var data = CobblemonAdapter.playerData(player);
            var party = Cobblemon.INSTANCE.getStorage().getParty(player);
            int count = 0;
            for (var ignored : party) count++;
            var pokemon = data.getStarterUUID() == null ? null : party.get(data.getStarterUUID());
            var receipt = EasierStarter.service().ledger().read(player.getUUID());
            var entry = EasierStarter.service().rosterStore().active().roster().regions().stream()
                    .flatMap(region -> region.entries().stream()).filter(candidate -> candidate.id().equals(receipt.entryId()))
                    .findFirst().orElseThrow(() -> new IllegalStateException("Committed random entry is absent from current roster"));
            var expected = CobblemonAdapter.describe(entry.properties());
            boolean passed = data.getStarterSelected() && count == 1 && pokemon != null
                    && pokemon.getUuid().equals(receipt.pokemon()) && "COMMITTED".equals(receipt.state())
                    && expected.speciesId().equals(pokemon.getSpecies().getResourceIdentifier().toString())
                    && expected.formName().equals(pokemon.getForm().getName())
                    && pokemon.getAspects().containsAll(expected.aspects()) && pokemon.getLevel() == expected.level();
            result.put("passed", passed);
            result.put("mode", "Actual NeoForge client over loopback TCP; server verifies current roster entry, actual party and durable committed receipt on disconnect");
            result.put("partyCount", count);
            result.put("starterSelected", data.getStarterSelected());
            result.put("pokemonIdentityFingerprint", HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest(data.getStarterUUID().toString().getBytes(StandardCharsets.UTF_8))));
            result.put("receiptState", receipt.state());
            result.put("entryId", receipt.entryId());
            result.put("entryMatchesCurrentRoster", passed);
            if (pokemon != null) {
                result.put("species", pokemon.getSpecies().getResourceIdentifier().toString());
                result.put("form", pokemon.getForm().getName());
                result.put("level", pokemon.getLevel());
            }
        } catch (Exception e) { result.put("passed", false); result.put("failure", e.toString()); }
        try { Files.writeString(Path.of("client-network-server-evidence.json"), new GsonBuilder().setPrettyPrinting().create().toJson(result)); }
        catch (Exception e) { throw new IllegalStateException("Cannot write actual-client server evidence", e); }
    }
}
