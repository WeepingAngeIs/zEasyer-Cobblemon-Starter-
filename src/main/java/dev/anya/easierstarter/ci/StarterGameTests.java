package dev.anya.easierstarter.ci;

import com.cobblemon.mod.common.Cobblemon;
import com.cobblemon.mod.common.api.events.CobblemonEvents;
import com.cobblemon.mod.common.api.events.starter.StarterChosenEvent;
import com.cobblemon.mod.common.pokemon.Pokemon;
import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.mojang.authlib.GameProfile;
import dev.anya.easierstarter.EasierStarter;
import dev.anya.easierstarter.StarterService;
import dev.anya.easierstarter.core.GrantLedger;
import dev.anya.easierstarter.core.Roster;
import dev.anya.easierstarter.core.RosterCodec;
import dev.anya.easierstarter.core.SessionGate;
import dev.anya.easierstarter.integration.CobblemonAdapter;
import dev.anya.easierstarter.network.PickerState;
import dev.anya.easierstarter.network.StarterNetwork;
import io.netty.buffer.Unpooled;
import io.netty.channel.embedded.EmbeddedChannel;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestAssertException;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.network.Connection;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.protocol.PacketFlow;
import net.minecraft.network.protocol.common.ClientboundCustomPayloadPacket;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.network.CommonListenerCookie;
import net.minecraft.server.players.ServerOpListEntry;
import net.minecraft.world.level.GameType;
import net.neoforged.neoforge.event.RegisterGameTestsEvent;
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate;
import net.neoforged.neoforge.network.registration.NetworkRegistry;

/**
 * Hosted-only tests on the real NeoForge/Cobblemon server. Connections are Netty
 * EmbeddedChannel fixtures, not physical clients or rendered gameplay. This
 * package and its structure are excluded from the distributed addon JAR.
 */
@PrefixGameTestTemplate(false)
public final class StarterGameTests {
    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();

    // The GameTest registry may instantiate the holder reflectively even for a static method.
    public StarterGameTests() {}

    public static void register(RegisterGameTestsEvent event) {
        if (Boolean.getBoolean("easierstarter.ci")) event.register(StarterGameTests.class);
    }

    /** One serial suite prevents tests which reload global roster state from racing each other. */
    @GameTest(templateNamespace = "easierstarter", template = "empty", batch = "easierstarter_runtime", timeoutTicks = 400)
    public static void starterServerPath(GameTestHelper helper) {
        RuntimeSuite suite = new RuntimeSuite(helper);
        try {
            suite.start();
        } catch (Throwable error) {
            suite.fail(error);
        }
    }

    private static final class RuntimeSuite {
        private final GameTestHelper helper;
        private final List<MockClient> clients = new ArrayList<>();
        private final List<String> checks = new ArrayList<>();
        private StarterService service;
        private byte[] originalConfig;
        private Roster originalRoster;
        private int assertions;
        private int mockNumber;
        private boolean cleaned;
        private boolean failed;

        private RuntimeSuite(GameTestHelper helper) { this.helper = helper; }

        void start() throws Exception {
            check(Boolean.getBoolean("easierstarter.ci"), "Explicit hosted CI property is present");
            service = EasierStarter.service();
            check(service != null && service.ready(), "Real starter service is ready after server startup");
            originalConfig = Files.readAllBytes(service.rosterStore().rosterPath());
            originalRoster = service.rosterStore().active().roster();
            verifySpeciesAndForms();
            verifyCodec();
            verifyOriginalHandlerAndEligibility();
            verifySourceFormsAndDuplicates();
            verifyEventLevelMutation();
            verifyReentrantInvalidation();
            verifyInheritedRandomChoice();
            verifyVisibleRandomChoice();
            verifyAdminPreview();
            verifyReloadAndRegionCaps();
            restoreRoster();
            queueConcurrentClicks();
        }

        private void verifySpeciesAndForms() throws Exception {
            check(originalRoster.regions().size() == 16, "Source has sixteen preserved groups");
            MockClient observer = client(false);
            int count = 0;
            for (Roster.Region region : originalRoster.regions()) {
                for (Roster.Entry entry : region.entries()) {
                    var description = CobblemonAdapter.describe(entry.properties());
                    var prepared = CobblemonAdapter.prepare(observer.player, entry.properties());
                    check(description.speciesId().equals(prepared.pokemon().getSpecies().getResourceIdentifier().toString()),
                            "Loaded source species resolves: " + entry.id());
                    check(prepared.pokemon().getLevel() == 10, "Source level remains ten: " + entry.id());
                    count++;
                }
            }
            check(count == 153, "All 153 source entries resolve through real Cobblemon registries");
            check(partyIds(observer.player).isEmpty(), "Preparing all descriptors does not add any Pokémon");
            check(!CobblemonAdapter.playerData(observer.player).getStarterSelected(), "Preparing models does not select a starter");
            var alolan = CobblemonAdapter.describe("Vulpix Alolan level=10");
            // Exact FormData names from the pinned 1.8.4 JAR species JSON differ
            // from the adjective used by its feature/aspect property.
            check(alolan.speciesId().equals("cobblemon:vulpix") && alolan.formName().equals("Alola")
                            && alolan.aspects().contains("alolan"),
                    "Source Alolan Vulpix must resolve to form Alola with aspect alolan; resolved " + alolan);
            var hisuian = CobblemonAdapter.describe("Zorua level=10 Hisuian");
            check(hisuian.speciesId().equals("cobblemon:zorua") && hisuian.formName().equals("Hisui")
                            && hisuian.aspects().contains("hisuian"),
                    "Source Hisuian Zorua must resolve to form Hisui with aspect hisuian; resolved " + hisuian);
            rejected(() -> CobblemonAdapter.describe("easierstarter_unknown_species level=10"), "Unknown species rejected");
            rejected(() -> CobblemonAdapter.describe("Vulpix form=unknown_form level=10"), "Unknown explicit form rejected");
            rejected(() -> CobblemonAdapter.describe("Vulpix UnknownForm level=10"), "Unknown bare form rejected");
            rejected(() -> CobblemonAdapter.describe("Pikachu Alolan level=10"), "Known regional form on incompatible species is rejected");
            checks.add("All 153 source properties resolve against Cobblemon 1.8.4 at level ten. Pinned species data and runtime descriptors agree: Vulpix form Alola/aspect alolan, Zorua form Hisui/aspect hisuian. Invalid species/forms are rejected.");
        }

