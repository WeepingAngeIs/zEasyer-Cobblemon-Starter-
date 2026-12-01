package dev.anya.easierstarter;

import com.cobblemon.mod.common.Cobblemon;
import com.cobblemon.mod.common.api.starter.StarterHandler;
import com.cobblemon.mod.common.config.starter.StarterCategory;
import dev.anya.easierstarter.core.*;
import dev.anya.easierstarter.integration.CobblemonAdapter;
import dev.anya.easierstarter.network.PickerState;
import dev.anya.easierstarter.network.StarterNetwork;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Path;
import java.util.*;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.storage.LevelResource;
import net.neoforged.fml.loading.FMLPaths;

/** All packet and command entry points are serialized by the Minecraft server thread. */
public final class StarterService implements StarterHandler {
    private final MinecraftServer server;
    private final RosterStore store;
    private final SessionGate sessions = new SessionGate();
    private final Map<UUID, Long> lastBrowse = new HashMap<>();
    private final Map<UUID, RosterStore.Snapshot> viewedRosters = new HashMap<>();
    private final Map<UUID, Inspected> inspected = new HashMap<>();
    private final Map<String, Map<String, PickerState.EntryView>> catalogues = new LinkedHashMap<>();
    private final Map<UUID, long[]> inspectionBursts = new HashMap<>();
    private record Inspected(String sessionId, String revision, String regionId, String entryId, String token,
                             CobblemonAdapter.PreparedChoice candidate) {}
    private final StarterHandler previous;
    private final boolean previousAllow, previousPrompt;
    private GrantLedger ledger;
    private boolean ready;
    private String problem = "Starter roster is still loading.";

    public StarterService(MinecraftServer server) {
        this.server = server;
        previous = Cobblemon.INSTANCE.getStarterHandler();
        previousAllow = Cobblemon.INSTANCE.getStarterConfig().getAllowStarterOnJoin();
        previousPrompt = Cobblemon.INSTANCE.getStarterConfig().getPromptStarterOnceOnly();
        store = new RosterStore(FMLPaths.CONFIGDIR.get().resolve("easierstarter"), StarterService::validateRuntime);
        // Install the closed gate before reading user-editable data. Invalid config cannot reopen the old picker.
        Cobblemon.INSTANCE.setStarterHandler(this);
        try {
            ledger = new GrantLedger(server.getWorldPath(LevelResource.ROOT).resolve("data/easierstarter/claims"));
            store.load();
            applyDefaults();
            ready = true;
            if (!store.lastLoadWarning().isEmpty()) EasierStarter.LOGGER.warn(store.lastLoadWarning());
            EasierStarter.LOGGER.info("Easier Starter loaded {} regions / {} entries, revision {}", store.active().roster().regions().size(),
                    store.active().roster().regions().stream().mapToInt(r -> r.entries().size()).sum(), store.active().revision());
        } catch (Exception e) {
            problem = "Starter roster is unavailable: " + e.getMessage();
            EasierStarter.LOGGER.error(problem, e);
        }
    }

    public static void validateRuntime(Roster roster) {
        Map<String, PickerState.EntryView> views = new LinkedHashMap<>();
        for (var region : roster.regions()) for (var entry : region.entries()) {
            try {
                var d = CobblemonAdapter.describe(entry.properties());
                views.put(entry.id(), new PickerState.EntryView(entry.id(), region.id(), d.speciesId(), d.formName(), d.aspects(), d.level()));
            }
            catch (RuntimeException e) { throw new IllegalArgumentException(region.name() + " / " + entry.id() + ": " + e.getMessage(), e); }
        }
        if (!roster.useConfigStarters()) throw new IllegalArgumentException("useConfigStarters must remain true: this addon uses the explicit editable roster.");
        // Reserve room for the selected candidate's additional aspects and user-facing status text.
        String sizeProbe = StarterNetwork.encodeState(new PickerState("offer", " ".repeat(4096), UUID.randomUUID().toString(),
                RosterCodec.revision(roster), true, roster, views, "x".repeat(128), "x".repeat(128), UUID.randomUUID().toString()));
    }

    private void applyDefaults() {
        catalogues.clear();
        var roster = store.active().roster();
        CobblemonAdapter.setPromptDefaults(roster.allowStarterOnJoin(), roster.promptStarterOnceOnly());
    }

