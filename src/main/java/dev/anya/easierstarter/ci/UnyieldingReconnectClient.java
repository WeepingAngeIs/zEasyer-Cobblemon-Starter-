package dev.anya.easierstarter.ci;

import com.cobblemon.mod.common.client.CobblemonClient;
import com.cobblemon.mod.common.client.gui.toast.CobblemonToast;
import com.cobblemon.mod.common.pokemon.Pokemon;
import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.mojang.blaze3d.platform.NativeImage;
import dev.anya.easierstarter.EasierStarter;
import dev.anya.easierstarter.client.PickerScreen;
import dev.anya.easierstarter.core.Roster;
import dev.anya.easierstarter.core.RosterCodec;
import dev.anya.easierstarter.network.PickerState;
import dev.anya.easierstarter.network.StarterNetwork;
import dev.anya.easierstarter.ui.PickerLayout;
import java.lang.reflect.Field;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.List;
import java.util.Objects;
import java.util.function.Consumer;
import net.minecraft.client.Minecraft;
import net.minecraft.client.Screenshot;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.components.toasts.Toast;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.util.FormattedCharSequence;
import net.neoforged.neoforge.client.event.ClientTickEvent;
import net.neoforged.neoforge.client.event.RenderFrameEvent;
import net.neoforged.neoforge.common.NeoForge;
import org.lwjgl.glfw.GLFW;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** Focused real connections with the unchanged packaged beta.2 and its full bundled roster. */
public final class UnyieldingReconnectClient {
    private static final Logger LOGGER = LoggerFactory.getLogger("easierstarter/roster-reconnect");
    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();
    private static final JsonObject RESULT = new JsonObject();
    private static final JsonArray CAPTURES = new JsonArray();
    private static final JsonArray MESSAGES = new JsonArray();
    private static final JsonArray CLICK_HITS = new JsonArray();
    private static final JsonArray KEY_INPUTS = new JsonArray();
    private static final JsonArray NATIVE_MOUSE_INPUTS = new JsonArray();
    private static final String SCALE3 = "scale3-confirm";
    private static final boolean CLEARANCE = "1".equals(System.getenv("EASIER_STARTER_CONFIRMATION_CLEARANCE"));
    private static final boolean COMPACT = "1".equals(System.getenv("EASIER_STARTER_COMPACT_CHOICE"));
    private static final boolean COMPACT_CLEARANCE = "1".equals(System.getenv("EASIER_STARTER_COMPACT_CLEARANCE"));
    private static final boolean BETA4_MOUSE = "1".equals(System.getenv("EASIER_STARTER_BETA4_MOUSE"));
    private static final boolean BETA4_REJOIN = "1".equals(System.getenv("EASIER_STARTER_BETA4_REJOIN"));
    private static final boolean BETA4_RANDOM = "1".equals(System.getenv("EASIER_STARTER_BETA4_RANDOM"));
    private static final boolean BETA4_BACK = "1".equals(System.getenv("EASIER_STARTER_BETA4_BACK"));
    private static final boolean BETA4_NATIVE = BETA4_MOUSE || BETA4_REJOIN || BETA4_RANDOM || BETA4_BACK;
    private static PickerState cancelledState;
    private static PickerState.EntryView cancelledView;
    private static PickerState nativeRandomOffer;
    private static int nativeRandomOffers;
    private static int nativeMouseSequence;
    private static JsonObject nativeMousePending;
    private static boolean nativeRejoinRequested;
    private static int offersAfterRejoin;
    private static long rejoinObservedNanos;
    private static String phase;
    private static Path output;
    private static Path privateState;
    private static Roster expectedRoster;
    private static Stage stage = Stage.WAIT_JOIN;
    private static Stage afterCapture;
    private static long startedNanos;
    private static long joinedNanos;
    private static long ticks;
    private static long frames;
    private static long stageTick;
    private static long stageFrame;
    private static int errors;
    private static int successes;
    private static int errorBaseline;
    private static boolean finished;
    private static String captureName;
    private static String captureScenario;
    private static boolean capturePicker;
    private static PickerState confirmedState;
    private static PickerState.EntryView confirmedView;

    private UnyieldingReconnectClient() {}

    public static void initialize() {
        phase = System.getenv("EASIER_STARTER_RECONNECT_PHASE");
        require(List.of("before-pick", "choose", "reconnect", "restart", SCALE3, "compact-choice").contains(phase), "Unknown focused client phase");
        require(!COMPACT || "compact-choice".equals(phase) && !CLEARANCE, "Compact choice fixture mode is ambiguous");
        require(!COMPACT_CLEARANCE || COMPACT, "Compact clearance requires the compact fixture");
        require(!BETA4_NATIVE || phase.equals(SCALE3) && !COMPACT && !CLEARANCE,
                "Beta.4 native input scope must run alone in the existing fixture");
        require(!BETA4_REJOIN || !BETA4_MOUSE, "Native rejoin must not repeat the mouse layout scope");
        require(!BETA4_RANDOM || !BETA4_REJOIN && !BETA4_MOUSE, "Native Random must run as its own focused scope");
        require(!BETA4_BACK || !BETA4_RANDOM && !BETA4_REJOIN && !BETA4_MOUSE,
                "Native Back and reselection must run as its own focused scope");
        output = Path.of(System.getenv("EASIER_STARTER_RECONNECT_EVIDENCE")).resolve(phase);
        privateState = Path.of(System.getenv("EASIER_STARTER_RECONNECT_PRIVATE"));
        startedNanos = System.nanoTime();
        RESULT.addProperty("phase", phase);
        RESULT.addProperty("scope", BETA4_BACK
                ? "Exact unchanged beta.4; native confirmation Back returns without a grant, then native selection and confirmation grants only the different starter"
                : BETA4_RANDOM
                ? "Exact unchanged beta.4; one ordinary native Random click, visible offered starter, Confirm and Confirm choice; same inspected Pokemon granted once from the supplied bundled roster"
                : BETA4_REJOIN
                ? "Exact unchanged beta.4; one normal native starter grant, native Disconnect and Direct Connection rejoin in the same client process and dedicated server; preserve one starter with no second claim UI"
                : BETA4_MOUSE
                ? "Unchanged packaged beta.4; actual 1280x720 GUI-scale-3 client and dedicated server; native X11 XTEST mouse selection, opening confirmation, and final confirmation"
                : COMPACT
                ? (COMPACT_CLEARANCE ? "Exact new packaged beta.4; " : "Unchanged packaged beta.3; ")
                    + "actual 640x480 GUI-scale-2 client, native window resize, normal Cubone choice using Screen.keyPressed Right/Enter/Tab/Enter over real loopback TCP"
                : CLEARANCE
                ? "Exact new packaged candidate; actual rendered GUI scale 3 client, visible Cobblemon reminder, full confirmation warning, real Back and Confirm choice screen clicks"
                : phase.equals(SCALE3)
                ? "One actual rendered client over real loopback TCP; manual first pick and Escape-canceled final confirmation at GUI scale 3 using unchanged packaged beta.2"
                : "Actual rendered client, fresh process per connection, real loopback TCP; exact supplied Unyielding roster in the unchanged packaged beta.2 JAR");
        RESULT.addProperty("syntheticRoster", false);
        RESULT.addProperty("disposablePlayerAndWorld", true);
        RESULT.addProperty("fullUnyieldingPackGameplay", false);
        RESULT.addProperty("separateVisualDemo", false);
        RESULT.addProperty("harnessCommit", System.getenv("GITHUB_SHA"));
        RESULT.addProperty("candidateCommit", System.getenv("EASIER_STARTER_CANDIDATE_COMMIT"));
        RESULT.addProperty("runId", System.getenv("GITHUB_RUN_ID"));
        RESULT.add("captures", CAPTURES);
        RESULT.add("messages", MESSAGES);
        if (phase.equals(SCALE3)) RESULT.add("actualScreenClickHits", CLICK_HITS);
        if (COMPACT) RESULT.add("actualScreenKeyInputs", KEY_INPUTS);
        if (BETA4_NATIVE) RESULT.add("nativeMouseInputs", NATIVE_MOUSE_INPUTS);
        Consumer<PickerState> receiver = StarterNetwork.clientReceiver;
        StarterNetwork.clientReceiver = state -> {
            if (state != null) {
                JsonObject message = new JsonObject();
                message.addProperty("status", state.status());
                message.addProperty("message", state.message());
                MESSAGES.add(message);
                if ("error".equals(state.status())) errors++;
                if ("success".equals(state.status())) successes++;
                if (BETA4_REJOIN && nativeRejoinRequested && List.of("offer", "refresh", "random_offer").contains(state.status()))
                    offersAfterRejoin++;
                if (BETA4_RANDOM && "random_offer".equals(state.status())) {
                    nativeRandomOffers++;
                    nativeRandomOffer = state;
                }
            }
            receiver.accept(state);
        };
        NeoForge.EVENT_BUS.addListener(UnyieldingReconnectClient::tick);
        NeoForge.EVENT_BUS.addListener(UnyieldingReconnectClient::frame);
    }