        private void verifyCodec() {
            Roster.Region region = originalRoster.regions().getFirst();
            StarterNetwork.Request sent = new StarterNetwork.Request("INSPECT", UUID.randomUUID().toString(),
                    service.rosterStore().active().revision(), region.id(), region.entries().getLast().id(), UUID.randomUUID().toString());
            RegistryFriendlyByteBuf buffer = new RegistryFriendlyByteBuf(Unpooled.buffer(), helper.getLevel().registryAccess());
            try {
                StarterNetwork.Request.CODEC.encode(buffer, sent);
                StarterNetwork.Request decoded = StarterNetwork.Request.CODEC.decode(buffer);
                check(sent.equals(decoded), "Actual registered request codec preserves IDs, nonce and revision");
                check(buffer.readableBytes() == 0, "Request codec consumes exactly its encoded payload");
            } finally { buffer.release(); }
            checks.add("Real registered RegistryFriendlyByteBuf request codec round-trip passed; transport is simulated.");
        }

        private void verifyOriginalHandlerAndEligibility() throws Exception {
            MockClient legacy = client(false);
            Cobblemon.INSTANCE.getStarterHandler().chooseStarter(legacy.player, "Kanto", 0);
            check(partyIds(legacy.player).isEmpty(), "Legacy index-based starter handler grants nothing");
            check(!CobblemonAdapter.playerData(legacy.player).getStarterSelected(), "Legacy request leaves prior-pick flags unchanged");

            MockClient locked = client(false);
            CobblemonAdapter.playerData(locked.player).setStarterLocked(true);
            service.open(locked.player);
            check(service.sessions().get(locked.player.getUUID()) == null, "Locked player cannot open a grant session");
            check(CobblemonAdapter.playerData(locked.player).getStarterLocked(), "Locked flag remains intact");
            check(partyIds(locked.player).isEmpty(), "Locked player receives nothing");

            MockClient prior = client(false);
            Pokemon existing = CobblemonAdapter.parse("Eevee level=25").create(prior.player);
            check(Cobblemon.INSTANCE.getStorage().getParty(prior.player).add(existing), "Fresh prior-party fixture was inserted");
            var data = CobblemonAdapter.playerData(prior.player);
            data.setStarterSelected(true);
            data.setStarterUUID(existing.getUuid());
            List<UUID> before = partyIds(prior.player);
            service.open(prior.player);
            check(service.sessions().get(prior.player.getUUID()) == null, "Prior-picked player cannot open a grant session");
            check(before.equals(partyIds(prior.player)), "Prior-picked player's exact party UUIDs remain intact");
            check(data.getStarterSelected() && existing.getUuid().equals(data.getStarterUUID()), "Prior starter selection and UUID remain intact");

            MockClient uncertain = client(false);
            UUID uncertainPlayer = uncertain.player.getUUID();
            UUID reservedPokemon = UUID.randomUUID();
            service.ledger().reserve(uncertainPlayer, reservedPokemon, service.rosterStore().active().revision(), "pending-ci-entry");
            service.open(uncertain.player);
            check(service.sessions().get(uncertainPlayer) == null, "Uncertain pending reservation blocks a new grant session");
            check(partyIds(uncertain.player).isEmpty(), "Pending reservation alone never materializes a Pokémon");
            uncertain.close();
            MockClient retry = client(uncertainPlayer, false);
            service.open(retry.player);
            check(service.sessions().get(uncertainPlayer) == null, "Uncertain reservation stays blocked across simulated reconnect");
            check("PENDING".equals(service.ledger().read(uncertainPlayer).state()), "Reconnection does not clear uncertainty");
            checks.add("Prior-picked and locked players stay protected, their existing party UUIDs are preserved, and the original index-based handler cannot grant.");
            checks.add("A pending uncertain reservation blocks actual service entry before/after simulated reconnect without inventing a Pokémon.");
        }

