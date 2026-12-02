package dev.anya.easierstarter.ci;

import com.cobblemon.mod.common.Cobblemon;
import com.google.gson.GsonBuilder;
import dev.anya.easierstarter.EasierStarter;
import dev.anya.easierstarter.core.Roster;
import dev.anya.easierstarter.core.RosterCodec;
import dev.anya.easierstarter.integration.CobblemonAdapter;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import net.minecraft.server.level.ServerPlayer;
import net.neoforged.bus.api.EventPriority;
import net.neoforged.neoforge.common.NeoForge;
import net.neoforged.neoforge.event.entity.player.PlayerEvent;

/** Observes real login/logout events; never grants, changes eligibility, or replaces the starter roster. */
public final class UnyieldingReconnectServer {
    private static final Map<UUID, String> PHASES = new HashMap<>();
    private static final Path PRIVATE = Path.of(System.getenv("EASIER_STARTER_RECONNECT_PRIVATE"));
    private static final Path EVIDENCE = Path.of(System.getenv("EASIER_STARTER_RECONNECT_EVIDENCE"));
    private static UUID firstPlayer;
    private static int logins;

    private UnyieldingReconnectServer() {}
    public static void initialize() {
        NeoForge.EVENT_BUS.addListener(EventPriority.HIGHEST, UnyieldingReconnectServer::login);
        NeoForge.EVENT_BUS.addListener(EventPriority.HIGHEST, UnyieldingReconnectServer::logout);
    }
    private static void login(PlayerEvent.PlayerLoggedInEvent event) {
        if (!(event.getEntity() instanceof ServerPlayer player) || !"EasierCIBot".equals(player.getGameProfile().getName())) return;
        try {
            String phase = Files.readString(PRIVATE.resolve("current-phase.txt")).trim();
            require(List.of("before-pick", "choose", "reconnect", "restart", "scale3-confirm", "compact-choice", "beta4-grant", "beta4-rejoin").contains(phase), "Unexpected connection phase");
            if (firstPlayer == null) firstPlayer = player.getUUID();
            require(firstPlayer.equals(player.getUUID()), "Connection changed player identity");
            require(PHASES.put(player.getUUID(), phase) == null, "Concurrent duplicate fixture login");
            logins++;
        } catch (Exception e) { throw new IllegalStateException("Cannot observe actual reconnect login", e); }
    }
    private static void logout(PlayerEvent.PlayerLoggedOutEvent event) {
        if (!(event.getEntity() instanceof ServerPlayer player) || !"EasierCIBot".equals(player.getGameProfile().getName())) return;
        String phase = PHASES.remove(player.getUUID());
        Map<String, Object> report = new LinkedHashMap<>();
        report.put("phase", phase);
        report.put("mode", "Actual packaged addon, actual player login/logout and loopback TCP; no simulated players or service-level reconnect substitute");
        report.put("serverProcess", System.getenv("EASIER_STARTER_SERVER_PROCESS"));
        report.put("connectionOrdinalInServerProcess", logins);
        try {
            require(phase != null, "Logout had no corresponding real login");
            report.put("packagedArtifact", PackagedArtifactEvidence.verify());
            Roster expected;
            try (var stream = EasierStarter.class.getResourceAsStream("/presets/unyielding.json")) {
                require(stream != null, "Bundled source preset missing");
                expected = RosterCodec.decode(stream.readAllBytes());
            }
            var service = EasierStarter.service();
            require(service != null && service.ready() && expected.equals(service.rosterStore().active().roster()),
                    "Live fixture roster differs from exact bundled source");
            var data = CobblemonAdapter.playerData(player);
            var party = Cobblemon.INSTANCE.getStorage().getParty(player);
            int count = 0;
            for (var ignored : party) count++;
            report.put("exactBundledRosterActive", true);
            report.put("rosterRevision", service.rosterStore().active().revision());
            report.put("samePlayerAcrossConnectionsInProcess", firstPlayer.equals(player.getUUID()));
            report.put("partyCount", count);
            report.put("starterSelected", data.getStarterSelected());
            report.put("starterPrompted", data.getStarterPrompted());
            report.put("starterLocked", data.getStarterLocked());
            if (phase.equals("before-pick")) {
                require(count == 0 && !data.getStarterSelected() && data.getStarterUUID() == null
                        && !service.ledger().blocked(player.getUUID()), "Unconfirmed browsing changed eligibility/storage/receipt");
                report.put("receiptState", "ABSENT");
                report.put("unconfirmedDisconnectDidNotReserveOrGrant", true);
            } else {
                require(data.getStarterSelected() && data.getStarterUUID() != null && count == 1, "Prior pick/party was not preserved");
                var receipt = service.ledger().read(player.getUUID());
                var pokemon = party.get(data.getStarterUUID());
                require(pokemon != null && pokemon.getUuid().equals(receipt.pokemon()) && "COMMITTED".equals(receipt.state()),
                        "Actual party and committed receipt disagree");
                var entry = expected.regions().stream().flatMap(region -> region.entries().stream())
                        .filter(candidate -> candidate.id().equals(receipt.entryId())).findFirst().orElseThrow();
                var descriptor = CobblemonAdapter.describe(entry.properties());
                require(descriptor.speciesId().equals(pokemon.getSpecies().getResourceIdentifier().toString())
                        && descriptor.formName().equals(pokemon.getForm().getName()) && descriptor.level() == pokemon.getLevel()
                        && pokemon.getAspects().containsAll(descriptor.aspects()), "Stored starter does not match its source entry");
                report.put("receiptState", receipt.state());
                report.put("entryId", receipt.entryId());
                report.put("sourceProperties", entry.properties());
                report.put("species", descriptor.speciesId());
                report.put("form", descriptor.formName());
                report.put("level", descriptor.level());
                report.put("committedReceiptMatchesActualParty", true);
                if ("1".equals(System.getenv("EASIER_STARTER_BETA4_REJOIN"))) {
                    require(!CobblemonAdapter.isEligible(player) && service.ledger().blocked(player.getUUID()),
                            "Prior-picked player regained starter eligibility");
                    report.put("starterGrantEligibilityDenied", true);
                    report.put("committedLedgerBlocksAnotherGrant", true);
                    report.put("sameDedicatedServerProcessAcrossRejoin", true);
                }
                String fingerprint = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                        .digest(pokemon.getUuid().toString().getBytes(StandardCharsets.UTF_8)));
                Files.writeString(PRIVATE.resolve("server-identity-" + phase + ".txt"), fingerprint);
            }
            report.put("passed", true);
        } catch (Exception e) {
            report.put("passed", false);
            report.put("failure", e.toString());
        }
        try {
            Files.createDirectories(EVIDENCE);
            Path target = EVIDENCE.resolve("server-" + (phase == null ? "unknown" : phase) + ".json");
            String json = new GsonBuilder().setPrettyPrinting().create().toJson(report) + "\n";
            if ("1".equals(System.getenv("EASIER_STARTER_BETA4_REJOIN"))) {
                Path temporary = target.resolveSibling(target.getFileName() + ".tmp");
                Files.writeString(temporary, json);
                Files.move(temporary, target);
            } else Files.writeString(target, json);
        } catch (Exception e) { throw new IllegalStateException("Cannot write actual reconnect server result", e); }
    }
    private static void require(boolean condition, String message) { if (!condition) throw new IllegalStateException(message); }
}