    public void stop() {
        sessions.clear(); lastBrowse.clear(); viewedRosters.clear(); inspected.clear(); catalogues.clear(); inspectionBursts.clear(); ready = false;
        if (Cobblemon.INSTANCE.getStarterHandler() == this) Cobblemon.INSTANCE.setStarterHandler(previous);
        CobblemonAdapter.setPromptDefaults(previousAllow, previousPrompt);
    }
    public void disconnect(ServerPlayer player) {
        sessions.close(player.getUUID()); lastBrowse.remove(player.getUUID()); viewedRosters.remove(player.getUUID()); inspected.remove(player.getUUID()); inspectionBursts.remove(player.getUUID());
    }
    public RosterStore rosterStore() { return store; }
    public GrantLedger ledger() { return ledger; }
    public SessionGate sessions() { return sessions; }
    public boolean ready() { return ready; }

    @Override public List<StarterCategory> getStarterList(ServerPlayer player) {
        if (!ready) return List.of();
        return store.active().roster().regions().stream().map(r -> new StarterCategory(r.name(), r.order(), r.displayName(),
                r.entries().stream().map(e -> CobblemonAdapter.parse(e.properties())).toList(), r.randomStarter())).toList();
    }
    @Override public void handleJoin(ServerPlayer player) { /* Preserve Cobblemon's toast/key-driven default. */ }
    @Override public void requestStarterChoice(ServerPlayer player) { open(player); }
    @Override public void chooseStarter(ServerPlayer player, String category, int index) {
        // Original Cobblemon and older index-based pickers are deliberately unable to grant.
        error(player, "That starter screen is out of date. Open the Easier Starter picker and choose again.");
    }

