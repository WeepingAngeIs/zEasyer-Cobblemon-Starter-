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
import java.io.PrintWriter;
import java.io.StringWriter;
import java.lang.reflect.Field;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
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

/**
 * Optional hosted acceptance driver for a real rendered Minecraft client connected
 * to a disposable dedicated server. Excluded from the distributable JAR.
 * No synthetic server replies, player flags or Pokémon storage are written here.
 */
public final class ClientProbe {
    private static final Logger LOGGER = LoggerFactory.getLogger("easierstarter/ci-client");
    private static final List<Case> CASES = cases();
    private static final JsonObject RESULT = new JsonObject();
    private static final JsonArray CASE_RESULTS = new JsonArray();
    private static final JsonArray MESSAGES = new JsonArray();
    private static Stage stage = Stage.WAIT_JOIN;
    private static boolean initialized;
    private static boolean finished;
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
    private static JsonObject currentEvidence;
    private static PickerState confirmedState;
    private static UUID clientPokemonUuid;
    private static Path output;

    private ClientProbe() {}

    public static void initialize() {
        if (!Boolean.getBoolean("easierstarter.ci.client") || initialized) return;
        initialized = true;
        startedNanos = System.nanoTime();
        Minecraft minecraft = Minecraft.getInstance();
        output = minecraft.gameDirectory.toPath().resolve("ci-client");
        RESULT.addProperty("scope", "Real Minecraft client, software OpenGL rendering, NeoForge payloads, disposable dedicated server");
        RESULT.addProperty("syntheticFixture", true);
        RESULT.addProperty("fullUnyieldingPackGameplay", false);
        RESULT.addProperty("serverPartyAndLedgerVerification", "Launcher requires matching server party/receipt UUID after disconnect");
        RESULT.add("cases", CASE_RESULTS);
        RESULT.add("messages", MESSAGES);
        Consumer<PickerState> receiver = StarterNetwork.clientReceiver;
        StarterNetwork.clientReceiver = state -> {
            if (state != null) {
                JsonObject message = new JsonObject();
                message.addProperty("tick", ticks);
                message.addProperty("status", state.status());
                message.addProperty("message", state.message());
                MESSAGES.add(message);
                if ("error".equals(state.status())) {
                    errorCount++;
                    lastError = state.message();
                }
                if ("success".equals(state.status())) successCount++;
            }
            receiver.accept(state);
        };
        NeoForge.EVENT_BUS.addListener(ClientProbe::tick);
        NeoForge.EVENT_BUS.addListener(ClientProbe::frame);
        LOGGER.info("Rendered client acceptance probe enabled; outputs: {}", output);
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
            if (joinedNanos == 0 && System.nanoTime() - startedNanos > 240_000_000_000L) {
                throw new IllegalStateException("Client did not join the disposable server within 240 seconds");
            }
            if (joinedNanos != 0 && System.nanoTime() - joinedNanos > 120_000_000_000L) {
                throw new IllegalStateException("Client acceptance exceeded 120 seconds after joining");
            }
            switch (stage) {
                case WAIT_JOIN -> {
                    if (minecraft.player != null && minecraft.level != null && minecraft.getConnection() != null) {
                        joinedNanos = System.nanoTime();
                        RESULT.addProperty("playerUuid", minecraft.player.getUUID().toString());
                        RESULT.addProperty("playerName", minecraft.player.getGameProfile().getName());
                        minecraft.options.pauseOnLostFocus = false;
                        move(Stage.JOIN_SETTLE);
                    }
                }
                case JOIN_SETTLE -> {
                    if (!settled()) return;
                    List<Pokemon> initialParty = clientParty();
                    if (initialParty == null) return; // A missing storage object is not evidence of an empty party.
                    RESULT.add("packagedArtifact", new GsonBuilder().create().toJsonTree(PackagedArtifactEvidence.verify()));
                    require(initialParty.isEmpty(), "Disposable client did not begin with an empty party");
                    RESULT.addProperty("clientPartyAvailableBefore", true);
                    RESULT.addProperty("clientPartyCountBefore", 0);
                    var original = (net.minecraft.client.gui.screens.Screen) Class.forName(
                            "com.cobblemon.mod.common.client.gui.startselection.StarterSelectionScreen")
                            .getConstructor(List.class).newInstance(List.of());
                    minecraft.setScreen(original);
                    require(minecraft.screen != original, "Original Cobblemon starter screen bypassed the replacement hook");
                    RESULT.addProperty("originalStarterScreenIntercepted", true);
                    move(Stage.START_CASE);
                }
                case START_CASE -> startCase(minecraft);
                case WINDOW_RESIZE_SETTLE -> {
                    if (!settled()) return;
                    Case current = currentCase();
                    require(minecraft.getWindow().getWidth() == current.physicalWidth()
                                    && minecraft.getWindow().getHeight() == current.physicalHeight(),
                            "Framebuffer resize did not settle: wanted " + current.physicalWidth() + "x" + current.physicalHeight()
                                    + ", actual " + minecraft.getWindow().getWidth() + "x" + minecraft.getWindow().getHeight());
                    // GUI-scale validation depends on current framebuffer dimensions. Apply the
                    // requested value only after GLFW's resize callback has updated those fields.
                    minecraft.options.guiScale().set(current.scale());
                    minecraft.resizeDisplay();
                    move(Stage.RESIZE_SETTLE);
                }
                case RESIZE_SETTLE -> {
                    if (!settled()) return;
                    Case current = currentCase();
                    require(minecraft.getWindow().getWidth() == current.physicalWidth()
                            && minecraft.getWindow().getHeight() == current.physicalHeight(), "Framebuffer resize did not settle");
                    require(Math.abs(minecraft.getWindow().getGuiScale() - current.scale()) < 0.001,
                            "GUI scale mismatch: wanted " + current.scale() + ", option " + minecraft.options.guiScale().get()
                                    + ", effective " + minecraft.getWindow().getGuiScale() + ", framebuffer "
                                    + minecraft.getWindow().getWidth() + "x" + minecraft.getWindow().getHeight()
                                    + ", logical " + minecraft.getWindow().getGuiScaledWidth() + "x" + minecraft.getWindow().getGuiScaledHeight());
                    previousSession = minecraft.screen instanceof PickerScreen screen ? screen.stateForTest().sessionId() : "";
                    StarterNetwork.send("OPEN", "", "", "", "");
                    move(Stage.OPEN_WAIT);
                }
                case OPEN_WAIT -> {
                    if (!settled() || !(minecraft.screen instanceof PickerScreen screen)
                            || Objects.equals(previousSession, screen.stateForTest().sessionId())) return;
                    Roster.Region region = fixtureRegion(screen, currentCase());
                    require(region.entries().size() == currentCase().count(), "Wrong fixture entry count");
                    require(!screen.stateForTest().preview(), "Acceptance picker must use a real eligible grant session");
                    screen.selectEntryForTest(currentCase().firstId());
                    move(Stage.FIRST_INSPECT_WAIT);
                }
                case FIRST_INSPECT_WAIT -> {
                    PickerScreen screen = picker(minecraft);
                    if (!settled() || !ready(screen, currentCase().firstId())) return;
                    PickerLayout layout = screen.layoutForTest();
                    require(layout.itemCount() == currentCase().count(), "UI region count mismatch");
                    PickerLayout.Rect viewport = layout.viewport();
                    require(screen.mouseScrolled(viewport.x() + viewport.width() / 2.0,
                            viewport.y() + viewport.height() / 2.0, 0.0, -1000.0), "Grid did not handle scrolling");
                    move(Stage.SCROLL_SETTLE);
                }
                case SCROLL_SETTLE -> {
                    PickerScreen screen = picker(minecraft);
                    PickerLayout layout = screen.layoutForTest();
                    if (!settled() || Math.abs(layout.scroll() - layout.targetScroll()) > 0.01) return;
                    int last = currentCase().count() - 1;
                    PickerLayout.Rect visible = layout.visibleBounds(last);
                    require(!visible.isEmpty(), "Last row is not visible at maximum scroll");
                    double x = visible.x() + visible.width() / 2.0;
                    double y = visible.y() + visible.height() / 2.0;
                    int hit = layout.hitTest(x, y);
                    require(hit == last, "Last-row hitbox points to another starter");
                    require(layout.hitTest(x, layout.viewport().bottom()) == -1, "Invisible area below the grid is clickable");
                    require(screen.mouseClicked(x, y, 0), "Last-row mouse click was not handled");
                    screen.mouseReleased(x, y, 0);
                    require(currentCase().lastId().equals(screen.selectedEntryIdForTest()), "Clicked ID differs from last-row entry ID");
                    currentEvidence = new JsonObject();
                    currentEvidence.addProperty("requestedEntries", currentCase().count());
                    currentEvidence.addProperty("requestedGuiScale", currentCase().scale());
                    currentEvidence.addProperty("effectiveGuiScale", minecraft.getWindow().getGuiScale());
                    currentEvidence.addProperty("physicalWidth", minecraft.getWindow().getWidth());
                    currentEvidence.addProperty("physicalHeight", minecraft.getWindow().getHeight());
                    currentEvidence.addProperty("guiWidth", minecraft.getWindow().getGuiScaledWidth());
                    currentEvidence.addProperty("guiHeight", minecraft.getWindow().getGuiScaledHeight());
                    currentEvidence.addProperty("columns", layout.columns());
                    currentEvidence.addProperty("scroll", layout.scroll());
                    currentEvidence.addProperty("maxScroll", layout.maxScroll());
                    currentEvidence.addProperty("hitIndex", hit);
                    currentEvidence.addProperty("clickedEntryId", currentCase().lastId());
                    currentEvidence.addProperty("mouseX", x);
                    currentEvidence.addProperty("mouseY", y);
                    move(Stage.LAST_INSPECT_WAIT);
                }
                case LAST_INSPECT_WAIT -> {
                    PickerScreen screen = picker(minecraft);
                    if (!settled() || !ready(screen, currentCase().lastId())) return;
                    verifyLastDescriptor(screen, currentCase());
                    move(Stage.MODEL_SETTLE);
                }
                case MODEL_SETTLE -> {
                    PickerScreen screen = picker(minecraft);
                    if (!settled() || screen.renderedPreviewFramesForTest() < 10) return;
                    require(ready(screen, currentCase().lastId()), "Inspection changed before screenshot");
                    require(((String) field(screen, "modelError")).isBlank(), "Model rendering failed");
                    require(field(screen, "selectedModel") != null, "Selected model is absent");
                    currentEvidence.addProperty("completedModelRenderFrames", screen.renderedPreviewFramesForTest());
                    captureName = currentCase().fileStem() + ".png";
                    move(Stage.SCREENSHOT_WAIT);
                }
                case SCREENSHOT_WAIT, CONFIRM_SCREENSHOT_WAIT -> { /* Capture only after a rendered frame. */ }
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
                    require(successCount == 0, "Wrong inspection token received a success acknowledgment");
                    require(Boolean.TRUE.equals(field(screen, "inspectionRejected")), "Client did not invalidate rejected inspection");
                    RESULT.addProperty("staleTokenRejected", true);
                    RESULT.addProperty("staleTokenMessage", lastError);
                    screen.selectEntryForTest(currentCase().lastId());
                    move(Stage.REINSPECT_WAIT);
                }
                case REINSPECT_WAIT -> {
                    PickerScreen screen = picker(minecraft);
                    if (!settled() || !ready(screen, currentCase().lastId()) || screen.renderedPreviewFramesForTest() < 10) return;
                    verifyLastDescriptor(screen, currentCase());
                    clickButton(screen, "Choose starter");
                    require(Boolean.TRUE.equals(field(screen, "confirming")), "Choose button did not open confirmation");
                    move(Stage.CONFIRM_SETTLE);
                }
                case CONFIRM_SETTLE -> {
                    if (!settled()) return;
                    captureName = "confirmation-before-grant.png";
                    move(Stage.CONFIRM_SCREENSHOT_WAIT);
                }
                case SEND_CONFIRMED_CHOICE -> {
                    PickerScreen screen = picker(minecraft);
                    confirmedState = screen.stateForTest();
                    successBaseline = successCount;
                    clickButton(screen, "Confirm choice");
                    require(Boolean.TRUE.equals(field(screen, "pendingGrant")), "Confirmation did not send the grant request");
                    move(Stage.GRANT_WAIT);
                }
                case GRANT_WAIT -> {
                    if (!settled() || successCount <= successBaseline || minecraft.screen instanceof PickerScreen) return;
                    List<Pokemon> syncedParty = clientParty();
                    if (syncedParty == null || syncedParty.isEmpty()) return; // Wait for genuine Cobblemon storage synchronization.
                    require(successCount == 1, "Unexpected extra success acknowledgment");
                    verifyClientParty();
                    RESULT.addProperty("confirmedEntryId", currentCase().lastId());
                    RESULT.addProperty("serverAcknowledgedGrant", true);
                    RESULT.addProperty("pickerClosedAfterGrant", true);
                    errorBaseline = errorCount;
                    for (int replay = 0; replay < 2; replay++) StarterNetwork.send("CHOOSE", confirmedState.sessionId(),
                            confirmedState.revision(), currentCase().regionId(), currentCase().lastId(), confirmedState.inspectionToken());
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
        } catch (Throwable failure) {
            finish(false, failure);
        }
    }

