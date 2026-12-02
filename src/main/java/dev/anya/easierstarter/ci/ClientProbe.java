package dev.anya.easierstarter.ci;

import com.cobblemon.mod.common.client.CobblemonClient;
import com.cobblemon.mod.common.pokemon.Pokemon;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.mojang.blaze3d.platform.NativeImage;
import dev.anya.easierstarter.client.PickerScreen;
import dev.anya.easierstarter.core.Roster;
import dev.anya.easierstarter.network.PickerState;
import dev.anya.easierstarter.network.StarterNetwork;
import dev.anya.easierstarter.ui.PickerLayout;
import dev.anya.easierstarter.ui.RouletteLayout;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.lang.reflect.Field;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import java.util.function.Consumer;
import net.minecraft.client.Minecraft;
import net.minecraft.client.Screenshot;
import net.minecraft.client.gui.components.Button;
import net.neoforged.neoforge.client.event.ClientTickEvent;
import net.neoforged.neoforge.client.event.RenderFrameEvent;
import net.neoforged.neoforge.common.NeoForge;
import org.lwjgl.glfw.GLFW;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** Actual rendered client and real TCP transport; CI helpers are excluded from the packaged addon. */
public final class ClientProbe {
    private static final Logger LOGGER = LoggerFactory.getLogger("easierstarter/ci-client");
    private static final List<Case> CASES = cases();
    private static final JsonObject RESULT = new JsonObject();
    private static final JsonArray CASE_RESULTS = new JsonArray();
    private static final JsonArray MESSAGES = new JsonArray();
    private static final JsonArray CAPTURES = new JsonArray();
    private static Stage stage = Stage.WAIT_JOIN;
    private static Stage afterCapture;
    private static boolean initialized;
    private static boolean finished;
    private static boolean captureNeedsPicker;
    private static long startedNanos;
    private static long joinedNanos;
    private static long ticks;
    private static long frames;
    private static long stageTick;
    private static long stageFrame;
    private static int caseIndex;
    private static int errorCount;
    private static int successCount;
    private static int errorBaseline;
    private static int successBaseline;
    private static String previousSession = "";
    private static String lastError = "";
    private static String captureName;
    private static String captureScenario;
    private static JsonObject currentEvidence;
    private static PickerState confirmedState;
    private static PickerState.EntryView confirmedView;
    private static UUID clientPokemonUuid;
    private static Path output;
    private static double dragX;
    private static double dragY;
    private static double dragBefore;
    private static int snappedIndex;
    private static PickerState worldBaselineState;
    private static boolean worldBaselineComplete;
    private static int[] worldBaselinePixels;
    private static String beforeRapidInspectionToken;

    private ClientProbe() {}

    public static void initialize() {
        if ("1".equals(System.getenv("EASIER_STARTER_RECONNECT"))) {
            UnyieldingReconnectClient.initialize();
            return;
        }
        if (!Boolean.getBoolean("easierstarter.ci.client") || initialized) return;
        initialized = true;
        startedNanos = System.nanoTime();
        output = Minecraft.getInstance().gameDirectory.toPath().resolve("ci-client");
        RESULT.addProperty("scope", "Actual rendered Minecraft/NeoForge client using the packaged addon JAR, automated screen input, software OpenGL and real loopback TCP to a disposable server");
        RESULT.addProperty("syntheticFixture", true);
        RESULT.addProperty("fullUnyieldingPackGameplay", false);
        RESULT.addProperty("separateVisualDemo", false);
        RESULT.addProperty("commit", System.getenv("GITHUB_SHA"));
        RESULT.addProperty("runId", System.getenv("GITHUB_RUN_ID"));
        RESULT.addProperty("serverPartyAndLedgerVerification", "Launcher requires matching client/server identity fingerprint, current roster entry and committed receipt after disconnect");
        RESULT.add("cases", CASE_RESULTS);
        RESULT.add("messages", MESSAGES);
        RESULT.add("captures", CAPTURES);
        Consumer<PickerState> receiver = StarterNetwork.clientReceiver;
        StarterNetwork.clientReceiver = state -> {
            if (state != null) {
                JsonObject message = new JsonObject();
                message.addProperty("tick", ticks);
                message.addProperty("status", state.status());
                message.addProperty("message", state.message());
                MESSAGES.add(message);
                if ("error".equals(state.status())) { errorCount++; lastError = state.message(); }
                if ("success".equals(state.status())) successCount++;
            }
            receiver.accept(state);
        };
        NeoForge.EVENT_BUS.addListener(ClientProbe::tick);
        NeoForge.EVENT_BUS.addListener(ClientProbe::frame);
        LOGGER.info("Rendered roulette acceptance enabled; outputs: {}", output);
    }

    private static List<Case> cases() {
        List<Case> result = new ArrayList<>();
        for (int count : new int[]{15, 16, 20}) {
            for (int scale = 1; scale <= 4; scale++) {
                result.add(new Case(count, scale, scale == 4 ? 1920 : 1280, scale == 4 ? 1080 : 720));
            }
        }
        result.add(new Case(20, 2, 640, 480));
        return List.copyOf(result);
    }