    private static void tick(ClientTickEvent.Post event) {
        if (finished) return;
        ticks++;
        Minecraft minecraft = Minecraft.getInstance();
        try {
            require(System.nanoTime() - (joinedNanos == 0 ? startedNanos : joinedNanos) < 240_000_000_000L,
                    "Reconnect phase timed out at " + stage);
            if (BETA4_REJOIN && nativeRejoinRequested && minecraft.player != null && minecraft.level != null) {
                require(!claimScreen(minecraft.screen) && offersAfterRejoin == 0 && successes == 1,
                        "Rejoin reopened a starter claim or produced another grant");
            }
            switch (stage) {
                case WAIT_JOIN -> {
                    if (minecraft.player == null || minecraft.level == null || minecraft.getConnection() == null) return;
                    joinedNanos = System.nanoTime();
                    minecraft.options.pauseOnLostFocus = false;
                    if (COMPACT) GLFW.glfwSetWindowSize(minecraft.getWindow().getWindow(), 640, 480);
                    minecraft.options.guiScale().set(phase.equals(SCALE3) ? 3 : 2);
                    minecraft.resizeDisplay();
                    move(Stage.SETUP_WAIT);
                }
                case SETUP_WAIT -> {
                    // The focused screenshot waits for ordinary join toasts; no toast or chat content is edited.
                    if (!settled() || party() == null || ticks - stageTick < (phase.equals(SCALE3) || COMPACT ? 240 : 30)) return;
                    RESULT.add("packagedArtifact", GSON.toJsonTree(PackagedArtifactEvidence.verify()));
                    try (var stream = EasierStarter.class.getResourceAsStream("/presets/unyielding.json")) {
                        require(stream != null, "Bundled preset missing");
                        expectedRoster = RosterCodec.decode(stream.readAllBytes());
                    }
                    require(expectedRoster.regions().size() == 16 && expectedRoster.regions().stream()
                            .mapToInt(region -> region.entries().size()).sum() == 153, "Unexpected bundled roster size");
                    require(minecraft.getWindow().getWidth() == (COMPACT ? 640 : 1280) && minecraft.getWindow().getHeight() == (COMPACT ? 480 : 720)
                            && minecraft.getWindow().getGuiScale() == (phase.equals(SCALE3) ? 3.0 : 2.0), "Focused fixture resolution or GUI scale changed");
                    RESULT.addProperty("effectiveGuiScale", minecraft.getWindow().getGuiScale());
                    RESULT.addProperty("physicalWidth", minecraft.getWindow().getWidth());
                    RESULT.addProperty("physicalHeight", minecraft.getWindow().getHeight());
                    if (phase.equals("before-pick") || phase.equals(SCALE3) || COMPACT) {
                        noGrant("first full-roster opening");
                        command("easierstarter");
                        move(Stage.OPEN_WAIT);
                    } else if (phase.equals("choose")) {
                        noGrant("reconnecting before confirmation");
                        JsonObject stale = readPrivate("unconfirmed.json");
                        samePlayer(stale);
                        errorBaseline = errors;
                        sendSaved(stale, "CHOOSE");
                        move(Stage.STALE_WAIT);
                    } else {
                        verifyGrantedParty(readPrivate("granted.json"));
                        require(!(minecraft.screen instanceof PickerScreen), "Prior pick reopened automatically on reconnect");
                        move(Stage.POST_REPLAY_START);
                    }
                }
                case STALE_WAIT -> {
                    if (!settled() || errors <= errorBaseline) return;
                    noGrant("replaying the pre-disconnect confirmation token");
                    RESULT.addProperty("preDisconnectChoiceRejectedAfterRealReconnect", true);
                    command("easierstarter");
                    move(Stage.OPEN_WAIT);
                }
                case OPEN_WAIT -> {
                    if (!settled() || !(minecraft.screen instanceof PickerScreen screen) || !ready(screen)) return;
                    if (!BETA4_REJOIN && !BETA4_RANDOM && !BETA4_BACK) verifyRoster(screen);
                    require(!screen.stateForTest().preview(), "Expected eligible player session");
                    noGrant("browsing the exact source roster");
                    if (BETA4_BACK) {
                        require("kanto-voltorb".equals(screen.selectedEntryIdForTest()), "Initial supplied starter changed");
                        cancelledState = screen.stateForTest();
                        cancelledView = cancelledState.entries().get(screen.selectedEntryIdForTest());
                        require("cobblemon:voltorb".equals(cancelledView.speciesId()) && cancelledView.level() == 10
                                        && screen.modelViewForTest().equals(cancelledView),
                                "Initial Voltorb preview and server inspection disagree");
                        RESULT.add("cancelledChoice", GSON.toJsonTree(cancelledView));
                        queueNativeButton(screen, "OPEN_FIRST_CONFIRMATION", "Confirm");
                        move(Stage.BACK_FIRST_CONFIRM_WAIT);
                    } else if (BETA4_RANDOM) {
                        queueNativeButton(screen, "RANDOM_PICK", "Random");
                        move(Stage.RANDOM_WAIT);
                    } else if (BETA4_NATIVE) {
                        require("kanto-voltorb".equals(screen.selectedEntryIdForTest()), "Source first entry changed");
                        require("kanto-cubone".equals(expectedRoster.regions().getFirst().entries().get(1).id())
                                        && "Cubone level=10".equals(expectedRoster.regions().getFirst().entries().get(1).properties()),
                                "Exact original second Kanto entry changed");
                        var target = screen.layoutForTest().cellBounds(1).intersection(screen.layoutForTest().viewport());
                        require(target.width() >= 12 && screen.layoutForTest().hitTest(target.x() + target.width() / 2,
                                target.y() + target.height() / 2) == 1, "Original Cubone is not a visible native click target");
                        queueNativeMouse(screen, "SELECT_CUBONE", target);
                        move(Stage.NATIVE_NAMED_WAIT);
                    } else if (COMPACT) {
                        require("kanto-voltorb".equals(screen.selectedEntryIdForTest()), "Normal source opening changed");
                        require("kanto-cubone".equals(expectedRoster.regions().getFirst().entries().get(1).id())
                                && "Cubone level=10".equals(expectedRoster.regions().getFirst().entries().get(1).properties()),
                                "Exact second Kanto source entry changed");
                        pressKey(screen, GLFW.GLFW_KEY_RIGHT, "RIGHT");
                        require("kanto-cubone".equals(screen.selectedEntryIdForTest()), "Right Arrow did not choose the next stable source entry");
                        move(Stage.COMPACT_NAMED_WAIT);
                    } else if (phase.equals(SCALE3)) {
                        selectByUi("region-galar", "galar-zorua-hisuian");
                        move(Stage.SCALE3_NAMED_WAIT);
                    } else if (phase.equals("before-pick")) {
                        require("kanto-voltorb".equals(screen.selectedEntryIdForTest()), "Source first entry changed");
                        capture("source-kanto.png", "Exact bundled source roster: first Kanto entry, pixel strip and undimmed world", Stage.SELECT_ALOLA, true);
                    } else {
                        require(!readPrivate("unconfirmed.json").getAsJsonObject("request").get("sessionId").getAsString()
                                .equals(screen.stateForTest().sessionId()), "Old session was reused after real disconnect");
                        RESULT.addProperty("freshSessionAfterRealReconnect", true);
                        move(Stage.RANDOM_START);
                    }
                }
                case BACK_FIRST_CONFIRM_WAIT -> {
                    if (!settled() || !nativeMouseComplete()) return;
                    require(Boolean.TRUE.equals(field(picker(), "confirming"))
                                    && cancelledView.id().equals(picker().selectedEntryIdForTest())
                                    && cancelledState.inspectionToken().equals(picker().stateForTest().inspectionToken()),
                            "Initial native confirmation changed the candidate");
                    noGrant("opening the first confirmation before native Back");
                    RESULT.addProperty("firstNativeConfirmationOpenedWithoutGrant", true);
                    capture("beta4-back-first-confirmation.png", "Native Confirm shows original Voltorb before Back; no starter has been granted", Stage.BACK_CANCEL_START, true);
                }
                case BACK_CANCEL_START -> {
                    if (!settled()) return;
                    queueNativeButton(picker(), "CANCEL_BACK", "Back");
                    move(Stage.BACK_CANCEL_WAIT);
                }
                case BACK_CANCEL_WAIT -> {
                    PickerScreen screen = picker();
                    if (!settled() || !ready(screen) || !nativeMouseComplete()) return;
                    require(Boolean.FALSE.equals(field(screen, "confirming"))
                                    && cancelledView.id().equals(screen.selectedEntryIdForTest())
                                    && cancelledState.inspectionToken().equals(screen.stateForTest().inspectionToken())
                                    && screen.modelViewForTest().equals(cancelledView),
                            "Native Back did not return to the same ungranted picker candidate");
                    noGrant("returning to the picker through native Back");
                    RESULT.addProperty("nativeBackReturnedToPickerWithoutGrant", true);
                    RESULT.addProperty("nativeBackRetainedExactInspectionAndEntry", true);
                    RESULT.addProperty("partyCountAfterBack", party().size());
                    RESULT.addProperty("grantAcknowledgmentsAfterBack", successes);
                    capture("beta4-back-returned-picker.png", "Native Back returned to the Voltorb picker with the same inspection and an empty party; no grant", Stage.BACK_SELECT_NEW, true);
                }
                case BACK_SELECT_NEW -> {
                    PickerScreen screen = picker();
                    if (!settled() || !ready(screen)) return;
                    noGrant("choosing a different starter after native Back");
                    require("kanto-cubone".equals(expectedRoster.regions().getFirst().entries().get(1).id())
                                    && "Cubone level=10".equals(expectedRoster.regions().getFirst().entries().get(1).properties()),
                            "Replacement supplied Cubone entry changed");
                    var target = screen.layoutForTest().cellBounds(1).intersection(screen.layoutForTest().viewport());
                    require(target.width() >= 12 && screen.layoutForTest().hitTest(target.x() + target.width() / 2,
                            target.y() + target.height() / 2) == 1, "Replacement Cubone is not a visible native target");
                    queueNativeMouse(screen, "SELECT_CUBONE", target);
                    move(Stage.NATIVE_NAMED_WAIT);
                }
                case NATIVE_NAMED_WAIT -> {
                    PickerScreen screen = picker();
                    if (!settled() || !ready(screen) || !nativeMouseComplete()) return;
                    confirmedState = screen.stateForTest();
                    confirmedView = confirmedState.entries().get(screen.selectedEntryIdForTest());
                    require("kanto-cubone".equals(confirmedView.id()) && "cobblemon:cubone".equals(confirmedView.speciesId())
                                    && confirmedView.level() == 10 && screen.modelViewForTest().equals(confirmedView),
                            "Native selection, inspection and visible model disagree");
                    noGrant("browsing after the native Cubone click");
                    RESULT.addProperty("selectionMethod", BETA4_BACK
                            ? "Five native X11 XTEST clicks: Confirm original Voltorb, Back, choose Cubone, Confirm, Confirm choice"
                            : "Three native window mouse clicks: original Cubone, Confirm, Confirm choice; no direct Screen or Button input calls");
                    RESULT.add("namedChoice", GSON.toJsonTree(confirmedView));
                    RESULT.addProperty("nativeSelectionReachedExpectedStableId", true);
                    if (BETA4_BACK) {
                        require(!cancelledView.id().equals(confirmedView.id())
                                        && !cancelledView.speciesId().equals(confirmedView.speciesId())
                                        && !cancelledState.inspectionToken().equals(confirmedState.inspectionToken()),
                                "Reselection retained the cancelled candidate");
                        RESULT.addProperty("nativeReselectionChangedStableEntryAndInspection", true);
                        move(Stage.CONFIRM_OPEN);
                    } else if (BETA4_REJOIN) move(Stage.CONFIRM_OPEN);
                    else capture("beta4-normal-choice.png", "Exact unchanged beta.4: native mouse selected original Cubone at 1280x720 GUI scale 3, world visible, zero grants", Stage.CONFIRM_OPEN, true);
                }
                case COMPACT_NAMED_WAIT -> {
                    PickerScreen screen = picker();
                    if (!settled() || !ready(screen)) return;
                    confirmedState = screen.stateForTest();
                    confirmedView = confirmedState.entries().get(screen.selectedEntryIdForTest());
                    require("kanto-cubone".equals(confirmedView.id()) && "cobblemon:cubone".equals(confirmedView.speciesId())
                            && confirmedView.level() == 10 && screen.modelViewForTest().equals(confirmedView),
                            "Compact keyboard selection/inspection/model disagree");
                    noGrant("browsing the normal compact keyboard choice");
                    RESULT.addProperty("selectionMethod", "Right Arrow chooses the second original Kanto entry; Enter opens confirmation; Tab focuses Confirm choice; Enter commits");
                    RESULT.add("namedChoice", GSON.toJsonTree(confirmedView));
                    capture("compact-selected.png", (COMPACT_CLEARANCE ? "Exact new beta.4: " : "Unchanged beta.3: ")
                            + "normal Cubone level-10 preview after Right Arrow at 640x480, GUI scale 2; no grant", Stage.CONFIRM_OPEN, true);
                }
                case SCALE3_NAMED_WAIT -> {
                    PickerScreen screen = picker();
                    if (!settled() || !ready(screen)) return;
                    regional(screen, "galar-zorua-hisuian", "cobblemon:zorua", "Hisui", "hisuian");
                    noGrant("manually selecting the named source entry at GUI scale 3");
                    confirmedState = screen.stateForTest();
                    confirmedView = confirmedState.entries().get(screen.selectedEntryIdForTest());
                    RESULT.addProperty("selectionMethod", "Manual region-tab click and roulette scroll; no Random request");
                    RESULT.add("namedChoice", GSON.toJsonTree(confirmedView));
                    capture("scale3-named-choice.png", "Manual first-pick preview of the exact source Hisuian Zorua at GUI scale 3, 1280x720", Stage.CONFIRM_OPEN, true);
                }
                case SELECT_ALOLA -> {
                    selectByUi("region-alola", "alola-vulpix-alolan");
                    move(Stage.ALOLA_WAIT);
                }
                case ALOLA_WAIT -> {
                    PickerScreen screen = picker();
                    if (!settled() || !ready(screen)) return;
                    regional(screen, "alola-vulpix-alolan", "cobblemon:vulpix", "Alola", "alolan");
                    capture("source-alolan-vulpix.png", "Actual Alola source group reached through scrolling region tabs; Alolan Vulpix sprite and center model", Stage.SELECT_GALAR, true);
                }
                case SELECT_GALAR -> {
                    selectByUi("region-galar", "galar-zorua-hisuian");
                    move(Stage.GALAR_WAIT);
                }
                case GALAR_WAIT -> {
                    PickerScreen screen = picker();
                    if (!settled() || !ready(screen)) return;
                    regional(screen, "galar-zorua-hisuian", "cobblemon:zorua", "Hisui", "hisuian");
                    capture("source-hisuian-zorua.png", "Hisuian Zorua remains the last entry of Galar exactly as supplied; no regional substitution", Stage.SELECT_PALDEA, true);
                }
                case SELECT_PALDEA -> {
                    selectByUi("region-paldea", "paldea-tatsugiri");
                    move(Stage.PALDEA_WAIT);
                }
                case PALDEA_WAIT -> {
                    PickerScreen screen = picker();
                    if (!settled() || !ready(screen)) return;
                    require("paldea-tatsugiri".equals(screen.selectedEntryIdForTest()), "Final region/entry unreachable");
                    RESULT.addProperty("sixteenthRegionAndLastEntryReachedThroughUi", true);
                    noGrant("browsing to the final source region");
                    capture("source-last-region.png", "Sixteenth original group, Paldea, and its last ordered entry reached through real screen input", Stage.RANDOM_START, true);
                }
                case RANDOM_START -> {
                    if (!settled() || !ready(picker())) return;
                    clickButton(picker(), "Random");
                    move(Stage.RANDOM_WAIT);
                }
                case RANDOM_WAIT -> {
                    PickerScreen screen = picker();
                    if (!settled() || !"random_offer".equals(screen.stateForTest().status()) || !ready(screen)
                            || BETA4_RANDOM && !nativeMouseComplete()) return;
                    if (!BETA4_RANDOM) verifyRoster(screen);
                    confirmedState = screen.stateForTest();
                    confirmedView = confirmedState.entries().get(screen.selectedEntryIdForTest());
                    require(confirmedView.id().equals(confirmedState.suggestedEntryId()), "Random did not reveal its selected entry");
                    require(expectedRoster.regions().stream().anyMatch(region -> region.id().equals(confirmedView.regionId())
                            && region.entries().stream().anyMatch(entry -> entry.id().equals(confirmedView.id()))), "Random candidate outside exact source roster");
                    noGrant("showing the full-roster Random result");
                    RESULT.add("randomResult", GSON.toJsonTree(confirmedView));
                    RESULT.addProperty("randomResultShownWithoutGrant", true);
                    if (BETA4_RANDOM) {
                        require(nativeRandomOffers == 1 && nativeRandomOffer != null
                                        && nativeRandomOffer.suggestedEntryId().equals(confirmedView.id())
                                        && nativeRandomOffer.inspectionToken().equals(confirmedState.inspectionToken())
                                        && screen.modelViewForTest().equals(confirmedView)
                                        && Boolean.TRUE.equals(field(screen, "randomResult")),
                                "Native Random offer, selected stable ID, visible model and prepared candidate disagree");
                        var region = expectedRoster.regions().stream().filter(candidate -> candidate.id().equals(confirmedView.regionId()))
                                .findFirst().orElseThrow();
                        var entry = region.entries().stream().filter(candidate -> candidate.id().equals(confirmedView.id()))
                                .findFirst().orElseThrow();
                        RESULT.addProperty("nativeRandomOfferCount", nativeRandomOffers);
                        RESULT.addProperty("nativeRandomResultMatchesServerOffer", true);
                        RESULT.addProperty("randomResultBelongsToSuppliedBundledRoster", true);
                        RESULT.addProperty("randomSourceProperties", entry.properties());
                        RESULT.addProperty("privateRosterParityClaim", false);
                        RESULT.addProperty("selectionMethod", "Native X11 XTEST clicks: Random, Confirm, Confirm choice; no direct screen/button callbacks");
                    }
                    capture(BETA4_RANDOM ? "beta4-random-result.png" : "source-random-result.png",
                            BETA4_RANDOM ? "One native Random click reveals the server-prepared starter from the supplied bundled roster; highlighted sprite/model and selected stable ID agree; zero grants"
                                    : "Random reveals one candidate from the exact 153-entry source roster before any grant",
                            phase.equals("before-pick") ? Stage.SAVE_UNCONFIRMED : Stage.CONFIRM_OPEN, true);
                }
                case SAVE_UNCONFIRMED -> {
                    noGrant("disconnecting with an unconfirmed Random candidate");
                    writePrivate("unconfirmed.json", privateChoice());
                    RESULT.addProperty("disconnectedBeforeGrant", true);
                    finish(true, null);
                }
                case CONFIRM_OPEN -> {
                    if (BETA4_NATIVE) {
                        queueNativeButton(picker(), "OPEN_CONFIRMATION", "Confirm");
                        move(Stage.NATIVE_CONFIRM_WAIT);
                        return;
                    }
                    if (COMPACT) {
                        require(picker().getFocused() == null, "Keyboard browsing unexpectedly retained a widget focus");
                        pressKey(picker(), GLFW.GLFW_KEY_ENTER, "ENTER_OPEN");
                        require("Back".equals(focusedName(picker())), "Opening confirmation did not default to Back");
                        RESULT.addProperty("confirmationDefaultedToBack", true);
                        pressKey(picker(), GLFW.GLFW_KEY_TAB, "TAB");
                        require("Confirm choice".equals(focusedName(picker())), "Tab did not focus the actual final confirmation button");
                        RESULT.addProperty("tabFocusedFinalConfirmation", true);
                    } else clickButton(picker(), "Confirm");
                    require(Boolean.TRUE.equals(field(picker(), "confirming")), "Confirm did not open the final panel");
                    noGrant("opening confirmation");
                    move(Stage.CONFIRM_PANEL);
                }
                case NATIVE_CONFIRM_WAIT -> {
                    if (!settled() || !nativeMouseComplete()) return;
                    require(Boolean.TRUE.equals(field(picker(), "confirming")), "Native Confirm click did not open the card");
                    noGrant("opening the card through the native mouse route");
                    RESULT.addProperty("nativeConfirmOpenedWithoutGrant", true);
                    move(Stage.CONFIRM_PANEL);
                }
                case CONFIRM_PANEL -> {
                    if (!settled()) return;
                    if (BETA4_BACK) {
                        require(confirmedView.id().equals(picker().selectedEntryIdForTest())
                                        && confirmedState.inspectionToken().equals(picker().stateForTest().inspectionToken()),
                                "Replacement confirmation changed the visible Cubone");
                        noGrant("showing the replacement starter confirmation");
                        RESULT.addProperty("nativeReplacementConfirmationPreservesChoice", true);
                        capture("beta4-back-new-confirmation.png", "After native Back and choosing Cubone, native Confirm shows only the new inspected starter; still no grant", Stage.NATIVE_COMMIT_START, true);
                        return;
                    }
                    if (BETA4_RANDOM) {
                        require(confirmedView.id().equals(picker().selectedEntryIdForTest())
                                        && confirmedState.inspectionToken().equals(picker().stateForTest().inspectionToken()),
                                "Native Confirm changed the visible Random result");
                        noGrant("showing confirmation of the native Random result");
                        RESULT.addProperty("nativeRandomConfirmationPreservesVisibleChoice", true);
                        capture("beta4-random-confirmation.png", "Native Confirm shows the same Random starter before the final Confirm choice click; no Pokemon has been granted", Stage.NATIVE_COMMIT_START, true);
                        return;
                    }
                    if (BETA4_REJOIN) {
                        move(Stage.NATIVE_COMMIT_START);
                        return;
                    }
                    if (BETA4_MOUSE) {
                        verifyConfirmationClearance(picker());
                        capture("beta4-normal-confirmation.png", "Exact unchanged beta.4 at 1280x720 GUI scale 3: world around the foreground card, complete warning and both buttons clear of the visible native reminder", Stage.NATIVE_COMMIT_START, true);
                        return;
                    }
                    capture(COMPACT ? "compact-keyboard-confirmation.png" : phase.equals(SCALE3) ? "scale3-confirmation.png" : "source-confirmation.png",
                            COMPACT ? "640x480 GUI-scale-2 wrapped warning and stacked buttons; native reminder visible; Tab focused Confirm choice before Enter"
                                    : CLEARANCE ? "Unobstructed complete warning and both real buttons beside the visible Cobblemon starter reminder, GUI scale 3 at 1280x720"
                                    : phase.equals(SCALE3) ? "Visible final confirmation and hitboxes at GUI scale 3 before Escape cancellation"
                                    : "Explicit confirmation of the source-roster Random result after a real reconnect", COMPACT ? Stage.COMPACT_KEY_COMMIT : Stage.CONFIRM_CANCEL, true);
                }
                case NATIVE_COMMIT_START -> {
                    if (!BETA4_REJOIN && !BETA4_RANDOM && !BETA4_BACK) verifyConfirmationClearance(picker());
                    noGrant("reading the native mouse confirmation card");
                    require(confirmedView.id().equals(picker().selectedEntryIdForTest())
                                    && confirmedState.inspectionToken().equals(picker().stateForTest().inspectionToken()),
                            "Native input changed the inspected candidate before final confirmation");
                    queueNativeButton(picker(), "CONFIRM_CHOICE", "Confirm choice");
                    move(Stage.NATIVE_COMMIT_WAIT);
                }
                case NATIVE_COMMIT_WAIT -> {
                    if (!settled() || !nativeMouseComplete()) return;
                    require(nativeMouseSequence == (BETA4_BACK ? 5 : 3) && NATIVE_MOUSE_INPUTS.size() == (BETA4_BACK ? 5 : 3),
                            "Native scope sent an unexpected number of clicks");
                    RESULT.addProperty("nativeFinalConfirmationSentOnce", true);
                    move(Stage.GRANT_WAIT);
                }
                case COMPACT_KEY_COMMIT -> {
                    verifyConfirmationClearance(picker());
                    noGrant("reading the normal compact warning and moving keyboard focus");
                    require("Confirm choice".equals(focusedName(picker())), "Final focus changed before keyboard confirmation");
                    require(confirmedView.id().equals(picker().selectedEntryIdForTest())
                            && confirmedState.inspectionToken().equals(picker().stateForTest().inspectionToken()),
                            "Keyboard focus navigation changed the inspected candidate");
                    pressKey(picker(), GLFW.GLFW_KEY_ENTER, "ENTER_CONFIRM");
                    RESULT.addProperty("keyboardFinalConfirmationSentOnce", true);
                    move(Stage.GRANT_WAIT);
                }
                case CONFIRM_CANCEL -> {
                    if (phase.equals(SCALE3)) {
                        PickerScreen screen = picker();
                        if (CLEARANCE) clickButton(screen, "Back");
                        else require(screen.keyPressed(GLFW.GLFW_KEY_ESCAPE, 0, 0), "Escape was not handled by final confirmation");
                        require(Minecraft.getInstance().screen == screen && Boolean.FALSE.equals(field(screen, "confirming")),
                                "Cancel closed the picker or left confirmation active");
                        require(confirmedView.id().equals(screen.selectedEntryIdForTest())
                                && confirmedState.inspectionToken().equals(screen.stateForTest().inspectionToken()),
                                "Cancel changed the inspected choice or its server token");
                    } else clickButton(picker(), "Back");
                    noGrant("canceling confirmation");
                    RESULT.addProperty(phase.equals(SCALE3) && !CLEARANCE ? "confirmationEscapeDidNotGrant" : "confirmationBackDidNotGrant", true);
                    if (phase.equals(SCALE3)) move(Stage.SCALE3_CANCEL_SETTLE);
                    else move(Stage.CONFIRM_COMMIT);
                }
                case SCALE3_CANCEL_SETTLE -> {
                    if (!settled() || !ready(picker())) return;
                    noGrant("waiting after canceling the final confirmation");
                    RESULT.addProperty(CLEARANCE ? "backRetainedExactInspectionAndEntry" : "escapeRetainedExactInspectionAndEntry", true);
                    capture(CLEARANCE ? "scale3-after-back.png" : "scale3-after-escape.png",
                            CLEARANCE ? "The actual Back button returned to the same inspected candidate without granting or closing the picker"
                                    : "Escape returned to the same inspected first-pick candidate without granting or closing the picker", Stage.CONFIRM_COMMIT, true);
                }
                case CONFIRM_COMMIT -> {
                    if (!settled() || !ready(picker())) return;
                    require(confirmedView.id().equals(picker().selectedEntryIdForTest()), "Confirmation changed the displayed candidate");
                    confirmedState = picker().stateForTest();
                    clickButton(picker(), "Confirm");
                    if (CLEARANCE) move(Stage.CONFIRM_REOPEN_WAIT);
                    else {
                        clickButton(picker(), "Confirm choice");
                        move(Stage.GRANT_WAIT);
                    }
                }
                case CONFIRM_REOPEN_WAIT -> {
                    if (!settled()) return;
                    verifyConfirmationClearance(picker());
                    noGrant("waiting for the reopened final warning to render");
                    clickButton(picker(), "Confirm choice");
                    move(Stage.GRANT_WAIT);
                }
                case GRANT_WAIT -> {
                    if (!settled() || successes != 1 || minecraft.screen instanceof PickerScreen || party() == null || party().isEmpty()) return;
                    require(party().size() == 1, "Confirmation did not leave exactly one Pokemon");
                    Pokemon pokemon = party().getFirst();
                    require(confirmedView.speciesId().equals(pokemon.getSpecies().getResourceIdentifier().toString())
                            && confirmedView.formName().equals(pokemon.getForm().getName()) && confirmedView.level() == pokemon.getLevel()
                            && pokemon.getAspects().containsAll(confirmedView.aspects()), "Grant differs from the visible candidate");
                    require(confirmedState.inspectionToken().equals(pokemon.getUuid().toString()), "Prepared candidate identity was rerolled");
                    if (BETA4_BACK) {
                        require(!cancelledState.inspectionToken().equals(pokemon.getUuid().toString())
                                        && !cancelledView.speciesId().equals(pokemon.getSpecies().getResourceIdentifier().toString()),
                                "Cancelled Voltorb was granted instead of the replacement Cubone");
                        RESULT.addProperty("cancelledCandidateNotGranted", true);
                        RESULT.addProperty("replacementCandidateGrantedExactlyOnce", true);
                    }
                    JsonObject granted = privateChoice();
                    granted.addProperty("pokemonUuid", pokemon.getUuid().toString());
                    writePrivate("granted.json", granted);
                    verifyGrantedParty(granted);
                    RESULT.addProperty((phase.equals(SCALE3) || COMPACT) && !BETA4_RANDOM ? "namedCandidateGrantedExactlyOnce" : "visibleRandomCandidateGrantedExactlyOnce", true);
                    capture(BETA4_BACK ? "beta4-back-after-confirm.png" : BETA4_RANDOM ? "beta4-random-after-confirm.png" : BETA4_REJOIN ? "before-native-disconnect.png" : BETA4_MOUSE ? "beta4-normal-after-confirm.png" : COMPACT ? "compact-after-confirm.png" : phase.equals(SCALE3) ? "scale3-after-confirm.png" : "source-after-confirm.png",
                            BETA4_BACK ? "Final native confirmation granted only the replacement inspected Cubone once; cancelled Voltorb is absent and actual client/server party identity matches"
                                    : BETA4_RANDOM ? "Native final confirmation closed the picker and granted exactly the visible Random Pokemon once; inspected identity, species, form, aspects and level agree with the actual party"
                                    : BETA4_REJOIN ? "Reconnect setup: one normal native confirmation granted the inspected Cubone; same player will disconnect and rejoin this dedicated server"
                                    : BETA4_MOUSE ? "Native mouse final confirmation closed the beta.4 picker and synchronized one exact inspected Cubone level 10"
                                    : COMPACT ? "Normal keyboard confirmation closed the compact picker and synchronized one exact inspected Cubone level 10"
                                    : phase.equals(SCALE3) ? "Reopened confirmation granted the same Hisuian Zorua once at GUI scale 3; picker closed and party synchronized"
                                    : "Picker closed after the confirmed full-roster Random choice; actual party and receipt checked separately", BETA4_REJOIN ? Stage.NATIVE_PAUSE_START : Stage.FINISH_WAIT, false);
                }
                case NATIVE_PAUSE_START -> {
                    require(minecraft.screen == null, "Expected normal gameplay before native Escape");
                    queueNativeKey("OPEN_PAUSE", "Escape");
                    move(Stage.NATIVE_PAUSE_WAIT);
                }
                case NATIVE_PAUSE_WAIT -> {
                    if (!settled() || !nativeMouseComplete()) return;
                    require(screenNamed("PauseScreen"), "Native Escape did not open Minecraft's pause screen");
                    verifyGrantedParty(readPrivate("granted.json"));
                    queueNativeButton(minecraft.screen, "DISCONNECT", "Disconnect");
                    move(Stage.NATIVE_DISCONNECT_WAIT);
                }
                case NATIVE_DISCONNECT_WAIT -> {
                    if (!settled() || !nativeMouseComplete()) return;
                    if (minecraft.level != null || minecraft.player != null || minecraft.getConnection() != null) return;
                    Path firstLogout = output.getParent().resolve("server-beta4-grant.json");
                    if (!Files.isRegularFile(firstLogout)) return;
                    JsonObject logout = JsonParser.parseString(Files.readString(firstLogout)).getAsJsonObject();
                    require(logout.get("passed").getAsBoolean() && logout.get("connectionOrdinalInServerProcess").getAsInt() == 1
                                    && logout.get("partyCount").getAsInt() == 1 && "COMMITTED".equals(logout.get("receiptState").getAsString()),
                            "Native Disconnect did not produce the first real server logout with one committed starter");
                    require(screenNamed("JoinMultiplayerScreen") || screenNamed("TitleScreen"),
                            "Native Disconnect reached an unexpected Minecraft screen");
                    RESULT.addProperty("nativeDisconnectClosedConnection", true);
                    RESULT.addProperty("firstRealServerLogoutVerified", true);
                    RESULT.addProperty("disconnectedScreen", minecraft.screen.getClass().getSimpleName());
                    capture("native-disconnected.png", "Actual Minecraft menu after native Disconnect; client world/connection absent and dedicated server observed logout with one committed starter", Stage.NATIVE_SERVER_MENU, false);
                }
                case NATIVE_SERVER_MENU -> {
                    if (screenNamed("TitleScreen")) {
                        queueNativeButton(minecraft.screen, "OPEN_MULTIPLAYER", "Multiplayer");
                        move(Stage.NATIVE_MULTIPLAYER_WAIT);
                    } else {
                        require(screenNamed("JoinMultiplayerScreen"), "Expected the native multiplayer screen");
                        queueNativeButton(minecraft.screen, "DIRECT_CONNECT", "Direct Connection");
                        move(Stage.NATIVE_DIRECT_WAIT);
                    }
                }
                case NATIVE_MULTIPLAYER_WAIT -> {
                    if (!settled() || !nativeMouseComplete()) return;
                    require(screenNamed("JoinMultiplayerScreen"), "Native Multiplayer click did not open the server list");
                    move(Stage.NATIVE_SERVER_MENU);
                }
                case NATIVE_DIRECT_WAIT -> {
                    if (!settled() || !nativeMouseComplete()) return;
                    require(screenNamed("DirectJoinServerScreen"), "Native Direct Connection click did not open the address screen");
                    EditBox address = serverAddressBox();
                    queueNativeMouse(minecraft.screen, "FILL_SERVER_ADDRESS",
                            new PickerLayout.Rect(address.getX(), address.getY(), address.getWidth(), address.getHeight()));
                    move(Stage.NATIVE_ADDRESS_WAIT);
                }
                case NATIVE_ADDRESS_WAIT -> {
                    if (!settled() || !nativeMouseComplete()) return;
                    require("127.0.0.1:25565".equals(serverAddressBox().getValue()), "Native typing did not enter the approved loopback server");
                    Files.writeString(privateState.resolve("current-phase.txt"), "beta4-rejoin");
                    nativeRejoinRequested = true;
                    RESULT.addProperty("nativeLoopbackAddressEntered", true);
                    queueNativeButton(minecraft.screen, "JOIN_SERVER", "Join Server");
                    move(Stage.NATIVE_REJOIN_WAIT);
                }
                case NATIVE_REJOIN_WAIT -> {
                    if (!settled() || !nativeMouseComplete() || minecraft.player == null || minecraft.level == null
                            || minecraft.getConnection() == null || party() == null || party().isEmpty() || minecraft.screen != null) return;
                    verifyGrantedParty(readPrivate("granted.json"));
                    require(minecraft.screen == null, "Rejoin did not return to ordinary gameplay");
                    RESULT.addProperty("nativeRejoinConnectedSameIdentity", true);
                    rejoinObservedNanos = System.nanoTime();
                    move(Stage.NATIVE_REJOIN_OBSERVE);
                }
                case NATIVE_REJOIN_OBSERVE -> {
                    require(minecraft.player != null && minecraft.level != null && minecraft.getConnection() != null,
                            "Client disconnected during post-rejoin observation");
                    verifyGrantedParty(readPrivate("granted.json"));
                    if (ticks - stageTick < 240 || System.nanoTime() - rejoinObservedNanos < 12_000_000_000L) return;
                    require(minecraft.screen == null && offersAfterRejoin == 0 && successes == 1 && errors == 0,
                            "Rejoin produced a claim UI, offer, grant or error");
                    CobblemonToast toast = CobblemonClient.INSTANCE.getOverlay().getStarterToast();
                    require(minecraft.getToasts().getToast(CobblemonToast.class, Toast.NO_TOKEN) != toast
                                    || objectField(toast, "nextVisibility") != Toast.Visibility.SHOW,
                            "Prior-picked player still has a visible starter reminder after rejoin");
                    RESULT.addProperty("noSecondClaimScreenOrOfferAfterRejoin", true);
                    RESULT.addProperty("postRejoinOfferCount", offersAfterRejoin);
                    RESULT.addProperty("postRejoinClaimScreensObserved", 0);
                    RESULT.addProperty("noStarterReminderAfterRejoin", true);
                    RESULT.addProperty("starterCountAfterRejoin", party().size());
                    RESULT.addProperty("postRejoinObservedTicks", ticks - stageTick);
                    RESULT.addProperty("postRejoinObservedSeconds", (System.nanoTime() - rejoinObservedNanos) / 1_000_000_000.0);
                    RESULT.addProperty("sameClientProcessAcrossNativeRejoin", true);
                    capture("after-native-rejoin.png", "Same player after native rejoin: ordinary gameplay, no starter claim UI or reminder, and the same one Cubone after at least 12 seconds of observation", Stage.FINISH_WAIT, false);
                }
                case POST_REPLAY_START -> {
                    JsonObject granted = readPrivate("granted.json");
                    errorBaseline = errors;
                    sendSaved(granted, "CHOOSE");
                    sendSaved(granted, "CHOOSE");
                    sendSaved(granted, "RANDOM_PICK");
                    command("easierstarter");
                    move(Stage.POST_REPLAY_WAIT);
                }
                case POST_REPLAY_WAIT -> {
                    if (!settled() || errors < errorBaseline + 4) return;
                    require(successes == 0 && !(minecraft.screen instanceof PickerScreen), "A prior pick was reopened or granted again");
                    verifyGrantedParty(readPrivate("granted.json"));
                    RESULT.addProperty("duplicateConfirmationsRejected", 2);
                    RESULT.addProperty("randomAndOpenRejectedForPriorPick", true);
                    RESULT.addProperty("priorPickPreservedAfterRealReconnect", true);
                    capture(phase.equals("restart") ? "after-server-restart.png" : "after-real-reconnect.png",
                            phase.equals("restart") ? "Same player after clean dedicated-server restart; picker stays closed and previous starter remains"
                                    : "Same player after a real client disconnect and reconnect; duplicate grants, Random and reopening rejected",
                            phase.equals("restart") ? Stage.FINISH_WAIT : Stage.ADMIN_OPEN, false);
                }
                case ADMIN_OPEN -> {
                    command("easierstarter preview");
                    move(Stage.ADMIN_WAIT);
                }
                case ADMIN_WAIT -> {
                    if (!settled() || !(minecraft.screen instanceof PickerScreen screen) || !screen.stateForTest().preview()) return;
                    verifyRoster(screen);
                    selectByUi("region-galar", "galar-zorua-hisuian");
                    move(Stage.ADMIN_FORM_WAIT);
                }
                case ADMIN_FORM_WAIT -> {
                    PickerScreen screen = picker();
                    if (!settled() || !ready(screen)) return;
                    regional(screen, "galar-zorua-hisuian", "cobblemon:zorua", "Hisui", "hisuian");
                    require(screen.stateForTest().preview() && !screen.confirmButtonForTest().active
                            && !screen.randomButtonForTest().active, "Admin preview enables a grant action");
                    verifyGrantedParty(readPrivate("granted.json"));
                    RESULT.addProperty("adminPreviewAfterPriorPickReadOnly", true);
                    capture("source-admin-preview.png", "Real operator preview of the source roster after an existing pick; Confirm and Random are disabled", Stage.ADMIN_FORGE, true);
                }
                case ADMIN_FORGE -> {
                    PickerState state = picker().stateForTest();
                    PickerState.EntryView view = state.entries().get(picker().selectedEntryIdForTest());
                    errorBaseline = errors;
                    StarterNetwork.send("CHOOSE", state.sessionId(), state.revision(), view.regionId(), view.id(), state.inspectionToken());
                    move(Stage.ADMIN_FORGE_WAIT);
                }
                case ADMIN_FORGE_WAIT -> {
                    if (!settled() || errors <= errorBaseline) return;
                    verifyGrantedParty(readPrivate("granted.json"));
                    require(successes == 0, "Admin preview granted another starter");
                    RESULT.addProperty("adminPreviewForgedConfirmationRejected", true);
                    clickButton(picker(), "Close");
                    move(Stage.FINISH_WAIT);
                }
                case FINISH_WAIT -> {
                    if (!settled()) return;
                    finish(true, null);
                }
                case CAPTURE_WAIT -> { }
            }
        } catch (Throwable failure) { finish(false, failure); }
    }