        private void verifySourceFormsAndDuplicates() throws Exception {
            for (String id : List.of("alola-vulpix-alolan", "galar-zorua-hisuian")) {
                Roster.Region region = originalRoster.regions().stream()
                        .filter(r -> r.entries().stream().anyMatch(e -> e.id().equals(id))).findFirst().orElseThrow();
                Roster.Entry entry = region.entries().stream().filter(e -> e.id().equals(id)).findFirst().orElseThrow();
                MockClient actor = client(false);
                StarterNetwork.Request choose = inspect(actor, region, entry);
                PickerState preview = actor.lastOffer;
                service.request(actor.player, choose);
                verifyGranted(actor, entry, preview);
                UUID granted = CobblemonAdapter.playerData(actor.player).getStarterUUID();
                for (int attempt = 0; attempt < 25; attempt++) service.request(actor.player, choose);
                check(partyIds(actor.player).equals(List.of(granted)), "Twenty-five duplicate confirmations produce no second Pokémon: " + id);
                check("COMMITTED".equals(service.ledger().read(actor.player.getUUID()).state()), "Durable receipt committed: " + id);
                UUID playerUuid = actor.player.getUUID();
                actor.close();
                MockClient reconnected = client(playerUuid, false);
                check(service.sessions().get(playerUuid) == null, "Disconnect removes the old picker session");
                service.request(reconnected.player, choose);
                service.open(reconnected.player);
                check(partyIds(reconnected.player).equals(List.of(granted)), "Simulated reconnect retains the exact granted Pokémon UUID");
                check(CobblemonAdapter.playerData(reconnected.player).getStarterSelected(), "Prior-pick marker persists across simulated reconnect");
                check(new GrantLedger(helper.getLevel().getServer().getWorldPath(net.minecraft.world.level.storage.LevelResource.ROOT)
                        .resolve("data/easierstarter/claims")).blocked(playerUuid), "Recreated journal remains blocked after reconnect");
            }
            checks.add("Actual Alolan Vulpix and Hisuian Zorua grants match the inspected species, form, level and stable aspects; shiny/alpha chance outcomes are excluded from aspect equality because they roll at confirmation. Duplicate confirmations and simulated reconnect keep one exact UUID.");
        }

        private void verifyInheritedRandomChoice() throws Exception {
            Roster.Region paldea = originalRoster.regions().getLast();
            check(paldea.name().equals("Paldea") && paldea.randomStarter(), "Inherited Paldea random-starter option is enabled");
            MockClient actor = client(false);
            service.open(actor.player);
            SessionGate.Session session = service.sessions().get(actor.player.getUUID());
            check(session != null, "Random-choice player opens a session");
            service.request(actor.player, request("RANDOM", session, paldea.id(), "__random__"));
            actor.capture();
            check(actor.lastOffer != null && "__random__".equals(actor.lastOffer.inspectedEntryId()), "Random request is explicitly marked as a surprise choice");
            check(partyIds(actor.player).isEmpty(), "Requesting a random preview does not grant");
            StarterNetwork.Request choose = new StarterNetwork.Request("CHOOSE", session.id(), session.revision(),
                    paldea.id(), "__random__", actor.lastOffer.inspectionToken());
            service.request(actor.player, choose);
            UUID delivered = CobblemonAdapter.playerData(actor.player).getStarterUUID();
            check(delivered != null && partyIds(actor.player).equals(List.of(delivered)), "Confirmed surprise grants exactly one Pokémon");
            String chosenEntry = service.ledger().read(actor.player.getUUID()).entryId();
            check(originalRoster.regions().stream().flatMap(r -> r.entries().stream()).anyMatch(e -> e.id().equals(chosenEntry)),
                    "Surprise receipt identifies one entry from the preserved complete roster");
            service.request(actor.player, choose);
            check(partyIds(actor.player).equals(List.of(delivered)), "Repeated surprise confirmation cannot roll a second grant");
            checks.add("Inherited Paldea surprise option grants one entry from the preserved roster only after explicit confirmation and rejects a repeated confirmation.");
        }

