package dev.anya.easierstarter.ci;

import com.cobblemon.mod.common.Cobblemon;
import com.google.gson.GsonBuilder;
import dev.anya.easierstarter.EasierStarter;
import dev.anya.easierstarter.integration.CobblemonAdapter;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.Map;
import net.minecraft.server.level.ServerPlayer;
import net.neoforged.bus.api.EventPriority;
import net.neoforged.neoforge.common.NeoForge;
import net.neoforged.neoforge.event.entity.player.PlayerEvent;

/** Server-side observation of the actual loopback client probe; never part of the shipped JAR. */
public final class ServerProbe {
    private ServerProbe() {}
    public static void initialize() {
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
            boolean passed = data.getStarterSelected() && count == 1 && pokemon != null
                    && pokemon.getUuid().equals(receipt.pokemon()) && "COMMITTED".equals(receipt.state())
                    && "cobblemon:zorua".equals(pokemon.getSpecies().getResourceIdentifier().toString())
                    && "Hisui".equals(pokemon.getForm().getName()) && pokemon.getAspects().contains("hisuian")
                    && pokemon.getLevel() == 10;
            result.put("passed", passed);
            result.put("mode", "Real NeoForge client connected over loopback TCP; server checks actual party and durable receipt on disconnect");
            result.put("partyCount", count);
            result.put("starterSelected", data.getStarterSelected());
            result.put("pokemonUuid", data.getStarterUUID());
            result.put("receiptState", receipt.state());
            result.put("entryId", receipt.entryId());
            if (pokemon != null) {
                result.put("species", pokemon.getSpecies().getResourceIdentifier().toString());
                result.put("form", pokemon.getForm().getName());
                result.put("level", pokemon.getLevel());
            }
        } catch (Exception e) { result.put("passed", false); result.put("failure", e.toString()); }
        try { Files.writeString(Path.of("client-network-server-evidence.json"), new GsonBuilder().setPrettyPrinting().create().toJson(result)); }
        catch (Exception e) { throw new IllegalStateException("Cannot write real-client server evidence", e); }
    }
}