    private static void verifyRoster(PickerScreen screen) {
        require(expectedRoster.equals(screen.stateForTest().roster()), "Network roster differs in values/order from exact bundled source");
        require(screen.stateForTest().entries().size() == 153, "Network descriptor catalogue is incomplete");
        require(RosterCodec.revision(expectedRoster).equals(screen.stateForTest().revision()), "Network roster revision differs");
        RESULT.addProperty("exactBundledRosterReceived", true);
        RESULT.addProperty("rosterRevision", screen.stateForTest().revision());
        RESULT.addProperty("regionCount", 16);
        RESULT.addProperty("entryCount", 153);
        JsonArray groups = new JsonArray();
        expectedRoster.regions().forEach(region -> groups.add(region.name()));
        RESULT.add("regionOrder", groups);
    }

    private static void selectByUi(String regionId, String entryId) throws Exception {
        require(!BETA4_NATIVE, "Native input scope must not call direct screen input helpers");
        PickerScreen screen = picker();
        PickerLayout.Rect viewport = (PickerLayout.Rect) field(screen, "regionViewport");
        double x = viewport.x() + viewport.width() / 2.0, y = viewport.y() + viewport.height() / 2.0;
        screen.mouseScrolled(x, y, 0, 1000);
        PickerLayout.Rect tab = screen.regionTabBoundsForTest(regionId);
        for (int attempts = 0; (tab == null || tab.width() < 12) && attempts < 30; attempts++) {
            require(screen.mouseScrolled(x, y, 0, -3), "Region row did not handle scrolling");
            tab = screen.regionTabBoundsForTest(regionId);
        }
        require(tab != null && tab.width() >= 12 && tab.height() > 0, "Source region tab is unreachable: " + regionId);
        double tx = tab.x() + tab.width() / 2.0, ty = tab.y() + tab.height() / 2.0;
        require(screen.mouseClicked(tx, ty, 0), "Source region tab click not handled");
        screen.mouseReleased(tx, ty, 0);
        Roster.Region region = expectedRoster.regions().stream().filter(r -> r.id().equals(regionId)).findFirst().orElseThrow();
        int index = -1;
        for (int i = 0; i < region.entries().size(); i++) if (region.entries().get(i).id().equals(entryId)) index = i;
        require(index >= 0, "Expected source entry missing");
        screen.keyPressed(GLFW.GLFW_KEY_HOME, 0, 0);
        if (index > 0) {
            PickerLayout.Rect strip = screen.layoutForTest().viewport();
            require(screen.mouseScrolled(strip.x() + strip.width() / 2.0, strip.y() + strip.height() / 2.0, 0, -index),
                    "Source entry roulette scroll not handled");
        }
        require(entryId.equals(screen.selectedEntryIdForTest()), "UI selected another source entry");
    }