        private void verifyVisibleRandomChoice() throws Exception {
            Roster.Region startingRegion = originalRoster.regions().getFirst();
            check(!startingRegion.randomStarter(), "New visible Random can be tested without changing the source surprise flag");
            String sourceBefore = RosterCodec.encode(service.rosterStore().active().roster());
            MockClient actor = client(false);
            service.open(actor.player);
            var session = service.sessions().get(actor.player.getUUID());
            service.request(actor.player, request("RANDOM_PICK", session, startingRegion.id(), ""));
            actor.capture();
            PickerState offer = actor.lastOffer;
            check(offer != null && "random_offer".equals(offer.status()), "Random has an explicit response kind distinct from older inspection replies");
            check(!offer.inspectedEntryId().isBlank() && !"__random__".equals(offer.inspectedEntryId()), "Random reveals a concrete stable entry before confirmation");
            check(offer.inspectedEntryId().equals(offer.suggestedEntryId()) && !offer.inspectionToken().isBlank(), "Random result and inspected candidate agree");
            PickerState.EntryView view = offer.entries().get(offer.inspectedEntryId());
            check(view != null, "Random result has a server-authored species/form descriptor");
            Roster.Region region = originalRoster.regions().stream().filter(r -> r.id().equals(view.regionId())).findFirst().orElseThrow();
            Roster.Entry entry = region.entries().stream().filter(e -> e.id().equals(view.id())).findFirst().orElseThrow();
            check(partyIds(actor.player).isEmpty() && !service.ledger().blocked(actor.player.getUUID()), "Random browsing does not grant or reserve");
            check(!CobblemonAdapter.playerData(actor.player).getStarterSelected(), "Random browsing does not consume starter eligibility");
            var choose = new StarterNetwork.Request("CHOOSE", session.id(), session.revision(), region.id(), entry.id(), offer.inspectionToken());
            service.request(actor.player, choose);
            verifyGranted(actor, entry, offer);
            check(service.ledger().read(actor.player.getUUID()).entryId().equals(entry.id()), "Receipt identifies the visible random entry without rerolling");
            UUID delivered = CobblemonAdapter.playerData(actor.player).getStarterUUID();
            check(delivered.toString().equals(offer.inspectionToken()), "Confirmation delivers the same prepared random candidate identity");
            service.request(actor.player, choose);
            check(partyIds(actor.player).equals(List.of(delivered)), "Duplicate random confirmation cannot grant twice");
            UUID actorId = actor.player.getUUID();
            actor.close();
            MockClient reconnect = client(actorId, false);
            service.request(reconnect.player, choose);
            check(partyIds(reconnect.player).equals(List.of(delivered)), "Random selection receipt survives a simulated reconnect");

            MockClient locked = client(false);
            service.open(locked.player);
            var lockedSession = service.sessions().get(locked.player.getUUID());
            CobblemonAdapter.playerData(locked.player).setStarterLocked(true);
            service.request(locked.player, request("RANDOM_PICK", lockedSession, startingRegion.id(), ""));
            locked.capture();
            check(locked.lastOffer.inspectedEntryId().isBlank(), "Random rechecks eligibility after a player becomes locked");
            check(partyIds(locked.player).isEmpty() && !service.ledger().blocked(locked.player.getUUID()), "Locked random request does not prepare a grant");

            MockClient preview = client(true);
            service.preview(preview.player.createCommandSourceStack());
            var previewSession = service.sessions().get(preview.player.getUUID());
            service.request(preview.player, request("RANDOM_PICK", previewSession, startingRegion.id(), ""));
            preview.capture();
            check(preview.lastOffer.preview() && preview.lastOffer.inspectedEntryId().isBlank(), "Forged Random in an admin preview cannot create a grant candidate");
            check(partyIds(preview.player).isEmpty() && !service.ledger().blocked(preview.player.getUUID()), "Admin preview Random does not alter party or receipts");
            check(sourceBefore.equals(RosterCodec.encode(service.rosterStore().active().roster())), "Visible Random preserves the complete source roster and behavior flags");
            checks.add("Visible Random reveals a concrete current-roster candidate without selecting, reserving or granting; confirmation delivers that same identity/species/form/level once, duplicate and simulated reconnect replays fail, locked and preview sessions are denied, and source flags remain unchanged.");
        }

        /** Event customization must not silently change the level shown in the inspected choice. */
        private void verifyEventLevelMutation() throws Exception {
            Roster.Region region = originalRoster.regions().getFirst();
            Roster.Entry entry = region.entries().getLast();
            MockClient actor = client(false);
            StarterNetwork.Request choose = inspect(actor, region, entry);
            UUID actorId = actor.player.getUUID();
            int previewLevel = actor.lastOffer.entries().get(entry.id()).level();
            var data = CobblemonAdapter.playerData(actor.player);
            boolean promptedBefore = data.getStarterPrompted(), selectedBefore = data.getStarterSelected(), lockedBefore = data.getStarterLocked();
            UUID starterBefore = data.getStarterUUID();
            List<UUID> partyBefore = partyIds(actor.player);
            int[] observedEvents = {0};
            UUID[] changedCandidate = {null};
            var subscription = CobblemonEvents.STARTER_CHOSEN.subscribe(
                    (java.util.function.Consumer<StarterChosenEvent>) event -> {
                        if (!event.getPlayer().getUUID().equals(actorId)) return;
                        observedEvents[0]++;
                        changedCandidate[0] = event.getPokemon().getUuid();
                        event.getPokemon().setLevel(previewLevel + 1);
                    });
            try {
                service.request(actor.player, choose);
                check(observedEvents[0] == 1 && changedCandidate[0] != null,
                        "Real scoped STARTER_CHOSEN listener changed the inspected candidate level");
                check(partyBefore.equals(partyIds(actor.player))
                                && !CobblemonAdapter.containsOwnedPokemon(actor.player, changedCandidate[0]),
                        "Event level mutation inserts no Pokémon into party or PC");
                check(promptedBefore == data.getStarterPrompted() && selectedBefore == data.getStarterSelected()
                                && lockedBefore == data.getStarterLocked() && java.util.Objects.equals(starterBefore, data.getStarterUUID()),
                        "Rejected event level mutation preserves every starter flag and UUID");
                check(!service.ledger().blocked(actorId), "Event level mutation is rejected before a grant receipt is reserved");
                service.request(actor.player, choose);
                check(observedEvents[0] == 1 && partyBefore.equals(partyIds(actor.player))
                                && !service.ledger().blocked(actorId),
                        "Replayed confirmation cannot reuse the level-mutated candidate or reserve a receipt");
            } finally {
                CobblemonEvents.STARTER_CHOSEN.unsubscribe(subscription);
            }
            MockClient control = client(false);
            StarterNetwork.Request fresh = inspect(control, region, entry);
            PickerState inspected = control.lastOffer;
            service.request(control.player, fresh);
            verifyGranted(control, entry, inspected);
            checks.add("A scoped real STARTER_CHOSEN listener changes the candidate level: confirmation and replay grant nothing, create no receipt, preserve starter state, and a normal control still grants the inspected level after listener cleanup.");
        }