    private static void tick(ClientTickEvent.Post event) {
        if (finished) return;
        ticks++;
        Minecraft minecraft = Minecraft.getInstance();
        try {
            if (joinedNanos == 0 && System.nanoTime() - startedNanos > 240_000_000_000L)
                throw new IllegalStateException("Client did not join the disposable server within 240 seconds");
            if (joinedNanos != 0 && System.nanoTime() - joinedNanos > 240_000_000_000L)
                throw new IllegalStateException("Client acceptance exceeded 240 seconds after joining at " + stage);
            switch (stage) {
                case WAIT_JOIN -> {
                    if (minecraft.player != null && minecraft.level != null && minecraft.getConnection() != null) {
                        joinedNanos = System.nanoTime();
                        minecraft.options.pauseOnLostFocus = false;
                        move(Stage.JOIN_SETTLE);
                    }
                }
                case JOIN_SETTLE -> {
                    if (!settled()) return;
                    List<Pokemon> initialParty = clientParty();
                    if (initialParty == null) return;
                    RESULT.add("packagedArtifact", new GsonBuilder().create().toJsonTree(PackagedArtifactEvidence.verify()));
                    require(initialParty.isEmpty(), "Disposable client did not begin with an empty party");
                    RESULT.addProperty("clientPartyAvailableBefore", true);
                    RESULT.addProperty("clientPartyCountBefore", 0);
                    var original = (net.minecraft.client.gui.screens.Screen) Class.forName(
                            "com.cobblemon.mod.common.client.gui.startselection.StarterSelectionScreen")
                            .getConstructor(List.class).newInstance(List.of());
                    minecraft.setScreen(original);
                    require(minecraft.screen != original, "Original Cobblemon screen bypassed the replacement hook");
                    RESULT.addProperty("originalStarterScreenIntercepted", true);
                    move(Stage.START_CASE);
                }
                case START_CASE -> startCase(minecraft);
                case WINDOW_RESIZE_SETTLE -> {
                    if (!settled()) return;
                    Case current = currentCase();
                    require(minecraft.getWindow().getWidth() == current.physicalWidth()
                                    && minecraft.getWindow().getHeight() == current.physicalHeight(), "Framebuffer resize did not settle");
                    minecraft.options.guiScale().set(current.scale());
                    minecraft.resizeDisplay();
                    move(Stage.RESIZE_SETTLE);
                }
                case RESIZE_SETTLE -> {
                    if (!settled()) return;
                    require(Math.abs(minecraft.getWindow().getGuiScale() - currentCase().scale()) < 0.001,
                            "GUI scale mismatch: wanted " + currentCase().scale() + ", effective " + minecraft.getWindow().getGuiScale());
                    previousSession = minecraft.screen instanceof PickerScreen screen ? screen.stateForTest().sessionId() : "";
                    StarterNetwork.send("OPEN", "", "", "", "");
                    move(Stage.OPEN_WAIT);
                }
                case OPEN_WAIT -> {
                    if (!settled() || !(minecraft.screen instanceof PickerScreen screen)
                            || Objects.equals(previousSession, screen.stateForTest().sessionId())) return;
                    require(fixtureRegion(screen, currentCase()).entries().size() == currentCase().count(), "Wrong fixture entry count");
                    require(!screen.stateForTest().preview(), "Client acceptance needs a real eligible grant session");
                    require(screen.spriteFramesForTest() > 0, "Strip did not render pixel sprites before selection");
                    assertNoGrant("opening and rendering the strip");
                    currentEvidence = caseEvidence(minecraft);
                    currentEvidence.addProperty("spriteDrawsBeforeFirstSelection", screen.spriteFramesForTest());
                    PickerLayout.Rect tab = screen.regionTabBoundsForTest(currentCase().regionId());
                    require(tab != null && !tab.isEmpty(), "Fixture region tab is not visible");
                    double tabX = tab.x() + tab.width() / 2.0;
                    double tabY = tab.y() + tab.height() / 2.0;
                    require(screen.mouseClicked(tabX, tabY, 0), "Region tab click was not handled");
                    screen.mouseReleased(tabX, tabY, 0);
                    require(currentCase().firstId().equals(screen.selectedEntryIdForTest()), "Region tab did not select the first ordered entry");
                    currentEvidence.addProperty("regionSelectedByActualTabClick", true);
                    move(Stage.FIRST_INSPECT_WAIT);
                }
                case FIRST_INSPECT_WAIT -> {
                    PickerScreen screen = picker(minecraft);
                    if (!settled() || !ready(screen, currentCase().firstId()) || !screen.layoutForTest().isSettled()) return;
                    if (caseIndex == 0 && !worldBaselineComplete) {
                        worldBaselineState = screen.stateForTest();
                        minecraft.setScreen(null);
                        capture("world-baseline-no-picker.png", "Same disposable daylight world and camera with no screen, for outside-chrome pixel comparison", Stage.RESTORE_WORLD_PICKER, false);
                        return;
                    }
                    RouletteLayout layout = screen.layoutForTest();
                    require(layout.itemCount() == currentCase().count(), "Strip entry count mismatch");
                    PickerLayout.Rect visible = layout.visibleBounds(0);
                    require(!visible.isEmpty(), "First entry is not visible");
                    dragX = visible.x() + visible.width() / 2.0;
                    dragY = visible.y() + visible.height() / 2.0;
                    dragBefore = layout.scroll();
                    double beforeCellX = layout.cellBounds(0).x();
                    require(screen.mouseClicked(dragX, dragY, 0), "Strip did not accept drag start");
                    double delta = Math.min(layout.stride() * 0.70, layout.viewport().width() * 0.42);
                    dragX -= delta;
                    require(screen.mouseDragged(dragX, dragY, 0, -delta, 0), "Strip did not accept horizontal drag");
                    require(screen.isDraggingForTest(), "Strip is not in dragging state");
                    require(layout.scroll() > dragBefore + 1, "Strip did not move while mouse was held");
                    require(Math.abs((beforeCellX - layout.cellBounds(0).x()) - (layout.scroll() - dragBefore)) < 0.01,
                            "Draw geometry did not follow the drag position");
                    currentEvidence.addProperty("dragStartScroll", dragBefore);
                    currentEvidence.addProperty("dragHeldScroll", layout.scroll());
                    currentEvidence.addProperty("dragPixelDisplacement", beforeCellX - layout.cellBounds(0).x());
                    snappedIndex = layout.centerIndex();
                    assertNoGrant("dragging the strip");
                    if (caseIndex == 0 || caseIndex == CASES.size() - 1)
                        capture(currentCase().fileStem() + "_mid-drag.png", "Pixel sprites sliding with pointer held; selection is not a grant", Stage.RELEASE_DRAG, true);
                    else move(Stage.RELEASE_DRAG);
                }
                case RESTORE_WORLD_PICKER -> {
                    minecraft.setScreen(new PickerScreen(worldBaselineState));
                    move(Stage.WORLD_PICKER_SETTLE);
                }
                case WORLD_PICKER_SETTLE -> {
                    PickerScreen screen = picker(minecraft);
                    if (!settled() || !ready(screen, currentCase().firstId()) || screen.renderedPreviewFramesForTest() < 10) return;
                    worldBaselineComplete = true;
                    capture("world-visible-with-picker.png", "Same camera with picker open; outside-chrome pixels compared to the no-screen baseline", Stage.FIRST_INSPECT_WAIT, true);
                }
                case RELEASE_DRAG -> {
                    PickerScreen screen = picker(minecraft);
                    require(screen.mouseReleased(dragX, dragY, 0), "Strip did not accept drag release");
                    require(!screen.isDraggingForTest(), "Strip remained dragging after release");
                    move(Stage.DRAG_SNAP_WAIT);
                }
                case DRAG_SNAP_WAIT -> {
                    PickerScreen screen = picker(minecraft);
                    RouletteLayout layout = screen.layoutForTest();
                    String id = fixtureRegion(screen, currentCase()).entries().get(snappedIndex).id();
                    if (!settled() || !layout.isSettled() || !ready(screen, id)) return;
                    require(layout.centerIndex() == snappedIndex, "Drag snapped to a different highlighted index");
                    require(id.equals(screen.selectedEntryIdForTest()), "Snap changed the stable entry ID");
                    currentEvidence.addProperty("dragSnapIndex", snappedIndex);
                    currentEvidence.addProperty("dragSnapEntryId", id);
                    assertNoGrant("snapping and inspecting");
                    PickerLayout.Rect viewport = layout.viewport();
                    require(screen.mouseScrolled(viewport.x() + viewport.width() / 2.0,
                            viewport.y() + viewport.height() / 2.0, 0.0, -1000.0), "Strip did not handle wheel navigation");
                    move(Stage.LAST_SCROLL_WAIT);
                }
                case LAST_SCROLL_WAIT -> {
                    PickerScreen screen = picker(minecraft);
                    RouletteLayout layout = screen.layoutForTest();
                    if (!settled() || !layout.isSettled()) return;
                    int last = currentCase().count() - 1;
                    PickerLayout.Rect visible = layout.visibleBounds(last);
                    require(!visible.isEmpty(), "Final entry is not visible after horizontal scrolling");
                    double x = visible.x() + visible.width() / 2.0;
                    double y = visible.y() + visible.height() / 2.0;
                    require(layout.hitTest(x, y) == last, "Final-entry hitbox points to another entry");
                    require(layout.hitTest(layout.viewport().right(), y) == -1, "Invisible area right of the strip is clickable");
                    require(layout.hitTest(x, layout.viewport().bottom()) == -1, "Invisible area below the strip is clickable");
                    require(screen.mouseClicked(x, y, 0), "Final-entry click was not handled");
                    screen.mouseReleased(x, y, 0);
                    currentEvidence.addProperty("scroll", layout.scroll());
                    currentEvidence.addProperty("maxScroll", layout.maxScroll());
                    currentEvidence.addProperty("hitIndex", last);
                    currentEvidence.addProperty("clickedEntryId", currentCase().lastId());
                    move(Stage.LAST_INSPECT_WAIT);
                }
                case LAST_INSPECT_WAIT -> {
                    PickerScreen screen = picker(minecraft);
                    if (!settled() || !ready(screen, currentCase().lastId())) return;
                    verifyLastDescriptor(screen, currentCase());
                    screen.setFocused(null);
                    require(screen.keyPressed(GLFW.GLFW_KEY_HOME, 0, 0), "Home keyboard browsing was not handled");
                    move(Stage.KEY_HOME_WAIT);
                }
                case KEY_HOME_WAIT -> {
                    PickerScreen screen = picker(minecraft);
                    if (!settled() || !ready(screen, currentCase().firstId()) || !screen.layoutForTest().isSettled()) return;
                    require(screen.layoutForTest().centerIndex() == 0, "Home did not center first entry");
                    screen.setFocused(null);
                    require(screen.keyPressed(GLFW.GLFW_KEY_END, 0, 0), "End keyboard browsing was not handled");
                    move(Stage.MODEL_SETTLE);
                }
                case MODEL_SETTLE -> {
                    PickerScreen screen = picker(minecraft);
                    if (!settled() || !ready(screen, currentCase().lastId()) || !screen.layoutForTest().isSettled()
                            || screen.renderedPreviewFramesForTest() < 10) return;
                    verifyLastDescriptor(screen, currentCase());
                    require(((String) field(screen, "modelError")).isBlank(), "Center model rendering failed");
                    require(field(screen, "selectedModel") != null, "Center model is absent");
                    require(screen.renderedSpriteIdsForTest().contains(currentCase().lastId()), "Regional-form pixel sprite was not rendered");
                    require(screen.spriteFailureCountForTest() == 0, "A visible pixel sprite failed to render");
                    require(screen.spriteCacheSizeForTest() <= 32, "Pixel sprite cache exceeded its bound");
                    PickerLayout.Rect model = screen.modelBoundsForTest();
                    require(model != null && Math.abs(model.x() + model.width() / 2.0 - screen.width / 2.0) <= 2,
                            "Highlighted model area is not centered");
                    assertNoGrant("wheel, mouse, Home/End and model browsing");
                    currentEvidence.addProperty("completedModelRenderFrames", screen.renderedPreviewFramesForTest());
                    currentEvidence.addProperty("completedSpriteDraws", screen.spriteFramesForTest());
                    currentEvidence.addProperty("spriteFailures", screen.spriteFailureCountForTest());
                    currentEvidence.addProperty("spriteCacheSize", screen.spriteCacheSizeForTest());
                    currentEvidence.addProperty("keyboardFirstAndLastPassed", true);
                    currentEvidence.addProperty("browsingPartyCount", 0);
                    currentEvidence.addProperty("centeredModel", true);
                    currentEvidence.addProperty("spriteFormEntryRendered", currentCase().lastId());
                    capture(currentCase().fileStem() + ".png", "Final starter centered after drag/snap, wheel, mouse selection and Home/End; world visible", Stage.FINISH_CASE, true);
                }
                case CAPTURE_WAIT -> { /* Capture after actual rendering, never reconstruct screenshots. */ }
                case FINISH_CASE -> {
                    currentEvidence.addProperty("screenshot", currentCase().fileStem() + ".png");
                    CASE_RESULTS.add(currentEvidence);
                    currentEvidence = null;
                    if (caseIndex + 1 < CASES.size()) { caseIndex++; move(Stage.START_CASE); }
                    else move(Stage.SEND_STALE_TOKEN);
                }
                case SEND_STALE_TOKEN -> {
                    PickerScreen screen = picker(minecraft);
                    confirmedState = screen.stateForTest();
                    errorBaseline = errorCount;
                    StarterNetwork.send("CHOOSE", confirmedState.sessionId(), confirmedState.revision(),
                            currentCase().regionId(), currentCase().lastId(), UUID.randomUUID().toString());
                    move(Stage.STALE_REJECT_WAIT);
                }
                case STALE_REJECT_WAIT -> {
                    if (!settled() || errorCount <= errorBaseline) return;
                    PickerScreen screen = picker(minecraft);
                    assertNoGrant("a stale confirmation token");
                    require(Boolean.TRUE.equals(field(screen, "inspectionRejected")), "Client did not invalidate rejected inspection");
                    RESULT.addProperty("staleTokenRejected", true);
                    RESULT.addProperty("staleTokenMessage", lastError);
                    screen.selectEntryForTest(currentCase().lastId());
                    move(Stage.RAPID_ABA_START);
                }
                case RAPID_ABA_START -> {
                    PickerScreen screen = picker(minecraft);
                    if (!settled() || !ready(screen, currentCase().lastId()) || !screen.layoutForTest().isSettled()) return;
                    beforeRapidInspectionToken = screen.stateForTest().inspectionToken();
                    screen.setFocused(null);
                    require(screen.keyPressed(GLFW.GLFW_KEY_HOME, 0, 0), "Rapid A-to-B keyboard preview was not handled");
                    require(currentCase().firstId().equals(screen.selectedEntryIdForTest()), "Rapid preview did not highlight B");
                    require(screen.keyPressed(GLFW.GLFW_KEY_END, 0, 0), "Rapid B-to-A keyboard preview was not handled");
                    require(currentCase().lastId().equals(screen.selectedEntryIdForTest()), "Rapid preview did not return to A");
                    // Queue a second B/A pair before any response is processed. A1
                    // can clear the expected ID before B2/A2 arrive; the displayed
                    // model must still follow A2's actual descriptor and token.
                    require(screen.keyPressed(GLFW.GLFW_KEY_HOME, 0, 0), "Second rapid B preview was not handled");
                    require(screen.keyPressed(GLFW.GLFW_KEY_END, 0, 0), "Second rapid A preview was not handled");
                    assertNoGrant("rapid A-to-B-to-A browsing before network replies");
                    move(Stage.RAPID_ABA_WAIT);
                }
                case RAPID_ABA_WAIT -> {
                    PickerScreen screen = picker(minecraft);
                    if (!settled() || !ready(screen, currentCase().lastId()) || !screen.layoutForTest().isSettled()
                            || screen.renderedPreviewFramesForTest() < 10) return;
                    PickerState incoming = screen.stateForTest();
                    require(!Objects.equals(beforeRapidInspectionToken, incoming.inspectionToken()),
                            "Rapid A-to-B-to-A reused the obsolete A inspection token");
                    require(Objects.equals(screen.modelViewForTest(), incoming.entries().get(currentCase().lastId())),
                            "Rapid A-to-B-to-A left a model descriptor from an older inspection");
                    require(Objects.equals(screen.modelInspectionTokenForTest(), incoming.inspectionToken()),
                            "Rapid A-to-B-to-A model does not belong to the current server candidate");
                    require(screen.confirmButtonForTest().active, "Matching final A inspection did not enable confirmation");
                    assertNoGrant("rapid A-to-B-to-A response settlement");
                    RESULT.addProperty("rapidABAKeyboardRoundTripPassed", true);
                    RESULT.addProperty("rapidABAFinalInspectionRenewed", true);
                    RESULT.addProperty("rapidABAModelMatchesLatestServerDescriptorAndToken", true);
                    move(Stage.RANDOM_START);
                }
                case RANDOM_START -> {
                    PickerScreen screen = picker(minecraft);
                    if (!settled() || !ready(screen, currentCase().lastId())) return;
                    require(!fixtureRegion(screen, currentCase()).randomStarter(), "Fixture must keep legacy random policy disabled");
                    clickButton(screen, "Random");
                    require(Boolean.TRUE.equals(field(screen, "pendingRandom")), "Random button did not request a server result");
                    assertNoGrant("requesting Random");
                    move(Stage.RANDOM_WAIT);
                }
                case RANDOM_WAIT -> {
                    PickerScreen screen = picker(minecraft);
                    if (!settled() || Boolean.TRUE.equals(field(screen, "pendingRandom"))) return;
                    String selectedId = screen.selectedEntryIdForTest();
                    if (selectedId == null || !ready(screen, selectedId) || screen.renderedPreviewFramesForTest() < 10
                            || !screen.layoutForTest().isSettled()) return;
                    require(!"__random__".equals(selectedId), "Random returned an unresolved surprise placeholder");
                    confirmedView = screen.stateForTest().entries().get(selectedId);
                    require(confirmedView != null && screen.stateForTest().roster().regions().stream()
                                    .flatMap(region -> region.entries().stream()).anyMatch(entry -> entry.id().equals(selectedId)),
                            "Random result is not in the current server roster");
                    require(screen.spriteFailureCountForTest() == 0 && screen.spriteCacheSizeForTest() <= 32,
                            "Random result pixel sprite failed or exceeded cache bound");
                    require(screen.renderedSpriteIdsForTest().contains(selectedId), "Random result pixel sprite was not drawn");
                    assertNoGrant("showing Random result");
                    RESULT.addProperty("randomResultEntryId", selectedId);
                    RESULT.addProperty("randomResultSpecies", confirmedView.speciesId());
                    RESULT.addProperty("randomResultForm", confirmedView.formName());
                    RESULT.addProperty("randomResultLevel", confirmedView.level());
                    RESULT.addProperty("randomResultShownBeforeConfirmation", true);
                    RESULT.addProperty("randomAvailableWithoutLegacyRegionFlag", true);
                    capture("random-result-before-confirm.png", "Concrete server-randomized result shown before confirmation; no starter granted", Stage.CONFIRM_OPEN, true);
                }
                case CONFIRM_OPEN -> {
                    PickerScreen screen = picker(minecraft);
                    clickButton(screen, "Confirm");
                    require(Boolean.TRUE.equals(field(screen, "confirming")), "Confirm button did not open confirmation");
                    assertNoGrant("opening confirmation");
                    move(Stage.CONFIRM_SETTLE);
                }
                case CONFIRM_SETTLE -> {
                    if (!settled()) return;
                    capture("confirmation-before-grant.png", "Explicit confirmation of the shown Random result; Minecraft world stays visible", Stage.CONFIRM_CANCEL, true);
                }
                case CONFIRM_CANCEL -> {
                    PickerScreen screen = picker(minecraft);
                    clickButton(screen, "Back");
                    require(Boolean.FALSE.equals(field(screen, "confirming")), "Back did not cancel confirmation");
                    require(confirmedView.id().equals(screen.selectedEntryIdForTest()), "Canceling changed the shown Random result");
                    assertNoGrant("canceling confirmation");
                    RESULT.addProperty("confirmationCancelDidNotGrant", true);
                    move(Stage.SEND_CONFIRMED_CHOICE);
                }
                case SEND_CONFIRMED_CHOICE -> {
                    if (!settled()) return;
                    PickerScreen screen = picker(minecraft);
                    require(ready(screen, confirmedView.id()), "Random result lost server authorization before confirmation");
                    confirmedState = screen.stateForTest();
                    successBaseline = successCount;
                    clickButton(screen, "Confirm");
                    clickButton(screen, "Confirm choice");
                    require(Boolean.TRUE.equals(field(screen, "pendingGrant")), "Final confirmation did not send the grant request");
                    move(Stage.GRANT_WAIT);
                }
                case GRANT_WAIT -> {
                    if (!settled() || successCount <= successBaseline || minecraft.screen instanceof PickerScreen) return;
                    List<Pokemon> syncedParty = clientParty();
                    if (syncedParty == null || syncedParty.isEmpty()) return;
                    require(successCount == 1, "Unexpected extra success acknowledgment");
                    verifyClientParty();
                    RESULT.addProperty("confirmedEntryId", confirmedView.id());
                    RESULT.addProperty("confirmedRegionId", confirmedView.regionId());
                    RESULT.addProperty("serverAcknowledgedGrant", true);
                    RESULT.addProperty("pickerClosedAfterGrant", true);
                    RESULT.addProperty("randomPreviewMatchesGrantedPokemon", true);
                    capture("after-confirm-world.png", "Picker closed after confirmed Random grant; actual synchronized party verified in results", Stage.SEND_DUPLICATES, false);
                }
                case SEND_DUPLICATES -> {
                    errorBaseline = errorCount;
                    for (int replay = 0; replay < 2; replay++) StarterNetwork.send("CHOOSE", confirmedState.sessionId(),
                            confirmedState.revision(), confirmedView.regionId(), confirmedView.id(), confirmedState.inspectionToken());
                    move(Stage.DUPLICATE_REJECT_WAIT);
                }
                case DUPLICATE_REJECT_WAIT -> {
                    if (!settled() || errorCount < errorBaseline + 2) return;
                    require(successCount == 1, "Replayed grant received another success acknowledgment");
                    require(!(minecraft.screen instanceof PickerScreen), "Replayed grant reopened the picker");
                    verifyClientParty();
                    RESULT.addProperty("duplicateRequestsRejected", 2);
                    errorBaseline = errorCount;
                    StarterNetwork.send("OPEN", "", "", "", "");
                    move(Stage.PRIOR_PICK_WAIT);
                }
                case PRIOR_PICK_WAIT -> {
                    if (!settled() || errorCount <= errorBaseline) return;
                    require(!(minecraft.screen instanceof PickerScreen), "Prior starter pick was allowed to reopen granting");
                    require(successCount == 1, "Prior-pick check changed grant acknowledgments");
                    verifyClientParty();
                    RESULT.addProperty("priorPickOpenRejected", true);
                    finish(true, null);
                }
            }
        } catch (Throwable failure) { finish(false, failure); }
    }