    private static void regional(PickerScreen screen, String id, String species, String form, String aspect) {
        PickerState.EntryView shown = screen.modelViewForTest();
        require(id.equals(screen.selectedEntryIdForTest()) && shown != null && species.equals(shown.speciesId())
                && form.equals(shown.formName()) && shown.aspects().contains(aspect) && shown.level() == 10,
                "Source regional form/model mismatch");
        RESULT.addProperty(id + "-visual-match", true);
        if (phase.equals("before-pick")) noGrant("inspecting source regional forms");
    }

    private static boolean ready(PickerScreen screen) throws Exception {
        String id = screen.selectedEntryIdForTest();
        PickerState state = screen.stateForTest();
        return id != null && id.equals(state.inspectedEntryId()) && !state.inspectionToken().isBlank()
                && field(screen, "expectedInspectId") == null && Boolean.FALSE.equals(field(screen, "inspectionRejected"))
                && screen.layoutForTest().isSettled() && screen.modelViewForTest() != null
                && screen.modelViewForTest().equals(state.entries().get(id))
                && screen.modelInspectionTokenForTest().equals(state.inspectionToken())
                && screen.renderedSpriteIdsForTest().contains(id) && screen.renderedPreviewFramesForTest() > 10
                && screen.spriteCacheSizeForTest() <= 32 && screen.spriteFailureCountForTest() == 0;
    }