        /** A synchronous starter listener can invalidate a request after its first authorization. */
        private void verifyReentrantInvalidation() throws Exception {
            Roster.Region region = originalRoster.regions().getFirst();
            Roster.Entry entry = region.entries().getLast();
            for (boolean changeRoster : List.of(false, true)) {
                MockClient actor = client(false);
                StarterNetwork.Request obsolete = inspect(actor, region, entry);
                UUID actorId = actor.player.getUUID();
                int[] observedEvents = {0};
                boolean[] invalidated = {false};
                var subscription = CobblemonEvents.STARTER_CHOSEN.subscribe(
                        (java.util.function.Consumer<StarterChosenEvent>) event -> {
                            if (!event.getPlayer().getUUID().equals(actorId)) return;
                            observedEvents[0]++;
                            if (changeRoster) {
                                try {
                                    Files.writeString(service.rosterStore().rosterPath(), RosterCodec.encode(sizedRoster(16)));
                                    invalidated[0] = service.reload(helper.getLevel().getServer().createCommandSourceStack()) == 1;
                                } catch (IOException failure) {
                                    throw new java.io.UncheckedIOException(failure);
                                }
                            } else {
                                // Same revision, different server-owned nonce: models a
                                // reentrant open/preview command without modifying a player.
                                service.sessions().open(actorId, service.rosterStore().active().revision(), false);
                                invalidated[0] = true;
                            }
                        });
                try {
                    service.request(actor.player, obsolete);
                    check(observedEvents[0] == 1, "Real STARTER_CHOSEN listener ran exactly once for scoped reentrancy fixture");
                    check(invalidated[0], "Starter event invalidated " + (changeRoster ? "the active roster" : "the session nonce"));
                    check(partyIds(actor.player).isEmpty(), "Request invalidated inside starter event grants no Pokémon");
                    var data = CobblemonAdapter.playerData(actor.player);
                    check(!data.getStarterSelected() && data.getStarterUUID() == null,
                            "Reentrant invalidation leaves starter selection and UUID unchanged");
                    check(!service.ledger().blocked(actorId), "Reentrant invalidation is rejected before durable reservation");
                    service.request(actor.player, obsolete);
                    check(partyIds(actor.player).isEmpty() && observedEvents[0] == 1,
                            "Replay of invalidated request cannot fire the starter event or grant again");
                } finally {
                    CobblemonEvents.STARTER_CHOSEN.unsubscribe(subscription);
                    if (changeRoster) restoreRoster();
                }
            }
            MockClient control = client(false);
            StarterNetwork.Request fresh = inspect(control, region, entry);
            PickerState inspected = control.lastOffer;
            service.request(control.player, fresh);
            verifyGranted(control, entry, inspected);
            checks.add("A real STARTER_CHOSEN listener invalidates the session nonce or reloads the roster during confirmation: both requests are rejected before journal/storage changes, replay stays blocked, and a paired normal grant succeeds after listener cleanup.");
        }

        private void verifyAdminPreview() throws Exception {
            MockClient nonAdmin = client(false);
            check(!nonAdmin.player.hasPermissions(2) && !nonAdmin.player.createCommandSourceStack().hasPermission(2),
                    "Non-operator fixture has no level-two player or command-source permission");
            check(service.preview(nonAdmin.player.createCommandSourceStack()) == 0, "Non-operator preview denied");
            check(service.sessions().get(nonAdmin.player.getUUID()) == null, "Denied preview creates no session");
            check(service.reload(nonAdmin.player.createCommandSourceStack()) == 0, "Non-operator reload denied");

            for (boolean alreadyPicked : List.of(false, true)) {
                MockClient admin = client(true);
                check(admin.player.hasPermissions(2) && admin.player.createCommandSourceStack().hasPermission(2),
                        "Operator fixture has real level-two player and command-source permission");
                var data = CobblemonAdapter.playerData(admin.player);
                if (alreadyPicked) {
                    Pokemon old = CobblemonAdapter.parse("Eevee level=25").create(admin.player);
                    check(Cobblemon.INSTANCE.getStorage().getParty(admin.player).add(old), "Prior-picked administrator fixture inserted");
                    data.setStarterSelected(true);
                    data.setStarterUUID(old.getUuid());
                }
                boolean promptedBefore = data.getStarterPrompted(), selectedBefore = data.getStarterSelected(), lockedBefore = data.getStarterLocked();
                UUID starterBefore = data.getStarterUUID();
                List<UUID> partyBefore = partyIds(admin.player);
                String revisionBefore = service.rosterStore().active().revision();
                check(service.preview(admin.player.createCommandSourceStack()) == 1, "Operator candidate preview opens");
                SessionGate.Session session = service.sessions().get(admin.player.getUUID());
                check(session != null && session.preview(), "Server marks the session preview-only");
                Roster.Region region = originalRoster.regions().getFirst();
                Roster.Entry entry = region.entries().getLast();
                service.request(admin.player, request("INSPECT", session, region.id(), entry.id()));
                admin.capture();
                check(admin.lastOffer != null && entry.id().equals(admin.lastOffer.inspectedEntryId()), "Operator can inspect without eligibility reset");
                service.request(admin.player, new StarterNetwork.Request("CHOOSE", session.id(), session.revision(),
                        region.id(), entry.id(), admin.lastOffer.inspectionToken()));
                check(partyBefore.equals(partyIds(admin.player)), "Admin preview and confirmation attempt do not change party UUIDs");
                check(promptedBefore == data.getStarterPrompted() && selectedBefore == data.getStarterSelected()
                        && lockedBefore == data.getStarterLocked() && java.util.Objects.equals(starterBefore, data.getStarterUUID()),
                        "Admin preview does not alter any starter flags or UUID");
                check(revisionBefore.equals(service.rosterStore().active().revision()), "Candidate preview does not activate roster");
                check(!service.ledger().blocked(admin.player.getUUID()), "Preview does not reserve or grant a Pokémon");
            }
            checks.add("Operator preview works before/after a prior pick without changing party, prompt/pick/lock flags, UUID, active revision or journal; non-operator preview/reload denied.");
        }