    private static void startCase(Minecraft minecraft) {
        Case current = currentCase();
        GLFW.glfwSetWindowSize(minecraft.getWindow().getWindow(), current.physicalWidth(), current.physicalHeight());
        minecraft.resizeDisplay();
        LOGGER.info("Client acceptance case {} / {}: {}", caseIndex + 1, CASES.size(), current.fileStem());
        move(Stage.WINDOW_RESIZE_SETTLE);
    }

    private static void frame(RenderFrameEvent.Post event) {
        if (finished) return;
        frames++;
        if (stage != Stage.SCREENSHOT_WAIT && stage != Stage.CONFIRM_SCREENSHOT_WAIT) return;
        Minecraft minecraft = Minecraft.getInstance();
        try {
            require(minecraft.screen instanceof PickerScreen, "Picker disappeared before capture");
            Files.createDirectories(output);
            try (NativeImage image = Screenshot.takeScreenshot(minecraft.getMainRenderTarget())) {
                image.writeToFile(output.resolve(captureName));
            }
            if (stage == Stage.CONFIRM_SCREENSHOT_WAIT) {
                RESULT.addProperty("confirmationScreenshot", captureName);
                move(Stage.SEND_CONFIRMED_CHOICE);
            } else {
                currentEvidence.addProperty("screenshot", captureName);
                currentEvidence.addProperty("renderFrame", frames);
                CASE_RESULTS.add(currentEvidence);
                currentEvidence = null;
                if (caseIndex + 1 < CASES.size()) {
                    caseIndex++;
                    move(Stage.START_CASE);
                } else move(Stage.SEND_STALE_TOKEN);
            }
        } catch (Throwable failure) {
            finish(false, failure);
        }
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

    private static void verifyClientParty() {
        List<Pokemon> party = clientParty();
        require(party != null, "Client party is not available for verification");
        require(party.size() == 1, "Client party should contain exactly one starter, found " + party.size());
        Pokemon pokemon = party.getFirst();
        require("cobblemon:zorua".equals(pokemon.getSpecies().getResourceIdentifier().toString()), "Client received the wrong starter species");
        require("Hisui".equals(pokemon.getForm().getName()) && pokemon.getAspects().contains("hisuian"),
                "Client received the wrong regional form");
        require(pokemon.getLevel() == 10, "Client received the wrong starter level");
        if (clientPokemonUuid != null) require(clientPokemonUuid.equals(pokemon.getUuid()), "Client starter UUID changed after a rejected request");
        clientPokemonUuid = pokemon.getUuid();
        RESULT.addProperty("clientPartyCount", party.size());
        RESULT.addProperty("clientPokemonUuid", clientPokemonUuid.toString());
        RESULT.addProperty("clientPokemonSpecies", pokemon.getSpecies().getResourceIdentifier().toString());
        RESULT.addProperty("clientPokemonForm", pokemon.getForm().getName());
        RESULT.addProperty("clientPokemonLevel", pokemon.getLevel());
        JsonArray aspects = new JsonArray();
        pokemon.getAspects().stream().sorted().forEach(aspects::add);
        RESULT.add("clientPokemonAspects", aspects);
    }

    private static void verifyLastDescriptor(PickerScreen screen, Case current) {
        PickerState.EntryView view = screen.stateForTest().entries().get(current.lastId());
        require(view != null, "Inspected entry descriptor missing");
        String expectedSpecies = current.count() == 20 ? "cobblemon:zorua" : "cobblemon:vulpix";
        String expectedAspect = current.count() == 20 ? "hisuian" : "alolan";
        String expectedForm = current.count() == 20 ? "Hisui" : "Alola";
        require(expectedSpecies.equals(view.speciesId()), "Preview species mismatch: " + view.speciesId());
        require(view.aspects().contains(expectedAspect), "Preview regional aspect mismatch: " + view.aspects());
        require(view.formName().equals(expectedForm), "Preview form name mismatch: " + view.formName());
        require(view.level() == 10, "Preview level mismatch");
        if (currentEvidence != null) {
            currentEvidence.addProperty("inspectedEntryId", view.id());
            currentEvidence.addProperty("speciesId", view.speciesId());
            currentEvidence.addProperty("formName", view.formName());
            currentEvidence.addProperty("level", view.level());
            JsonArray aspects = new JsonArray();
            view.aspects().stream().sorted().forEach(aspects::add);
            currentEvidence.add("aspects", aspects);
            currentEvidence.addProperty("inspectionToken", screen.stateForTest().inspectionToken());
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
                .findFirst().orElseThrow(() -> new IllegalStateException("Fixture region missing: " + current.regionId()));
    }

    private static PickerScreen picker(Minecraft minecraft) {
        if (!(minecraft.screen instanceof PickerScreen screen)) throw new IllegalStateException("Expected picker during " + stage);
        return screen;
    }

    private static void require(boolean condition, String message) {
        if (!condition) throw new IllegalStateException(message);
    }

    private static boolean settled() { return ticks - stageTick >= 10 && frames > stageFrame; }
    private static Case currentCase() { return CASES.get(caseIndex); }

    private static void move(Stage next) {
        stage = next;
        stageTick = ticks;
        stageFrame = frames;
    }

    private static void finish(boolean success, Throwable failure) {
        if (finished) return;
        finished = true;
        RESULT.addProperty("passed", success);
        RESULT.addProperty("completedCases", CASE_RESULTS.size());
        RESULT.addProperty("plannedCases", CASES.size());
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
            LOGGER.error("Rendered client acceptance failed at {}", stage, failure);
        } else LOGGER.info("Rendered client acceptance passed: {} cases, one server-acknowledged grant", CASE_RESULTS.size());
        try {
            Files.createDirectories(output);
            Files.writeString(output.resolve("result.json"), new GsonBuilder().setPrettyPrinting().create().toJson(RESULT) + "\n", StandardCharsets.UTF_8);
        } catch (Exception error) {
            LOGGER.error("Cannot save rendered client acceptance result", error);
        }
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
        FIRST_INSPECT_WAIT, SCROLL_SETTLE, LAST_INSPECT_WAIT, MODEL_SETTLE, SCREENSHOT_WAIT,
        SEND_STALE_TOKEN, STALE_REJECT_WAIT, REINSPECT_WAIT, CONFIRM_SETTLE, CONFIRM_SCREENSHOT_WAIT,
        SEND_CONFIRMED_CHOICE, GRANT_WAIT, DUPLICATE_REJECT_WAIT, PRIOR_PICK_WAIT
    }
}