    private static List<Pokemon> party() {
        var storage = CobblemonClient.INSTANCE.getStorage();
        if (storage == null) return null;
        var party = storage.getParty();
        if (party == null || party.getSlots() == null
                || storage.getPartyStores().values().stream().noneMatch(registered -> registered == party)) return null;
        return party.getSlots().stream().filter(Objects::nonNull).toList();
    }

    private static void noGrant(String action) {
        require(party() != null && party().isEmpty() && successes == 0, "Grant occurred while " + action);
    }

    private static void samePlayer(JsonObject saved) {
        require(saved.get("playerUuid").getAsString().equals(Minecraft.getInstance().player.getUUID().toString()),
                "Reconnect used a different player identity");
        RESULT.addProperty("samePlayerIdentity", true);
    }

    private static void verifyGrantedParty(JsonObject saved) throws Exception {
        samePlayer(saved);
        require(party() != null && party().size() == 1, "Reconnect changed the number of party Pokemon");
        Pokemon pokemon = party().getFirst();
        PickerState.EntryView expected = GSON.fromJson(saved.get("view"), PickerState.EntryView.class);
        require(saved.get("pokemonUuid").getAsString().equals(pokemon.getUuid().toString())
                && expected.speciesId().equals(pokemon.getSpecies().getResourceIdentifier().toString())
                && expected.formName().equals(pokemon.getForm().getName()) && expected.level() == pokemon.getLevel()
                && pokemon.getAspects().containsAll(expected.aspects()), "Reconnect changed the existing starter identity or appearance");
        RESULT.addProperty("partyCount", 1);
        RESULT.add("retainedStarter", GSON.toJsonTree(expected));
        RESULT.addProperty(phase.equals(SCALE3) || COMPACT ? "confirmedCandidateIdentityAndAppearanceMatched" : "existingStarterIdentityAndAppearancePreserved", true);
        Files.createDirectories(privateState);
        Files.writeString(privateState.resolve("client-identity-" + phase + ".txt"), digest(pokemon.getUuid().toString().getBytes(StandardCharsets.UTF_8)));
    }