    private static JsonObject caseEvidence(Minecraft minecraft) {
        JsonObject evidence = new JsonObject();
        evidence.addProperty("requestedEntries", currentCase().count());
        evidence.addProperty("requestedGuiScale", currentCase().scale());
        evidence.addProperty("effectiveGuiScale", minecraft.getWindow().getGuiScale());
        evidence.addProperty("physicalWidth", minecraft.getWindow().getWidth());
        evidence.addProperty("physicalHeight", minecraft.getWindow().getHeight());
        evidence.addProperty("guiWidth", minecraft.getWindow().getGuiScaledWidth());
        evidence.addProperty("guiHeight", minecraft.getWindow().getGuiScaledHeight());
        return evidence;
    }

    private static void startCase(Minecraft minecraft) {
        Case current = currentCase();
        GLFW.glfwSetWindowSize(minecraft.getWindow().getWindow(), current.physicalWidth(), current.physicalHeight());
        minecraft.resizeDisplay();
        LOGGER.info("Client roulette case {} / {}: {}", caseIndex + 1, CASES.size(), current.fileStem());
        move(Stage.WINDOW_RESIZE_SETTLE);
    }

    private static void capture(String name, String scenario, Stage next, boolean pickerRequired) {
        captureName = name;
        captureScenario = scenario;
        afterCapture = next;
        captureNeedsPicker = pickerRequired;
        move(Stage.CAPTURE_WAIT);
    }