    private boolean usable(ServerPlayer player) {
        if (!ready) { error(player, problem); return false; }
        if (Cobblemon.INSTANCE.getStarterHandler() != this) {
            error(player, "Another mod replaced the starter handler. Selection is paused for administrator review."); return false;
        }
        return true;
    }
    private boolean eligible(ServerPlayer player) {
        if (ledger.blocked(player.getUUID()) || !CobblemonAdapter.isEligible(player)) {
            error(player, "A starter was already picked, is reserved, or selection is locked. Existing Pokémon are unchanged."); return false;
        }
        return true;
    }
    public void open(ServerPlayer player) {
        if (!usable(player) || !eligible(player)) return;
        CobblemonAdapter.markPrompted(player);
        offer(player, store.active(), false, "Choose a Pokémon, inspect it, then confirm.", "");
    }
    public void request(ServerPlayer player, StarterNetwork.Request request) {
        if (!server.isSameThread()) throw new IllegalStateException("Starter request outside the server thread");
        switch (request.action()) {
            case "OPEN" -> { if (allowBrowse(player)) open(player); }
            case "CHOOSE" -> choose(player, request);
            case "RANDOM" -> { if (allowBrowse(player)) random(player, request); }
            case "RANDOM_PICK" -> {
                if (allowBrowse(player)) randomPick(player, request);
                else error(player, "Please wait a moment before requesting another random choice.");
            }
            case "INSPECT" -> inspect(player, request);
            default -> error(player, "Unknown starter request.");
        }
    }
    private boolean allowBrowse(ServerPlayer player) {
        long now = System.nanoTime();
        Long previous = lastBrowse.put(player.getUUID(), now);
        return previous == null || now - previous >= 200_000_000L;
    }
    private boolean authorize(ServerPlayer player, StarterNetwork.Request request) {
        if (!usable(player) || !eligible(player)) return false;
        SessionGate.Decision decision = sessions.authorize(player.getUUID(), request.sessionId(), request.revision(), store.active().revision());
        if (decision == SessionGate.Decision.ALLOW) return true;
        if (decision == SessionGate.Decision.STALE || decision == SessionGate.Decision.EXPIRED || decision == SessionGate.Decision.WRONG_SESSION) {
            var session = sessions.get(player.getUUID());
            if (session != null && !session.preview()) offer(player, store.active(), false, "The roster or session changed. Please inspect and confirm again.", "");
            else error(player, "Preview cannot grant a starter.");
        } else error(player, decision == SessionGate.Decision.PREVIEW_ONLY ? "Preview cannot grant a starter." : "Open the starter picker again.");
        return false;
    }
    public void choose(ServerPlayer player, StarterNetwork.Request request) {
        if (!authorize(player, request)) return;
        var snapshot = store.active();
        var region = snapshot.roster().regions().stream().filter(r -> r.id().equals(request.regionId())).findFirst().orElse(null);
        var entry = region == null ? null : region.entries().stream().filter(e -> e.id().equals(request.entryId())).findFirst().orElse(null);
        boolean surprise = region != null && region.randomStarter() && "__random__".equals(request.entryId());
        if (entry == null && !surprise) { error(player, "That starter entry is no longer available."); return; }
        Inspected selected = inspected.get(player.getUUID());
        if (selected == null || !selected.sessionId().equals(request.sessionId()) || !selected.revision().equals(request.revision())
                || !selected.regionId().equals(request.regionId()) || !selected.entryId().equals(request.entryId()) || !selected.token().equals(request.inspectionToken())) {
            error(player, "Inspect this starter before confirming it."); return;
        }
        String chosenId;
        CobblemonAdapter.PreparedChoice candidate;
        try {
            if (surprise) {
                var pool = snapshot.roster().regions().stream().flatMap(r -> r.entries().stream()).toList();
                var randomEntry = pool.get(player.getRandom().nextInt(pool.size()));
                chosenId = randomEntry.id(); candidate = CobblemonAdapter.prepare(player, randomEntry.properties());
            } else { chosenId = entry.id(); candidate = selected.candidate(); }
        } catch (RuntimeException e) { inspected.remove(player.getUUID()); error(player, "Starter validation changed: " + e.getMessage()); return; }
        // Consume the inspected candidate even on a rejected attempt, so no previously rolled object is retried.
        inspected.remove(player.getUUID());
        var result = CobblemonAdapter.grantPrepared(player, candidate, pokemon -> {
            // A cancellable Cobblemon event may have reentered a reload, close or other handler.
            if (!ready || Cobblemon.INSTANCE.getStarterHandler() != this || sessions.authorize(player.getUUID(),
                    request.sessionId(), request.revision(), store.active().revision()) != SessionGate.Decision.ALLOW)
                throw new IllegalStateException("The starter session changed during validation; inspect the choice again.");
            try { ledger.reserve(player.getUUID(), pokemon, snapshot.revision(), chosenId); }
            catch (IOException e) { throw new UncheckedIOException(e); }
        });
        try {
            if (result.status() == CobblemonAdapter.Status.SUCCESS) {
                ledger.commit(player.getUUID(), result.pokemonUuid());
                message(player, "success", "Your starter is ready!");
                sessions.close(player.getUUID()); viewedRosters.remove(player.getUUID());
            } else {
                if (result.status() == CobblemonAdapter.Status.STORAGE_REJECTED && result.pokemonUuid() != null)
                    ledger.clearRejected(player.getUUID(), result.pokemonUuid());
                error(player, result.status() == CobblemonAdapter.Status.UNCERTAIN_FAILURE && !ledger.blocked(player.getUUID())
                        ? "The selection changed before delivery. Inspect the current choice again." : result.message());
            }
        } catch (IOException e) {
            EasierStarter.LOGGER.error("Starter receipt update failed for {}", player.getUUID(), e);
            sessions.close(player.getUUID());
            error(player, "Your starter choice is reserved. An administrator must review delivery before any retry.");
        }
    }
    private void random(ServerPlayer player, StarterNetwork.Request request) {
        if (!authorize(player, request)) return;
        var snapshot = store.active();
        var region = snapshot.roster().regions().stream().filter(r -> r.id().equals(request.regionId())).findFirst().orElse(null);
        if (region == null || !region.randomStarter()) { error(player, "This region does not offer a random starter."); return; }
        var session = sessions.get(player.getUUID());
        inspected.put(player.getUUID(), new Inspected(session.id(), snapshot.revision(), region.id(), "__random__", UUID.randomUUID().toString(), null));
        sendOffer(player, snapshot, session, "Surprise starter: chosen uniformly from all regions when you confirm.", "__random__");
    }
    /**
     * The roulette's Random button prepares a visible choice now. It does not
     * reserve, select or grant anything. The original configured surprise action
     * above remains separate so the preserved source policy is not rewritten.
     */
    private void randomPick(ServerPlayer player, StarterNetwork.Request request) {
        if (!authorize(player, request)) return;
        var snapshot = store.active();
        if (snapshot.roster().regions().stream().noneMatch(r -> r.id().equals(request.regionId()))) {
            error(player, "That starter region is no longer available."); return;
        }
        var pool = snapshot.roster().regions().stream()
                .flatMap(region -> region.entries().stream().map(entry -> Map.entry(region, entry))).toList();
        if (pool.isEmpty()) { error(player, "There are no eligible starter entries in the current roster."); return; }
        var choice = pool.get(player.getRandom().nextInt(pool.size()));
        var session = sessions.get(player.getUUID());
        try {
            var candidate = CobblemonAdapter.prepare(player, choice.getValue().properties());
            inspected.put(player.getUUID(), new Inspected(session.id(), snapshot.revision(), choice.getKey().id(),
                    choice.getValue().id(), candidate.pokemon().getUuid().toString(), candidate));
            sendOffer(player, snapshot, session, "Random choice ready. Confirm to keep it, or keep browsing.", choice.getValue().id(), "random_offer");
        } catch (RuntimeException e) {
            inspected.remove(player.getUUID());
            error(player, "Random preview rejected: " + e.getMessage());
        }
    }
    private void inspect(ServerPlayer player, StarterNetwork.Request request) {
        if (!ready) { error(player, problem); return; }
        var session = sessions.get(player.getUUID());
        var snapshot = viewedRosters.get(player.getUUID());
        if (session == null || snapshot == null || !session.id().equals(request.sessionId()) || !session.revision().equals(request.revision())) {
            error(player, "This preview session is out of date. Open the picker again."); return;
        }
        if (session.preview() && !player.hasPermissions(2)) { error(player, "Operator permission is required for this preview."); return; }
        if (!session.preview() && !authorize(player, request)) return;
        var region = snapshot.roster().regions().stream().filter(r -> r.id().equals(request.regionId())).findFirst().orElse(null);
        var entry = region == null ? null : region.entries().stream().filter(e -> e.id().equals(request.entryId())).findFirst().orElse(null);
        if (entry == null) { error(player, "That preview entry is not in this region."); return; }
        try {
            var existing = inspected.get(player.getUUID());
            if (existing == null || !existing.sessionId().equals(session.id()) || !existing.entryId().equals(entry.id())) {
                long now = System.nanoTime();
                long[] burst = inspectionBursts.computeIfAbsent(player.getUUID(), ignored -> new long[]{now, 0});
                if (now - burst[0] >= 1_000_000_000L) { burst[0] = now; burst[1] = 0; }
                if (++burst[1] > 20) { error(player, "Please pause briefly, then select the card again to inspect it."); return; }
                var candidate = CobblemonAdapter.prepare(player, entry.properties());
                inspected.put(player.getUUID(), new Inspected(session.id(), snapshot.revision(), region.id(), entry.id(), candidate.pokemon().getUuid().toString(), candidate));
            }
            sendOffer(player, snapshot, session, session.preview() ? "ADMIN PREVIEW — no Pokémon will be granted." : "Preview ready. Confirm when you are happy with your choice.", entry.id());
        } catch (Exception e) { inspected.remove(player.getUUID()); error(player, "Preview rejected: " + e.getMessage()); }
    }
    private void offer(ServerPlayer player, RosterStore.Snapshot snapshot, boolean preview, String message, String suggestedId) {
        viewedRosters.put(player.getUUID(), snapshot); inspected.remove(player.getUUID());
        sendOffer(player, snapshot, sessions.open(player.getUUID(), snapshot.revision(), preview), message, suggestedId);
    }
    private void sendOffer(ServerPlayer player, RosterStore.Snapshot snapshot, SessionGate.Session session, String message, String suggestedId) {
        sendOffer(player, snapshot, session, message, suggestedId, "offer");
    }
    private void sendOffer(ServerPlayer player, RosterStore.Snapshot snapshot, SessionGate.Session session, String message, String suggestedId, String status) {
        if (catalogues.size() >= 8 && !catalogues.containsKey(snapshot.revision())) catalogues.remove(catalogues.keySet().iterator().next());
        var catalogue = catalogues.computeIfAbsent(snapshot.revision(), ignored -> {
            Map<String, PickerState.EntryView> descriptions = new LinkedHashMap<>();
            for (var region : snapshot.roster().regions()) for (var entry : region.entries()) {
                var d = CobblemonAdapter.describe(entry.properties());
                descriptions.put(entry.id(), new PickerState.EntryView(entry.id(), region.id(), d.speciesId(), d.formName(), d.aspects(), d.level()));
            }
            return Map.copyOf(descriptions);
        });
        Map<String, PickerState.EntryView> views = new LinkedHashMap<>(catalogue);
        var selected = inspected.get(player.getUUID());
        String inspectedId = "";
        if (selected != null && selected.sessionId().equals(session.id())) {
            inspectedId = selected.entryId();
            if (selected.candidate() != null) {
                var d = selected.candidate().descriptor();
                views.put(selected.entryId(), new PickerState.EntryView(selected.entryId(), selected.regionId(), d.speciesId(), d.formName(), d.aspects(), d.level()));
            }
        }
        StarterNetwork.state(player, new PickerState(status, message, session.id(), snapshot.revision(), session.preview(), snapshot.roster(), views, suggestedId, inspectedId, selected == null ? "" : selected.token()));
    }
    public int preview(CommandSourceStack source) {
        if (!source.hasPermission(2)) { source.sendFailure(Component.literal("Operator permission is required.")); return 0; }
        try {
            ServerPlayer player = source.getPlayerOrException();
            var candidate = store.preview();
            // No eligibility, prompt or player-data mutation occurs on this path.
            offer(player, candidate, true, "ADMIN PREVIEW — no Pokémon will be granted. Candidate has not been activated.", "");
            return 1;
        } catch (Exception e) { source.sendFailure(Component.literal("Preview rejected: " + e.getMessage())); return 0; }
    }
    public int reload(CommandSourceStack source) {
        if (!source.hasPermission(2)) { source.sendFailure(Component.literal("Operator permission is required.")); return 0; }
        try {
            var snapshot = ready ? store.reload() : store.load();
            if (ledger == null) ledger = new GrantLedger(server.getWorldPath(LevelResource.ROOT).resolve("data/easierstarter/claims"));
            applyDefaults(); ready = true;
            for (ServerPlayer player : server.getPlayerList().getPlayers()) {
                var session = sessions.get(player.getUUID());
                if (session != null) offer(player, snapshot, session.preview(), "Roster reloaded. Inspect your choice again before confirming.", "");
            }
            source.sendSuccess(() -> Component.literal("Starter roster reloaded: " + snapshot.revision().substring(0, 12)), true);
            return 1;
        } catch (Exception e) { source.sendFailure(Component.literal("Reload rejected; last-known-good roster retained: " + e.getMessage())); return 0; }
    }
    /** Cobblemon replaces its starter options when species datapacks reload; retain our chosen policy. */
    public void onDataReload() {
        if (!ready) return;
        try {
            var snapshot = store.active();
            validateRuntime(snapshot.roster());
            applyDefaults();
            for (var player : server.getPlayerList().getPlayers()) {
                var session = sessions.get(player.getUUID());
                if (session != null) offer(player, snapshot, session.preview(), "Species data reloaded. Inspect your choice again before confirming.", "");
            }
        } catch (Exception e) {
            ready = false; problem = "Current starter roster no longer matches the reloaded species data: " + e.getMessage();
            for (var player : server.getPlayerList().getPlayers()) if (sessions.get(player.getUUID()) != null) error(player, problem);
            sessions.clear(); viewedRosters.clear(); inspected.clear(); catalogues.clear();
            EasierStarter.LOGGER.error(problem, e);
        }
    }
    private void error(ServerPlayer player, String message) { message(player, "error", message); }
    private void message(ServerPlayer player, String status, String message) {
        var session = sessions.get(player.getUUID());
        StarterNetwork.state(player, new PickerState(status, message, session == null ? "" : session.id(), "", false, null, Map.of(), "", "", ""));
    }
}