    private static JsonObject privateChoice() {
        JsonObject value = new JsonObject();
        value.addProperty("playerUuid", Minecraft.getInstance().player.getUUID().toString());
        value.add("request", GSON.toJsonTree(new StarterNetwork.Request("CHOOSE", confirmedState.sessionId(),
                confirmedState.revision(), confirmedView.regionId(), confirmedView.id(), confirmedState.inspectionToken())));
        value.add("view", GSON.toJsonTree(confirmedView));
        return value;
    }

    private static JsonObject readPrivate(String name) throws Exception {
        return JsonParser.parseString(Files.readString(privateState.resolve(name))).getAsJsonObject();
    }

    private static void writePrivate(String name, JsonObject value) throws Exception {
        Files.createDirectories(privateState);
        Files.writeString(privateState.resolve(name), GSON.toJson(value));
    }

    private static void sendSaved(JsonObject saved, String action) {
        StarterNetwork.Request request = GSON.fromJson(saved.get("request"), StarterNetwork.Request.class);
        StarterNetwork.send(action, request.sessionId(), request.revision(), request.regionId(), request.entryId(), request.inspectionToken());
    }

    private static void command(String command) { Minecraft.getInstance().getConnection().sendCommand(command); }
    private static PickerScreen picker() {
        require(Minecraft.getInstance().screen instanceof PickerScreen, "Expected picker at " + stage);
        return (PickerScreen) Minecraft.getInstance().screen;
    }
    private static Object field(PickerScreen screen, String name) throws Exception {
        return objectField(screen, name);
    }
    private static Object objectField(Object owner, String name) throws Exception {
        Field field = owner.getClass().getDeclaredField(name);
        field.setAccessible(true);
        return field.get(owner);
    }