        private void verifyReloadAndRegionCaps() throws Exception {
            var source = helper.getLevel().getServer().createCommandSourceStack();
            for (int count : List.of(15, 16, 20)) {
                Roster candidate = sizedRoster(count);
                Files.writeString(service.rosterStore().rosterPath(), RosterCodec.encode(candidate));
                check(service.reload(source) == 1, "Valid " + count + "-slot roster reloads on the real server");
                check(service.rosterStore().active().roster().regions().getFirst().entries().size() == count, "Server activates exact requested slot count");
                MockClient actor = client(false);
                Roster.Region region = candidate.regions().getFirst();
                Roster.Entry last = region.entries().getLast();
                StarterNetwork.Request choose = inspect(actor, region, last);
                PickerState preview = actor.lastOffer;
                service.request(actor.player, choose);
                verifyGranted(actor, last, preview);
            }

            String goodRevision = service.rosterStore().active().revision();
            byte[] fallback = Files.readAllBytes(service.rosterStore().lastKnownGoodPath());
            JsonObject bad = JsonParser.parseString(RosterCodec.encode(sizedRoster(20))).getAsJsonObject();
            JsonObject twentyFirst = new JsonObject();
            twentyFirst.addProperty("id", "ci-entry-21");
            twentyFirst.addProperty("properties", "Eevee level=10");
            bad.getAsJsonArray("regions").get(0).getAsJsonObject().getAsJsonArray("entries").add(twentyFirst);
            String invalid = GSON.toJson(bad);
            Files.writeString(service.rosterStore().rosterPath(), invalid);
            check(service.reload(source) == 0, "Twenty-one slots rejected through real admin reload path");
            check(goodRevision.equals(service.rosterStore().active().revision()), "Invalid reload retains active revision");
            check(java.util.Arrays.equals(fallback, Files.readAllBytes(service.rosterStore().lastKnownGoodPath())), "Invalid reload preserves exact last-known-good bytes");
            check(invalid.equals(Files.readString(service.rosterStore().rosterPath())), "Invalid edited file remains available for correction");

            Files.writeString(service.rosterStore().rosterPath(), RosterCodec.encode(sizedRoster(20)));
            check(service.reload(source) == 1, "Restore valid twenty-slot candidate");
            MockClient stale = client(false);
            Roster.Region oldRegion = service.rosterStore().active().roster().regions().getFirst();
            StarterNetwork.Request obsolete = inspect(stale, oldRegion, oldRegion.entries().getLast());
            MockClient staleRandom = client(false);
            service.open(staleRandom.player);
            var randomSession = service.sessions().get(staleRandom.player.getUUID());
            service.request(staleRandom.player, request("RANDOM_PICK", randomSession, oldRegion.id(), ""));
            staleRandom.capture();
            var oldRandom = staleRandom.lastOffer;
            var randomView = oldRandom.entries().get(oldRandom.inspectedEntryId());
            check(randomView != null, "Random result is visible before the reload");
            var obsoleteRandom = new StarterNetwork.Request("CHOOSE", randomSession.id(), randomSession.revision(), randomView.regionId(), randomView.id(), oldRandom.inspectionToken());
            Files.writeString(service.rosterStore().rosterPath(), RosterCodec.encode(sizedRoster(16)));
            check(service.reload(source) == 1, "Roster reloads while picker is open");
            service.request(stale.player, obsolete);
            check(partyIds(stale.player).isEmpty(), "Old nonce and revision grant nothing after reload");
            check(!service.ledger().blocked(stale.player.getUUID()), "Stale selection creates no reservation");
            check(!obsolete.sessionId().equals(service.sessions().get(stale.player.getUUID()).id()), "Reload issues a fresh nonce");
            service.request(staleRandom.player, obsoleteRandom);
            check(partyIds(staleRandom.player).isEmpty() && !service.ledger().blocked(staleRandom.player.getUUID()), "Random candidate shown before reload cannot grant after reload");
            checks.add("Real admin reload supports 15/16/20 entries and last-entry INSPECT/CHOOSE; 21 is rejected with unchanged active/fallback data; reload invalidates open selection.");
        }