    private static void frame(RenderFrameEvent.Post event) {
        if (finished) return;
        frames++;
        if (stage != Stage.CAPTURE_WAIT || frames <= stageFrame + 1) return;
        Minecraft minecraft = Minecraft.getInstance();
        try {
            require(!captureNeedsPicker || minecraft.screen instanceof PickerScreen, "Picker disappeared before capture");
            Files.createDirectories(output);
            Path path = output.resolve(captureName);
            try (NativeImage image = Screenshot.takeScreenshot(minecraft.getMainRenderTarget())) {
                if (captureName.equals("world-baseline-no-picker.png")) worldBaselinePixels = worldSample(image);
                if (captureName.equals("world-visible-with-picker.png")) verifyUndimmedWorld(image);
                image.writeToFile(path);
            }
            JsonObject capture = caseEvidence(minecraft);
            capture.addProperty("file", captureName);
            capture.addProperty("scenario", captureScenario);
            capture.addProperty("renderFrame", frames);
            capture.addProperty("sha256", HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(Files.readAllBytes(path))));
            capture.addProperty("originalInGameCapture", true);
            capture.addProperty("commit", System.getenv("GITHUB_SHA"));
            capture.addProperty("runId", System.getenv("GITHUB_RUN_ID"));
            capture.addProperty("jarSha256", System.getProperty("easierstarter.ci.artifactSha256"));
            if (minecraft.screen instanceof PickerScreen screen) {
                capture.addProperty("selectedEntryId", screen.selectedEntryIdForTest());
                capture.addProperty("dragging", screen.isDraggingForTest());
                capture.addProperty("stripScroll", screen.layoutForTest().scroll());
                capture.addProperty("visibleRegionEntries", screen.layoutForTest().itemCount());
                PickerState.EntryView shown = screen.stateForTest().entries().get(screen.selectedEntryIdForTest());
                if (shown != null) {
                    capture.addProperty("visibleRegionId", shown.regionId());
                    capture.addProperty("shownSpecies", shown.speciesId());
                    capture.addProperty("shownForm", shown.formName());
                    capture.addProperty("shownLevel", shown.level());
                }
            }
            CAPTURES.add(capture);
            move(afterCapture);
        } catch (Throwable failure) { finish(false, failure); }
    }

    private static int[] worldSample(NativeImage image) {
        int[] result = new int[2 * 8 * 8];
        int index = 0;
        for (int side = 0; side < 2; side++) {
            int startX = side == 0 ? 12 : image.getWidth() - 20;
            int startY = image.getHeight() / 2;
            for (int y = startY; y < startY + 8; y++)
                for (int x = startX; x < startX + 8; x++) result[index++] = image.getPixelRGBA(x, y);
        }
        return result;
    }

    private static void verifyUndimmedWorld(NativeImage image) {
        require(worldBaselinePixels != null, "World baseline pixels missing");
        int[] withPicker = worldSample(image);
        double difference = 0;
        double baselineBrightness = 0;
        double pickerBrightness = 0;
        for (int i = 0; i < withPicker.length; i++) {
            for (int shift : new int[]{0, 8, 16}) {
                int before = (worldBaselinePixels[i] >>> shift) & 255;
                int after = (withPicker[i] >>> shift) & 255;
                difference += Math.abs(before - after);
                baselineBrightness += before;
                pickerBrightness += after;
            }
        }
        double averageDifference = difference / (withPicker.length * 3.0);
        double brightnessRatio = pickerBrightness / Math.max(1, baselineBrightness);
        RESULT.addProperty("outsideChromeWorldMeanChannelDifference", averageDifference);
        RESULT.addProperty("outsideChromeWorldBrightnessRatio", brightnessRatio);
        require(averageDifference <= 18.0 && brightnessRatio >= 0.94,
                "World outside screen chrome was dimmed or changed: average difference " + averageDifference + ", brightness ratio " + brightnessRatio);
        RESULT.addProperty("outsideChromeWorldUndimmed", true);
    }

    private static boolean ready(PickerScreen screen, String entryId) throws ReflectiveOperationException {
        PickerState state = screen.stateForTest();
        return entryId.equals(screen.selectedEntryIdForTest()) && entryId.equals(state.inspectedEntryId())
                && state.inspectionToken() != null && !state.inspectionToken().isBlank()
                && field(screen, "expectedInspectId") == null
                && Boolean.FALSE.equals(field(screen, "inspectionRejected"));
    }

    private static List<Pokemon> clientParty() {
        var storage = CobblemonClient.INSTANCE.getStorage();
        if (storage == null) return null;
        var party = storage.getParty();
        if (party == null || party.getSlots() == null
                || storage.getPartyStores().values().stream().noneMatch(registered -> registered == party)) return null;
        return party.getSlots().stream().filter(Objects::nonNull).toList();
    }

    private static void assertNoGrant(String action) {
        List<Pokemon> party = clientParty();
        require(party != null && party.isEmpty() && successCount == 0, "A starter was granted while " + action);
    }

    private static void verifyClientParty() throws Exception {
        List<Pokemon> party = clientParty();
        require(party != null && party.size() == 1, "Client party should contain exactly one starter");
        Pokemon pokemon = party.getFirst();
        require(confirmedView != null && confirmedView.speciesId().equals(pokemon.getSpecies().getResourceIdentifier().toString()),
                "Granted species differs from shown Random result");
        require(confirmedView.formName().equals(pokemon.getForm().getName()), "Granted form differs from shown Random result");
        require(pokemon.getAspects().containsAll(confirmedView.aspects()), "Granted aspects differ from shown Random result");
        require(pokemon.getLevel() == confirmedView.level(), "Granted level differs from shown Random result");
        if (clientPokemonUuid != null) require(clientPokemonUuid.equals(pokemon.getUuid()), "Client starter identity changed after rejected request");
        clientPokemonUuid = pokemon.getUuid();
        RESULT.addProperty("clientPartyCount", party.size());
        RESULT.addProperty("clientPokemonIdentityFingerprint", HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                .digest(clientPokemonUuid.toString().getBytes(StandardCharsets.UTF_8))));
        RESULT.addProperty("clientPokemonSpecies", pokemon.getSpecies().getResourceIdentifier().toString());
        RESULT.addProperty("clientPokemonForm", pokemon.getForm().getName());
        RESULT.addProperty("clientPokemonLevel", pokemon.getLevel());
        JsonArray aspects = new JsonArray();
        pokemon.getAspects().stream().sorted().forEach(aspects::add);
        RESULT.add("clientPokemonAspects", aspects);
    }

    private static void verifyLastDescriptor(PickerScreen screen, Case current) {
        PickerState.EntryView view = screen.stateForTest().entries().get(current.lastId());
        require(view != null, "Inspected descriptor missing");
        String expectedSpecies = current.count() == 20 ? "cobblemon:zorua" : "cobblemon:vulpix";
        String expectedAspect = current.count() == 20 ? "hisuian" : "alolan";
        String expectedForm = current.count() == 20 ? "Hisui" : "Alola";
        require(expectedSpecies.equals(view.speciesId()), "Preview species mismatch");
        require(view.aspects().contains(expectedAspect), "Preview regional aspect mismatch");
        require(expectedForm.equals(view.formName()), "Preview form mismatch");
        require(view.level() == 10, "Preview level mismatch");
        if (currentEvidence != null) {
            currentEvidence.addProperty("inspectedEntryId", view.id());
            currentEvidence.addProperty("speciesId", view.speciesId());
            currentEvidence.addProperty("formName", view.formName());
            currentEvidence.addProperty("level", view.level());
            JsonArray aspects = new JsonArray();
            view.aspects().stream().sorted().forEach(aspects::add);
            currentEvidence.add("aspects", aspects);
            currentEvidence.addProperty("serverInspectionTokenPresent", !screen.stateForTest().inspectionToken().isBlank());
        }
    }

    private static void clickButton(PickerScreen screen, String text) {
        Button button = screen.children().stream().filter(Button.class::isInstance).map(Button.class::cast)
                .filter(candidate -> candidate.visible && candidate.active && candidate.getMessage().getString().equals(text))
                .findFirst().orElseThrow(() -> new IllegalStateException("Active button missing: " + text));
        double x = button.getX() + button.getWidth() / 2.0;
        double y = button.getY() + button.getHeight() / 2.0;
        require(screen.mouseClicked(x, y, 0), "Button click was not handled: " + text);
        screen.mouseReleased(x, y, 0);
    }

    private static Object field(PickerScreen screen, String name) throws ReflectiveOperationException {
        Field field = PickerScreen.class.getDeclaredField(name);
        field.setAccessible(true);
        return field.get(screen);
    }

    private static Roster.Region fixtureRegion(PickerScreen screen, Case current) {
        return screen.stateForTest().roster().regions().stream().filter(region -> region.id().equals(current.regionId()))
                .findFirst().orElseThrow(() -> new IllegalStateException("Fixture region missing"));
    }

    private static PickerScreen picker(Minecraft minecraft) {
        if (!(minecraft.screen instanceof PickerScreen screen)) throw new IllegalStateException("Expected picker during " + stage);
        return screen;
    }

    private static void require(boolean condition, String message) { if (!condition) throw new IllegalStateException(message); }
    private static boolean settled() { return ticks - stageTick >= 10 && frames > stageFrame; }
    private static Case currentCase() { return CASES.get(caseIndex); }
    private static void move(Stage next) { stage = next; stageTick = ticks; stageFrame = frames; }

    private static void finish(boolean success, Throwable failure) {
        if (finished) return;
        finished = true;
        RESULT.addProperty("passed", success);
        RESULT.addProperty("completedCases", CASE_RESULTS.size());
        RESULT.addProperty("plannedCases", CASES.size());
        RESULT.addProperty("screenshotCount", CAPTURES.size());
        RESULT.addProperty("stage", stage.name());
        RESULT.addProperty("ticks", ticks);
        RESULT.addProperty("renderFrames", frames);
        RESULT.addProperty("grantAcknowledgments", successCount);
        RESULT.addProperty("errorAcknowledgments", errorCount);
        RESULT.addProperty("elapsedSeconds", (System.nanoTime() - startedNanos) / 1_000_000_000.0);
        if (failure != null) {
            StringWriter text = new StringWriter();
            failure.printStackTrace(new PrintWriter(text));
            RESULT.addProperty("error", text.toString());
            LOGGER.error("Rendered roulette acceptance failed at {}", stage, failure);
        } else LOGGER.info("Rendered roulette acceptance passed: {} cases, confirmed Random result granted once", CASE_RESULTS.size());
        try {
            Files.createDirectories(output);
            Files.writeString(output.resolve("result.json"), new GsonBuilder().setPrettyPrinting().create().toJson(RESULT) + "\n", StandardCharsets.UTF_8);
        } catch (Exception error) { LOGGER.error("Cannot save rendered client result", error); }
        Minecraft.getInstance().stop();
    }

    private record Case(int count, int scale, int physicalWidth, int physicalHeight) {
        String regionId() { return "ci" + count; }
        String firstId() { return regionId() + "-01"; }
        String lastId() { return regionId() + "-" + count; }
        String fileStem() { return regionId() + "_scale" + scale + "_" + physicalWidth + "x" + physicalHeight; }
    }

    private enum Stage {
        WAIT_JOIN, JOIN_SETTLE, START_CASE, WINDOW_RESIZE_SETTLE, RESIZE_SETTLE, OPEN_WAIT,
        FIRST_INSPECT_WAIT, RESTORE_WORLD_PICKER, WORLD_PICKER_SETTLE, RELEASE_DRAG, DRAG_SNAP_WAIT, LAST_SCROLL_WAIT, LAST_INSPECT_WAIT,
        KEY_HOME_WAIT, MODEL_SETTLE, CAPTURE_WAIT, FINISH_CASE, SEND_STALE_TOKEN, STALE_REJECT_WAIT,
        RAPID_ABA_START, RAPID_ABA_WAIT, RANDOM_START, RANDOM_WAIT, CONFIRM_OPEN, CONFIRM_SETTLE, CONFIRM_CANCEL,
        SEND_CONFIRMED_CHOICE, GRANT_WAIT, SEND_DUPLICATES, DUPLICATE_REJECT_WAIT, PRIOR_PICK_WAIT
    }
}