    /** Observe the actual rendered strings, widget rectangles and unmodified native reminder. */
    private static void verifyConfirmationClearance(PickerScreen screen) throws Exception {
        Minecraft minecraft = Minecraft.getInstance();
        require(Boolean.TRUE.equals(field(screen, "confirming")), "Confirmation is not open");
        require((int) field(screen, "renderedConfirmationFrames") > 0, "Confirmation was never rendered");
        CobblemonToast toast = CobblemonClient.INSTANCE.getOverlay().getStarterToast();
        require(minecraft.getToasts().getToast(CobblemonToast.class, Toast.NO_TOKEN) == toast,
                "The native starter reminder is not attached to the actual toast component");
        require(objectField(toast, "nextVisibility") == Toast.Visibility.SHOW
                        && (long) objectField(toast, "lastTime") > 0,
                "The native starter reminder was hidden or never rendered");
        int width = minecraft.getWindow().getGuiScaledWidth();
        int height = minecraft.getWindow().getGuiScaledHeight();
        PickerLayout.Rect toastColumn = new PickerLayout.Rect(width - toast.width(), 0, toast.width(), height);
        PickerLayout.Rect panel = (PickerLayout.Rect) field(screen, "confirmationPanel");
        require(panel.x() >= 0 && panel.y() >= 0 && panel.right() <= width && panel.bottom() <= height
                        && panel.intersection(toastColumn).isEmpty(), "Confirmation intersects the reminder column or screen edge");
        @SuppressWarnings("unchecked")
        List<FormattedCharSequence> lines = (List<FormattedCharSequence>) field(screen, "confirmationWarningLines");
        JsonArray warningLines = new JsonArray();
        StringBuilder complete = new StringBuilder();
        for (int i = 0; i < lines.size(); i++) {
            StringBuilder line = new StringBuilder();
            lines.get(i).accept((index, style, codePoint) -> { line.appendCodePoint(codePoint); return true; });
            if (i > 0) complete.append(' ');
            complete.append(line);
            int textWidth = minecraft.font.width(lines.get(i));
            PickerLayout.Rect bounds = new PickerLayout.Rect((int) panel.x() + (int) panel.width() / 2 - textWidth / 2,
                    panel.y() + 46 + i * minecraft.font.lineHeight, textWidth, minecraft.font.lineHeight);
            require(bounds.x() >= panel.x() + 8 && bounds.right() <= panel.right() - 8
                            && bounds.bottom() <= panel.bottom() && bounds.intersection(toastColumn).isEmpty(),
                    "A warning line is clipped or covered by the reminder");
            JsonObject item = new JsonObject();
            item.addProperty("text", line.toString());
            item.add("bounds", GSON.toJsonTree(bounds));
            warningLines.add(item);
        }
        require("This choice can only be made once.".contentEquals(complete), "The warning was truncated or changed");
        for (String name : List.of("Confirm choice", "Back")) {
            Button button = findButton(screen, name);
            PickerLayout.Rect bounds = new PickerLayout.Rect(button.getX(), button.getY(), button.getWidth(), button.getHeight());
            require(bounds.x() >= panel.x() && bounds.y() >= panel.y() && bounds.right() <= panel.right()
                            && bounds.bottom() <= panel.bottom() && bounds.intersection(toastColumn).isEmpty(),
                    "A confirmation button is clipped or covered by the reminder");
            require(minecraft.font.width(name) + 12 <= button.getWidth(), "A confirmation button label is clipped");
        }
        JsonObject evidence = new JsonObject();
        evidence.addProperty("nativeReminderVisibleAndUnmodified", true);
        evidence.addProperty("nativeReminderTitle", toast.getTitle().getString());
        evidence.add("reservedToastColumn", GSON.toJsonTree(toastColumn));
        evidence.add("panel", GSON.toJsonTree(panel));
        evidence.add("warningLines", warningLines);
        evidence.addProperty("completeWarningUnobstructed", true);
        evidence.addProperty("bothButtonLabelsAndHitboxesUnobstructed", true);
        if (COMPACT) {
            Button yes = findButton(screen, "Confirm choice"), back = findButton(screen, "Back");
            require(lines.size() > 1, "Compact check did not reach wrapped-warning layout");
            require(yes.getX() == back.getX() && yes.getWidth() == back.getWidth()
                            && back.getY() >= yes.getY() + yes.getHeight() + 6,
                    "Compact check did not reach distinct stacked buttons");
            evidence.addProperty("warningWrappedWithoutTruncation", true);
            evidence.addProperty("buttonsStackedWithoutOverlap", true);
            evidence.addProperty("focusedButton", focusedName(screen));
        }
        RESULT.add("confirmationClearance", evidence);
    }

    private static boolean screenNamed(String name) {
        Screen screen = Minecraft.getInstance().screen;
        return screen != null && name.equals(screen.getClass().getSimpleName());
    }

    private static boolean claimScreen(Screen screen) {
        if (screen instanceof PickerScreen) return true;
        for (Class<?> type = screen == null ? null : screen.getClass(); type != null; type = type.getSuperclass())
            if (type.getName().endsWith(".StarterSelectionScreen")) return true;
        return false;
    }

    private static EditBox serverAddressBox() {
        require(screenNamed("DirectJoinServerScreen"), "Expected the native Direct Connection address field");
        var fields = Minecraft.getInstance().screen.children().stream().filter(EditBox.class::isInstance)
                .map(EditBox.class::cast).filter(field -> field.visible && field.active).toList();
        require(fields.size() == 1, "Native server address field is ambiguous");
        return fields.getFirst();
    }

    /** Queue native input only; no screen, network disconnect, or connection method is invoked. */
    private static void queueNativeKey(String action, String key) throws Exception {
        require(BETA4_REJOIN && "OPEN_PAUSE".equals(action) && "Escape".equals(key), "Unapproved native key request");
        queueNativeInput(null, action, new PickerLayout.Rect(0, 0, 1, 1), "key");
    }

    private static void queueNativeMouse(Screen screen, String action, PickerLayout.Rect target) throws Exception {
        queueNativeInput(screen, action, target, "FILL_SERVER_ADDRESS".equals(action) ? "address" : "mouse");
    }

    private static void queueNativeInput(Screen screen, String action, PickerLayout.Rect target, String kind) throws Exception {
        require(BETA4_NATIVE && nativeMousePending == null, "Unexpected or overlapping native input");
        var window = Minecraft.getInstance().getWindow();
        require(window.getWidth() == 1280 && window.getHeight() == 720 && window.getGuiScale() == 3,
                "Native mouse fixture size or scale changed");
        require(target.x() >= 0 && target.y() >= 0 && target.right() <= window.getGuiScaledWidth()
                        && target.bottom() <= window.getGuiScaledHeight() && target.width() > 0 && target.height() > 0,
                "Native click target is outside the visible screen");
        double guiX = target.x() + target.width() / 2, guiY = target.y() + target.height() / 2;
        int pixelX = (int) Math.floor(guiX * window.getWidth() / window.getGuiScaledWidth());
        int pixelY = (int) Math.floor(guiY * window.getHeight() / window.getGuiScaledHeight());
        JsonObject input = new JsonObject();
        input.addProperty("sequence", ++nativeMouseSequence);
        input.addProperty("action", action);
        input.addProperty("inputType", kind);
        if ("key".equals(kind)) input.addProperty("key", "Escape");
        input.addProperty("screenBefore", screen == null ? "gameplay" : screen.getClass().getSimpleName());
        input.addProperty("pixelX", pixelX);
        input.addProperty("pixelY", pixelY);
        input.addProperty("expectedWidth", 1280);
        input.addProperty("expectedHeight", 720);
        input.addProperty("guiScale", window.getGuiScale());
        input.addProperty("guiX", guiX);
        input.addProperty("guiY", guiY);
        input.add("targetBounds", GSON.toJsonTree(target));
        input.addProperty("selectedBefore", screen instanceof PickerScreen picker ? picker.selectedEntryIdForTest() : "none");
        input.addProperty("fullyInsideWindow", true);
        if ("CONFIRM_CHOICE".equals(action) && !BETA4_REJOIN && !BETA4_RANDOM && !BETA4_BACK) {
            int reservedLeft = window.getGuiScaledWidth() - CobblemonClient.INSTANCE.getOverlay().getStarterToast().width();
            require(target.right() < reservedLeft, "Final native click target overlaps the reminder column");
            input.addProperty("outsideNativeReminderColumn", true);
        }
        Files.createDirectories(privateState);
        String stem = "native-mouse-" + nativeMouseSequence;
        Path temporary = privateState.resolve(stem + ".tmp");
        Files.writeString(temporary, GSON.toJson(input));
        nativeMousePending = input;
        Files.move(temporary, privateState.resolve(stem + ".request.json"));
    }

    private static void queueNativeButton(Screen screen, String action, String name) throws Exception {
        Button button = findButton(screen, name);
        queueNativeMouse(screen, action, new PickerLayout.Rect(button.getX(), button.getY(), button.getWidth(), button.getHeight()));
    }

    private static boolean nativeMouseComplete() throws Exception {
        require(BETA4_NATIVE, "Native acknowledgement read outside its scope");
        if (nativeMousePending == null) return true;
        int sequence = nativeMousePending.get("sequence").getAsInt();
        Path receiptPath = privateState.resolve("native-mouse-" + sequence + ".ack.json");
        if (!Files.isRegularFile(receiptPath)) return false;
        JsonObject receipt = JsonParser.parseString(Files.readString(receiptPath)).getAsJsonObject();
        require(receipt.get("passed").getAsBoolean(), "Native mouse driver failed: " + receipt);
        require(receipt.get("sequence").getAsInt() == sequence
                        && receipt.get("pixelX").getAsInt() == nativeMousePending.get("pixelX").getAsInt()
                        && receipt.get("pixelY").getAsInt() == nativeMousePending.get("pixelY").getAsInt()
                        && receipt.get("windowWidth").getAsInt() == 1280 && receipt.get("windowHeight").getAsInt() == 720
                        && nativeMousePending.get("inputType").getAsString().equals(receipt.get("inputType").getAsString())
                        && "X11 XTEST".equals(receipt.get("method").getAsString()),
                "Native mouse receipt differs from the visible target");
        nativeMousePending.add("nativeReceipt", receipt);
        nativeMousePending.addProperty("screenAfter", Minecraft.getInstance().screen == null
                ? "gameplay" : Minecraft.getInstance().screen.getClass().getSimpleName());
        nativeMousePending.addProperty("selectedAfter", Minecraft.getInstance().screen instanceof PickerScreen picker
                ? picker.selectedEntryIdForTest() : confirmedView.id());
        NATIVE_MOUSE_INPUTS.add(nativeMousePending);
        nativeMousePending = null;
        return true;
    }