        private void queueConcurrentClicks() throws Exception {
            MockClient actor = client(false);
            Roster.Region region = originalRoster.regions().getFirst();
            Roster.Entry last = region.entries().getLast();
            StarterNetwork.Request choose = inspect(actor, region, last);
            PickerState preview = actor.lastOffer;
            // Multiple independently scheduled tasks arrive in the same server tick.
            // This exercises Minecraft's serialized request path; JUnit separately
            // exercises true simultaneous journal reservation on worker threads.
            for (int i = 0; i < 25; i++) helper.runAfterDelay(1, () -> {
                if (failed) return;
                try { service.request(actor.player, choose); }
                catch (Throwable error) { fail(error); }
            });
            helper.runAfterDelay(3, () -> {
                if (failed) return;
                try {
                    verifyGranted(actor, last, preview);
                    check(partyIds(actor.player).size() == 1, "Twenty-five queued requests in one server tick grant exactly once");
                    checks.add("Twenty-five same-tick queued confirmations run through the actual server service and leave one Pokémon; network arrival itself is simulated.");
                    cleanup();
                    writeEvidence(true, "");
                    EasierStarter.LOGGER.info("EASIER_STARTER_RUNTIME_PASSED: {} assertions; {} checks", assertions, checks.size());
                    helper.succeed();
                } catch (Throwable error) { fail(error); }
            });
        }

        private StarterNetwork.Request inspect(MockClient client, Roster.Region region, Roster.Entry entry) {
            client.capture();
            service.request(client.player, new StarterNetwork.Request("OPEN", "", "", "", ""));
            SessionGate.Session session = service.sessions().get(client.player.getUUID());
            check(session != null && !session.preview(), "Eligible player opens a normal picker session");
            StarterNetwork.Request choose = request("CHOOSE", session, region.id(), entry.id());
            service.request(client.player, choose);
            check(partyIds(client.player).isEmpty(), "Confirmation without inspection grants nothing");
            service.request(client.player, request("INSPECT", session, region.id(), entry.id()));
            client.capture();
            check(client.lastOffer != null && entry.id().equals(client.lastOffer.inspectedEntryId()), "Inspect acknowledges exact stable entry ID");
            check(client.lastOffer.entries().containsKey(entry.id()), "Inspected state contains selected entry descriptor");
            service.request(client.player, choose);
            check(partyIds(client.player).isEmpty(), "Confirmation without matching inspected-candidate token grants nothing");
            return new StarterNetwork.Request("CHOOSE", session.id(), session.revision(), region.id(), entry.id(),
                    client.lastOffer.inspectionToken());
        }

        private void verifyGranted(MockClient actor, Roster.Entry entry, PickerState inspected) {
            var data = CobblemonAdapter.playerData(actor.player);
            check(data.getStarterSelected() && data.getStarterUUID() != null, "Successful choice marks the starter exactly once: " + entry.id());
            check(partyIds(actor.player).equals(List.of(data.getStarterUUID())), "Party contains only the granted UUID: " + entry.id());
            Pokemon pokemon = Cobblemon.INSTANCE.getStorage().getParty(actor.player).get(data.getStarterUUID());
            check(pokemon != null, "Granted UUID resolves to the actual stored Pokémon");
            PickerState.EntryView expected = inspected.entries().get(entry.id());
            check(expected.speciesId().equals(pokemon.getSpecies().getResourceIdentifier().toString()), "Granted species equals inspected species");
            check(expected.formName().equals(pokemon.getForm().getName()), "Granted form equals inspected form");
            check(expected.level() == pokemon.getLevel(), "Granted level equals inspected level");
            check(stableAspects(expected.aspects()).equals(stableAspects(pokemon.getAspects())),
                    "Granted stable aspects equal inspected aspects; deferred shiny/alpha rolls are permitted");
        }

        private Set<String> stableAspects(Set<String> aspects) {
            return aspects.stream().filter(aspect -> !aspect.equals("shiny") && !aspect.equals("alpha"))
                    .collect(java.util.stream.Collectors.toUnmodifiableSet());
        }

        private Roster sizedRoster(int count) {
            List<Roster.Entry> entries = new ArrayList<>();
            List<Roster.Entry> reference = originalRoster.regions().getFirst().entries();
            for (int i = 0; i < count; i++) {
                String properties = i < reference.size() ? reference.get(i).properties() : "Vulpix Alolan level=10";
                entries.add(new Roster.Entry("ci-entry-" + (i + 1), properties));
            }
            return new Roster(1, true, true, true,
                    List.of(new Roster.Region("ci-region", "CI Region", -110, "CI Region", entries, false)));
        }

        private MockClient client(boolean admin) throws Exception { return client(UUID.randomUUID(), admin); }
        private MockClient client(UUID id, boolean admin) throws Exception {
            MockClient client = new MockClient(this, id, "ecs-ci-" + (++mockNumber), admin);
            clients.add(client);
            return client;
        }

        private List<UUID> partyIds(ServerPlayer player) {
            List<UUID> result = new ArrayList<>();
            for (Pokemon pokemon : Cobblemon.INSTANCE.getStorage().getParty(player)) result.add(pokemon.getUuid());
            return List.copyOf(result);
        }