    private static String focusedName(PickerScreen screen) {
        return screen.getFocused() instanceof Button button ? button.getMessage().getString() : "none";
    }
    private static void pressKey(PickerScreen screen, int key, String action) {
        require(!BETA4_NATIVE, "Native input scope must not use direct keyboard helpers");
        require(COMPACT, "Unexpected compact keyboard input in another scope");
        JsonObject input = new JsonObject();
        input.addProperty("action", action);
        input.addProperty("focusBefore", focusedName(screen));
        input.addProperty("selectedBefore", screen.selectedEntryIdForTest());
        boolean returned = screen.keyPressed(key, 0, 0);
        input.addProperty("focusAfter", focusedName(screen));
        input.addProperty("selectedAfter", screen.selectedEntryIdForTest());
        input.addProperty("dispatchedToActualScreen", true);
        input.addProperty("keyPressedReturned", returned);
        input.addProperty("guiScale", Minecraft.getInstance().getWindow().getGuiScale());
        KEY_INPUTS.add(input);
        // Observe Tab's focus effect directly instead of treating the handler's
        // return value as proof of navigation. Never set focus from the probe.
        if (key == GLFW.GLFW_KEY_TAB) {
            require("Back".equals(input.get("focusBefore").getAsString())
                            && "Confirm choice".equals(input.get("focusAfter").getAsString()),
                    "Actual Tab input did not move focus from Back to Confirm choice");
        } else require(returned, "Actual screen did not handle keyboard input: " + action);
    }

    private static Button findButton(Screen screen, String text) {
        return screen.children().stream().filter(Button.class::isInstance).map(Button.class::cast)
                .filter(candidate -> candidate.visible && candidate.active && text.equals(candidate.getMessage().getString()))
                .findFirst().orElseThrow(() -> new IllegalStateException("Active button missing: " + text));
    }
    private static void clickButton(PickerScreen screen, String text) {
        require(!BETA4_NATIVE, "Native input scope must not call screen.mouseClicked directly");
        Button button = findButton(screen, text);
        double x = button.getX() + button.getWidth() / 2.0, y = button.getY() + button.getHeight() / 2.0;
        if (phase.equals(SCALE3)) {
            var window = Minecraft.getInstance().getWindow();
            require(button.getX() >= 0 && button.getY() >= 0
                    && button.getX() + button.getWidth() <= window.getGuiScaledWidth()
                    && button.getY() + button.getHeight() <= window.getGuiScaledHeight(), "Confirmation button is clipped at GUI scale 3");
            JsonObject hit = new JsonObject();
            hit.addProperty("button", text);
            hit.addProperty("logicalX", x);
            hit.addProperty("logicalY", y);
            hit.addProperty("physicalX", x * window.getGuiScale());
            hit.addProperty("physicalY", y * window.getGuiScale());
            hit.addProperty("guiScale", window.getGuiScale());
            hit.addProperty("fullyInsideWindow", true);
            if (CLEARANCE && (text.equals("Back") || text.equals("Confirm choice"))) {
                int toastLeft = window.getGuiScaledWidth() - CobblemonClient.INSTANCE.getOverlay().getStarterToast().width();
                require(button.getX() + button.getWidth() <= toastLeft - 8, "Clicked confirmation button overlaps the toast column");
                hit.addProperty("outsideNativeReminderColumn", true);
            }
            CLICK_HITS.add(hit);
        }
        require(screen.mouseClicked(x, y, 0), "Button click not handled: " + text);
        screen.mouseReleased(x, y, 0);
    }
    private static boolean settled() { return ticks - stageTick >= 12 && frames > stageFrame; }
    private static void move(Stage next) { stage = next; stageTick = ticks; stageFrame = frames; }
    private static void require(boolean condition, String message) { if (!condition) throw new IllegalStateException(message); }
    private static String digest(byte[] bytes) throws Exception {
        return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
    }

    private static void capture(String name, String scenario, Stage next, boolean pickerRequired) {
        captureName = name; captureScenario = scenario; afterCapture = next; capturePicker = pickerRequired;
        move(Stage.CAPTURE_WAIT);
    }
    private static void frame(RenderFrameEvent.Post event) {
        if (finished) return;
        if (BETA4_REJOIN && nativeRejoinRequested && claimScreen(Minecraft.getInstance().screen)) {
            finish(false, new IllegalStateException("A second claim screen was rendered after native rejoin"));
            return;
        }
        frames++;
        if (stage != Stage.CAPTURE_WAIT || frames <= stageFrame + 2) return;
        Minecraft minecraft = Minecraft.getInstance();
        try {
            require(!capturePicker || minecraft.screen instanceof PickerScreen, "Picker disappeared before original capture");
            if ((CLEARANCE || COMPACT || BETA4_MOUSE) && minecraft.screen instanceof PickerScreen screen && Boolean.TRUE.equals(field(screen, "confirming")))
                verifyConfirmationClearance(screen);
            Files.createDirectories(output);
            Path path = output.resolve(captureName);
            try (NativeImage image = Screenshot.takeScreenshot(minecraft.getMainRenderTarget())) { image.writeToFile(path); }
            JsonObject capture = new JsonObject();
            capture.addProperty("file", phase + "/" + captureName);
            capture.addProperty("phase", phase);
            capture.addProperty("scenario", captureScenario);
            capture.addProperty("originalInGameCapture", true);
            capture.addProperty("sha256", digest(Files.readAllBytes(path)));
            capture.addProperty("runId", System.getenv("GITHUB_RUN_ID"));
            capture.addProperty("harnessCommit", System.getenv("GITHUB_SHA"));
            capture.addProperty("candidateCommit", System.getenv("EASIER_STARTER_CANDIDATE_COMMIT"));
            capture.addProperty("jarSha256", System.getProperty("easierstarter.ci.artifactSha256"));
            capture.addProperty("physicalWidth", minecraft.getWindow().getWidth());
            capture.addProperty("physicalHeight", minecraft.getWindow().getHeight());
            capture.addProperty("guiScale", minecraft.getWindow().getGuiScale());
            if (BETA4_NATIVE) {
                boolean worldAttached = minecraft.level != null && minecraft.player != null;
                boolean disconnectedCapture = BETA4_REJOIN && "native-disconnected.png".equals(captureName);
                require(disconnectedCapture ? !worldAttached && minecraft.getConnection() == null : worldAttached,
                        "Capture does not match its connected/disconnected state");
                capture.addProperty("worldAttachedDuringCapture", worldAttached);
                capture.addProperty("screen", minecraft.screen == null ? "gameplay" : minecraft.screen.getClass().getSimpleName());
                capture.addProperty("inputRoute", "Native X11 XTEST events delivered through the Minecraft window");
            }
            if (minecraft.screen instanceof PickerScreen screen) {
                capture.addProperty("adminPreview", screen.stateForTest().preview());
                capture.addProperty("selectedEntryId", screen.selectedEntryIdForTest());
                capture.add("shownDescriptor", GSON.toJsonTree(screen.stateForTest().entries().get(screen.selectedEntryIdForTest())));
                capture.addProperty("spriteCacheSize", screen.spriteCacheSizeForTest());
                if ((CLEARANCE || COMPACT || BETA4_MOUSE) && Boolean.TRUE.equals(field(screen, "confirming")))
                    capture.add("confirmationClearance", RESULT.getAsJsonObject("confirmationClearance").deepCopy());
            }
            CAPTURES.add(capture);
            move(afterCapture);
        } catch (Throwable failure) { finish(false, failure); }
    }

    private static void finish(boolean passed, Throwable failure) {
        if (finished) return;
        finished = true;
        RESULT.addProperty("passed", passed);
        RESULT.addProperty("grantAcknowledgments", successes);
        RESULT.addProperty("errorAcknowledgments", errors);
        RESULT.addProperty("stage", stage.name());
        RESULT.addProperty("elapsedSeconds", (System.nanoTime() - startedNanos) / 1_000_000_000.0);
        if (failure != null) {
            RESULT.addProperty("failure", failure.toString());
            LOGGER.error("Focused real-client phase failed: {} at {}", phase, stage, failure);
        }
        try {
            Files.createDirectories(output);
            Files.writeString(output.resolve("result.json"), GSON.toJson(RESULT) + "\n");
        } catch (Exception e) { LOGGER.error("Cannot write focused client result", e); }
        Minecraft.getInstance().stop();
    }

    private enum Stage {
        BACK_FIRST_CONFIRM_WAIT, BACK_CANCEL_START, BACK_CANCEL_WAIT, BACK_SELECT_NEW,
        WAIT_JOIN, SETUP_WAIT, STALE_WAIT, OPEN_WAIT, SELECT_ALOLA, ALOLA_WAIT, SELECT_GALAR, GALAR_WAIT,
        SELECT_PALDEA, PALDEA_WAIT, RANDOM_START, RANDOM_WAIT, SAVE_UNCONFIRMED, CONFIRM_OPEN, CONFIRM_PANEL,
        CONFIRM_CANCEL, SCALE3_NAMED_WAIT, SCALE3_CANCEL_SETTLE, COMPACT_NAMED_WAIT, COMPACT_KEY_COMMIT, NATIVE_NAMED_WAIT, NATIVE_CONFIRM_WAIT, NATIVE_COMMIT_START, NATIVE_COMMIT_WAIT, CONFIRM_COMMIT, CONFIRM_REOPEN_WAIT, GRANT_WAIT, POST_REPLAY_START, POST_REPLAY_WAIT, ADMIN_OPEN,
        ADMIN_WAIT, ADMIN_FORM_WAIT, ADMIN_FORGE, ADMIN_FORGE_WAIT, FINISH_WAIT, CAPTURE_WAIT,
        NATIVE_PAUSE_START, NATIVE_PAUSE_WAIT, NATIVE_DISCONNECT_WAIT, NATIVE_SERVER_MENU, NATIVE_MULTIPLAYER_WAIT,
        NATIVE_DIRECT_WAIT, NATIVE_ADDRESS_WAIT, NATIVE_REJOIN_WAIT, NATIVE_REJOIN_OBSERVE
    }
}