        private void restoreRoster() throws IOException {
            if (originalConfig != null) {
                Files.write(service.rosterStore().rosterPath(), originalConfig);
                if (service.reload(helper.getLevel().getServer().createCommandSourceStack()) != 1)
                    throw new IOException("Could not restore the original CI roster after runtime tests");
            }
        }

        private void cleanup() throws Exception {
            if (cleaned) return;
            cleaned = true;
            Exception failure = null;
            for (MockClient client : clients) {
                try { client.close(); }
                catch (Exception e) { if (failure == null) failure = e; else failure.addSuppressed(e); }
            }
            try { if (service != null) restoreRoster(); }
            catch (Exception e) { if (failure == null) failure = e; else failure.addSuppressed(e); }
            if (failure != null) throw failure;
        }

        private void check(boolean condition, String description) {
            assertions++;
            if (!condition) throw new GameTestAssertException(description);
        }

        private void rejected(Runnable operation, String description) {
            boolean rejected = false;
            try { operation.run(); }
            catch (IllegalArgumentException expected) { rejected = true; }
            check(rejected, description);
        }

        void fail(Throwable error) {
            failed = true;
            EasierStarter.LOGGER.error("EASIER_STARTER_RUNTIME_FAILED", error);
            try { cleanup(); } catch (Throwable cleanup) { error.addSuppressed(cleanup); }
            try { writeEvidence(false, error.toString()); } catch (IOException output) { error.addSuppressed(output); }
            throw new GameTestAssertException(error.toString());
        }

        private void writeEvidence(boolean passed, String failure) throws IOException {
            Map<String, Object> result = new LinkedHashMap<>();
            result.put("passed", passed);
            result.put("minecraft", "1.21.1");
            result.put("neoforge", "21.1.249");
            result.put("cobblemon", "1.8.4");
            result.put("mode", "Actual NeoForge/Cobblemon server, simulated connected players and Netty transport; no rendered client or human gameplay");
            result.put("appearanceComparison", "Species, form, level, gender and other stable aspects are compared exactly. Shiny/alpha chance outcomes are deferred until confirmation and excluded from exact aspect equality.");
            result.put("assertions", assertions);
            result.put("checks", checks);
            result.put("failure", failure);
            result.put("sourceConfigSha256", "591835a82ae1bfdc72ef8e07292eae6ea82cd9cd2c2f5971bc41263907d24e6d");
            Files.writeString(Path.of("easierstarter-runtime-evidence.json"), GSON.toJson(result) + "\n", StandardCharsets.UTF_8);
        }
    }

    private static StarterNetwork.Request request(String action, SessionGate.Session session, String region, String entry) {
        return new StarterNetwork.Request(action, session.id(), session.revision(), region, entry);
    }

    private static final class MockClient implements AutoCloseable {
        private final RuntimeSuite suite;
        private final EmbeddedChannel channel;
        private final boolean admin;
        final ServerPlayer player;
        PickerState lastOffer;
        private boolean closed;

        MockClient(RuntimeSuite suite, UUID id, String name, boolean admin) {
            this.suite = suite;
            this.admin = admin;
            var level = suite.helper.getLevel();
            var server = level.getServer();
            var cookie = CommonListenerCookie.createInitial(new GameProfile(id, name), false);
            player = new ServerPlayer(server, level, cookie.gameProfile(), cookie.clientInformation());
            Connection connection = new Connection(PacketFlow.SERVERBOUND) {
                @Override public boolean isMemoryConnection() { return true; }
            };
            channel = new EmbeddedChannel(connection);
            // Official NeoForge 21.1.249 GameTest facility declares the channels
            // negotiated. It does not fake a real client handshake or rendering.
            NetworkRegistry.configureMockConnection(connection);
            server.getPlayerList().placeNewPlayer(connection, player, cookie);
            player.setGameMode(GameType.SURVIVAL);
            if (admin) {
                // Vanilla 1.21.1 GameTestServer returns zero for its default op
                // level, which PlayerList.op() would copy. Use a real level-two
                // entry so both command and subsequent packet checks see it.
                server.getPlayerList().getOps().add(new ServerOpListEntry(player.getGameProfile(), 2, false));
                server.getPlayerList().sendPlayerPermissionLevel(player);
            }
            capture();
        }

        void capture() {
            channel.runPendingTasks();
            Object outbound;
            while ((outbound = channel.readOutbound()) != null) {
                try {
                    if (outbound instanceof ClientboundCustomPayloadPacket packet
                            && packet.payload() instanceof StarterNetwork.State state) {
                        PickerState parsed = GSON.fromJson(state.json(), PickerState.class);
                        if ("offer".equals(parsed.status()) || "random_offer".equals(parsed.status())) lastOffer = parsed;
                    }
                } finally { io.netty.util.ReferenceCountUtil.release(outbound); }
            }
        }

        @Override public void close() {
            if (closed) return;
            closed = true;
            suite.service.disconnect(player);
            if (admin) player.getServer().getPlayerList().deop(player.getGameProfile());
            player.getServer().getPlayerList().remove(player);
            channel.finishAndReleaseAll();
        }
    }
}
