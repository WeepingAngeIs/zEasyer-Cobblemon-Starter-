package dev.anya.easierstarter.client;

import com.cobblemon.mod.common.api.pokemon.PokemonSpecies;
import com.cobblemon.mod.common.client.CobblemonClient;
import com.cobblemon.mod.common.client.gui.summary.widgets.ModelWidget;
import com.cobblemon.mod.common.pokemon.RenderablePokemon;
import com.mojang.blaze3d.platform.Lighting;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.vertex.PoseStack;
import dev.anya.easierstarter.core.Roster;
import dev.anya.easierstarter.network.PickerState;
import dev.anya.easierstarter.network.StarterNetwork;
import dev.anya.easierstarter.ui.PickerLayout;
import dev.anya.easierstarter.ui.RouletteLayout;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.resources.language.I18n;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.util.FormattedCharSequence;
import net.minecraft.world.item.ItemStack;
import org.lwjgl.glfw.GLFW;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** Browsing changes a preview only. A server-inspected stable ID is granted only after explicit confirmation. */
public final class PickerScreen extends Screen {
    private static final Logger LOGGER = LoggerFactory.getLogger("easierstarter/client");
    private static final int TEXT = 0xFFF5F1FF;
    private static final int MUTED = 0xFFD1CDDD;
    private static final int ACCENT = 0xFFC8ADFF;
    private static final int ERROR = 0xFFFFBCC5;
    private PickerState state;
    private int regionIndex;
    private String selectedEntryId;
    private String expectedInspectId;
    private int focusedIndex = -1;
    private RouletteLayout layout;
    private PickerLayout.Rect regionViewport;
    private PickerLayout.Rect previewPanel;
    private ModelWidget selectedModel;
    private PickerState.EntryView modelView;
    private String modelInspectionToken = "";
    private final StarterSprites sprites = new StarterSprites();
    private final Set<String> renderedSpriteIds = new LinkedHashSet<>();
    private int renderedPreviewFrames;
    private int spriteFrames;
    private String modelError = "";
    private String notice = "";
    private boolean noticeError;
    private boolean pendingGrant;
    private boolean pendingRandom;
    private boolean inspectionRejected;
    private boolean confirming;
    private boolean randomResult;
    private boolean draggingStrip;
    private boolean draggingRegions;
    private boolean movedDuringDrag;
    private double pressX;
    private double pressedScroll;
    private int pressedIndex = -1;
    private double regionScroll;
    private long lastFrameNanos;
    private Button randomButton;
    private Button chooseButton;
    private Button closeButton;
    private Button confirmYesButton;
    private Button confirmBackButton;
    private PickerLayout.Rect confirmationPanel;
    private List<FormattedCharSequence> confirmationWarningLines = List.of();
    private int renderedConfirmationFrames;
    private static final String CONFIRMATION_WARNING = "This choice can only be made once.";

    public PickerScreen(PickerState state) {
        super(Component.literal(state.preview() ? "Starter preview" : "Choose your starter"));
        this.state = Objects.requireNonNull(state);
        notice = safe(state.message());
        applySuggestedSelection(state.suggestedEntryId());
    }

    @Override
    protected void init() {
        boolean interruptedStripDrag = draggingStrip;
        clearWidgets();
        draggingStrip = draggingRegions = false;
        int margin = Math.max(4, Math.min(16, width / 30));
        int stripWidth = Math.max(1, Math.min(1000, width - margin * 2));
        int left = (width - stripWidth) / 2;
        regionViewport = new PickerLayout.Rect(left, 8, stripWidth, 18);
        int stripY = height < 200 ? 28 : 32;
        int stripHeight = height < 200 ? 40 : 48;
        layout = new RouletteLayout(new PickerLayout.Rect(left, stripY, stripWidth, stripHeight),
                currentRegion() == null ? 0 : currentRegion().entries().size());
        int selectedIndex = indexOfEntry(selectedEntryId);
        if (selectedIndex >= 0) layout.centerOn(selectedIndex);
        regionScroll = clampRegionScroll(regionScroll);
        ensureRegionTabVisible();
        int footerY = height - 28;
        int modelTop = stripY + stripHeight + 12;
        int modelBottom = Math.max(modelTop + 1, footerY - 36);
        int modelWidth = Math.min(440, Math.max(80, width - 32));
        previewPanel = new PickerLayout.Rect((width - modelWidth) / 2.0, modelTop,
                modelWidth, Math.max(1, modelBottom - modelTop));
        int available = Math.max(1, Math.min(320, width - margin * 2));
        int closeWidth = Math.min(64, Math.max(32, available / 5));
        int randomWidth = Math.min(100, Math.max(48, available / 3));
        int chooseWidth = Math.max(1, available - closeWidth - randomWidth - 12);
        int controlsX = (width - available) / 2;
        chooseButton = addRenderableWidget(Button.builder(Component.literal(state.preview() ? "Preview only" : "Confirm"),
                        button -> beginConfirmation())
                .bounds(controlsX, footerY, chooseWidth, 20).build());
        randomButton = addRenderableWidget(Button.builder(Component.literal("Random"), button -> requestRandom())
                .bounds(controlsX + chooseWidth + 6, footerY, randomWidth, 20).build());
        closeButton = addRenderableWidget(Button.builder(Component.literal("Close"), button -> onClose())
                .bounds(controlsX + available - closeWidth, footerY, closeWidth, 20).build());
        // Cobblemon's persistent starter reminder is drawn after this screen.
        // Reserve its entire right-hand column so toast stacking/animation cannot
        // cover the warning or either click target. Reading its width changes no
        // toast visibility, starter flags, inspection state or grant behavior.
        int clearRight = Math.max(1, width - CobblemonClient.INSTANCE.getOverlay().getStarterToast().width() - 8);
        int modalWidth = Math.max(1, Math.min(300, clearRight - 12));
        int modalLeft = Math.max(0, Math.min((width - modalWidth) / 2, clearRight - modalWidth));
        confirmationWarningLines = font.split(Component.literal(CONFIRMATION_WARNING), Math.max(1, modalWidth - 16));
        int modalButtonWidth = Math.max(1, (modalWidth - 24) / 2);
        boolean stackConfirmationButtons = modalButtonWidth < font.width("Confirm choice") + 12;
        if (stackConfirmationButtons) modalButtonWidth = Math.max(1, modalWidth - 16);
        int buttonOffset = 46 + confirmationWarningLines.size() * font.lineHeight + 13;
        int modalHeight = buttonOffset + (stackConfirmationButtons ? 46 : 20) + 10;
        int modalTop = Math.max(8, Math.min(height / 2 - 44, height - modalHeight - 8));
        confirmationPanel = new PickerLayout.Rect(modalLeft, modalTop, modalWidth, modalHeight);
        int modalButtonY = modalTop + buttonOffset;
        confirmYesButton = addRenderableWidget(Button.builder(Component.literal("Confirm choice"), button -> confirmChoice())
                .bounds(modalLeft + 8, modalButtonY, modalButtonWidth, 20).build());
        confirmBackButton = addRenderableWidget(Button.builder(Component.literal("Back"), button -> cancelConfirmation())
                .bounds(stackConfirmationButtons ? modalLeft + 8 : modalLeft + modalWidth - modalButtonWidth - 8,
                        modalButtonY + (stackConfirmationButtons ? 26 : 0), modalButtonWidth, 20).build());
        if (selectedEntryId == null && layout.itemCount() > 0) selectIndex(0, true);
        else {
            rebuildSelectedModel();
            // A resize releases the pointer implicitly. Finish that local preview
            // once instead of leaving its centered ID without a server inspection.
            if (interruptedStripDrag && selectedIndex >= 0 && !pendingGrant && !pendingRandom && !confirming)
                selectIndex(selectedIndex, true);
        }
        updateButtons();
        lastFrameNanos = System.nanoTime();
    }

    public boolean matchesSession(String sessionId) { return Objects.equals(state.sessionId(), sessionId); }

    public void acceptState(PickerState incoming) {
        boolean changed = !Objects.equals(state.revision(), incoming.revision())
                || !Objects.equals(state.sessionId(), incoming.sessionId());
        boolean randomReply = pendingRandom && "random_offer".equals(incoming.status());
        // Ordered INSPECT replies may still be in flight when Random is pressed.
        // A concrete random response has its own kind, so those replies cannot win.
        if (!changed && pendingRandom && !randomReply) return;
        String oldRegionId = currentRegion() == null ? null : currentRegion().id();
        boolean matchingInspection = expectedInspectId != null
                && Objects.equals(expectedInspectId, incoming.inspectedEntryId());
        state = incoming;
        if (changed) {
            draggingStrip = draggingRegions = false;
            selectedEntryId = expectedInspectId = null;
            focusedIndex = -1;
            selectedModel = null;
            pendingGrant = pendingRandom = confirming = false;
            inspectionRejected = false;
            randomResult = false;
            sprites.invalidate();
            renderedSpriteIds.clear();
            regionIndex = findRegion(oldRegionId);
            notice = safe(incoming.message());
            noticeError = false;
            applySuggestedSelection(incoming.suggestedEntryId());
            if (minecraft != null) init();
            return;
        }
        if (randomReply || matchingInspection && !draggingStrip && !draggingRegions) {
            String beforeRegion = oldRegionId;
            expectedInspectId = null;
            pendingRandom = false;
            confirming = false;
            inspectionRejected = false;
            noticeError = false;
            randomResult = randomReply || randomResult;
            notice = randomReply ? "Random result — confirm if you like this starter." : "";
            applySuggestedSelection(incoming.suggestedEntryId());
            String nextRegion = currentRegion() == null ? null : currentRegion().id();
            if (!Objects.equals(beforeRegion, nextRegion)) {
                sprites.invalidate();
                if (minecraft != null) init();
            } else {
                int selectedIndex = indexOfEntry(selectedEntryId);
                if (selectedIndex >= 0 && layout != null) layout.snapTo(selectedIndex);
                rebuildSelectedModel();
                updateButtons();
            }
        } else if (selectedEntryId != null && selectedEntryId.equals(incoming.inspectedEntryId())
                && !safe(incoming.inspectionToken()).isBlank()) {
            // Rapid A -> B -> A requests can produce A1, B, A2 replies. A1 can
            // clear expectedInspectId before A2 arrives. The newest actual
            // candidate must still replace the model, even though the local
            // highlighted ID never changed. Do not move an actively dragged strip.
            if (matchingInspection) {
                expectedInspectId = null;
                inspectionRejected = false;
            }
            if (!Objects.equals(modelView, selectedView())
                    || !Objects.equals(modelInspectionToken, incoming.inspectionToken())) {
                confirming = false;
                rebuildSelectedModel();
            }
            updateButtons();
        }
        // Unmatched old replies do not rebuild the strip, move it, or change the
        // highlighted ID. Confirm remains disabled until the exact preview wins.
    }

    public void showError(String message) {
        notice = message == null || message.isBlank() ? "The server could not accept that choice." : message;
        noticeError = true;
        pendingGrant = pendingRandom = confirming = false;
        inspectionRejected = true;
        expectedInspectId = null;
        updateButtons();
    }

    // Keep the world visible, including behind the small confirmation card.
    @Override public void renderBackground(GuiGraphics graphics, int mouseX, int mouseY, float partialTick) {}
    @Override protected void renderBlurredBackground(float partialTick) {}
    @Override protected void renderMenuBackground(GuiGraphics graphics) {}

    @Override
    public void render(GuiGraphics graphics, int mouseX, int mouseY, float partialTick) {
        if (layout == null) return;
        long now = System.nanoTime();
        double elapsed = Math.min(0.1, Math.max(0, (now - lastFrameNanos) / 1_000_000_000.0));
        lastFrameNanos = now;
        layout.tick(elapsed);
        renderPreview(graphics, mouseX, mouseY, partialTick);
        renderRegions(graphics, mouseX, mouseY);
        renderStrip(graphics, mouseX, mouseY);
        int footerY = height - 28;
        String summary = selectedSummary();
        if (pendingRandom) summary = "Choosing a random starter…";
        else if (pendingGrant) summary = "Confirming your starter…";
        graphics.drawCenteredString(font, fit(summary, Math.max(1, width - 24)), width / 2, footerY - 27, TEXT);
        String hint = noticeError ? notice : state.preview() ? "Admin preview · no Pokémon will be granted"
                : pendingRandom ? "Your choice is not confirmed yet"
                : randomResult ? "Random result · Confirm or keep browsing"
                : "Drag to browse · Scroll or use arrow keys";
        graphics.drawCenteredString(font, fit(hint, Math.max(1, width - 24)), width / 2, footerY - 14,
                noticeError ? ERROR : MUTED);
        updateButtons();
        if (confirming) {
            confirmYesButton.visible = false;
            confirmBackButton.visible = false;
            super.render(graphics, mouseX, mouseY, partialTick);
            confirmYesButton.visible = true;
            confirmBackButton.visible = true;
            // Finish underlying text batches before drawing the foreground card.
            // At compact sizes the stacked Back button crosses the footer;
            // those earlier glyphs must not paint over the actual button label.
            graphics.flush();
            graphics.pose().pushPose();
            graphics.pose().translate(0, 0, 400);
            try {
                renderConfirmation(graphics, mouseX, mouseY, partialTick);
                graphics.flush();
            } finally { graphics.pose().popPose(); }
        } else {
            super.render(graphics, mouseX, mouseY, partialTick);
            if (!draggingStrip && !draggingRegions) renderEntryTooltip(graphics, mouseX, mouseY);
        }
    }

    private void renderRegions(GuiGraphics graphics, int mouseX, int mouseY) {
        graphics.enableScissor((int) regionViewport.x(), (int) regionViewport.y(),
                (int) regionViewport.right(), (int) regionViewport.bottom());
        try {
            for (int i = 0; i < state.roster().regions().size(); i++) {
                PickerLayout.Rect bounds = regionTabBounds(i);
                if (bounds.intersection(regionViewport).isEmpty()) continue;
                boolean selected = i == regionIndex;
                boolean hovered = !confirming && bounds.contains(mouseX, mouseY);
                fillRect(graphics, bounds, selected ? 0xC92D2545 : hovered ? 0xA8222539 : 0x70202734);
                if (selected) fillRect(graphics, new PickerLayout.Rect(bounds.x(), bounds.bottom() - 1, bounds.width(), 1), ACCENT);
                graphics.pose().pushPose();
                graphics.pose().translate(bounds.x(), bounds.y(), 0);
                graphics.drawString(font, fit(state.roster().regions().get(i).name(), (int) bounds.width() - 12),
                        6, 5, selected ? TEXT : MUTED, true);
                graphics.pose().popPose();
            }
        } finally { graphics.disableScissor(); }
    }

    private void renderStrip(GuiGraphics graphics, int mouseX, int mouseY) {
        PickerLayout.Rect viewport = layout.viewport();
        sprites.beginFrame();
        renderedSpriteIds.clear();
        graphics.enableScissor((int) viewport.x(), (int) viewport.y(), (int) viewport.right(), (int) viewport.bottom());
        try {
            Roster.Region region = currentRegion();
            if (region == null || region.entries().isEmpty()) {
                graphics.drawCenteredString(font, "No starters in this region", width / 2, (int) viewport.y() + 19, MUTED);
                return;
            }
            int hovered = confirming ? -1 : layout.hitTest(mouseX, mouseY);
            for (int index : layout.visibleIndices()) {
                Roster.Entry entry = region.entries().get(index);
                PickerState.EntryView view = state.entries().get(entry.id());
                PickerLayout.Rect bounds = layout.cellBounds(index);
                boolean selected = entry.id().equals(selectedEntryId);
                fillRect(graphics, bounds, selected ? 0xE4362D4F : hovered == index ? 0xCE303346 : 0xAF1C2432);
                if (selected) {
                    fillRect(graphics, new PickerLayout.Rect(bounds.x(), bounds.y(), bounds.width(), 1), ACCENT);
                    fillRect(graphics, new PickerLayout.Rect(bounds.x(), bounds.bottom() - 2, bounds.width(), 2), ACCENT);
                }
                graphics.pose().pushPose();
                try {
                    graphics.pose().translate(bounds.x(), bounds.y(), 0);
                    int spriteY = ((int) bounds.height() - 28) / 2;
                    if (view != null && sprites.render(graphics, view, 6, spriteY, 28)) {
                        renderedSpriteIds.add(entry.id());
                        spriteFrames++;
                    }
                    int textWidth = Math.max(1, (int) bounds.width() - 44);
                    graphics.drawString(font, fit(view == null ? entry.id() : speciesName(view), textWidth),
                            39, (int) bounds.height() / 2 - 10, TEXT, true);
                    graphics.drawString(font, fit(view == null ? "Unavailable" : shortForm(view), textWidth),
                            39, (int) bounds.height() / 2 + 3, selected ? ACCENT : MUTED, true);
                } finally { graphics.pose().popPose(); }
            }
        } finally { graphics.disableScissor(); }
        int centerX = (int) (viewport.x() + viewport.width() / 2);
        graphics.fill(centerX - 3, (int) viewport.bottom() + 2, centerX + 3, (int) viewport.bottom() + 4, ACCENT);
    }

    private void renderPreview(GuiGraphics graphics, int mouseX, int mouseY, float partialTick) {
        if (previewPanel == null || selectedView() == null || confirming) return;
        if (selectedModel != null) {
            PoseStack.Pose before = graphics.pose().last();
            try {
                selectedModel.render(graphics, mouseX, mouseY, partialTick);
                renderedPreviewFrames++;
            } catch (RuntimeException exception) {
                LOGGER.error("Cannot render starter preview {}", selectedEntryId, exception);
                selectedModel = null;
                modelError = "Model unavailable";
                try { graphics.disableScissor(); } catch (RuntimeException ignored) { }
            } finally {
                while (graphics.pose().last() != before) graphics.pose().popPose();
                RenderSystem.disableScissor();
                Lighting.setupFor3DItems();
            }
        }
        if (!modelError.isBlank()) graphics.drawCenteredString(font, modelError, width / 2,
                (int) (previewPanel.y() + previewPanel.height() / 2), ERROR);
    }

    private void renderEntryTooltip(GuiGraphics graphics, int mouseX, int mouseY) {
        int index = layout.hitTest(mouseX, mouseY);
        Roster.Region region = currentRegion();
        if (index < 0 || region == null) return;
        PickerState.EntryView view = state.entries().get(region.entries().get(index).id());
        if (view != null) graphics.renderComponentTooltip(font, List.of(Component.literal(speciesName(view)),
                Component.literal(formLabel(view) + " · Lv. " + view.level())), mouseX, mouseY);
    }

    private void renderConfirmation(GuiGraphics graphics, int mouseX, int mouseY, float partialTick) {
        int modalWidth = (int) confirmationPanel.width();
        int left = (int) confirmationPanel.x();
        int top = (int) confirmationPanel.y();
        int center = left + modalWidth / 2;
        graphics.fill(left, top, left + modalWidth, (int) confirmationPanel.bottom(), 0xEF202338);
        graphics.fill(left, top, left + modalWidth, top + 2, ACCENT);
        graphics.drawCenteredString(font, fit("Choose this starter?", modalWidth - 16), center, top + 12, TEXT);
        graphics.drawCenteredString(font, fit(selectedSummary(), modalWidth - 16), center, top + 30, TEXT);
        for (int i = 0; i < confirmationWarningLines.size(); i++) {
            graphics.drawCenteredString(font, confirmationWarningLines.get(i), center, top + 46 + i * font.lineHeight, MUTED);
        }
        confirmYesButton.render(graphics, mouseX, mouseY, partialTick);
        confirmBackButton.render(graphics, mouseX, mouseY, partialTick);
        renderedConfirmationFrames++;
    }

    @Override
    public boolean mouseClicked(double mouseX, double mouseY, int button) {
        if (confirming) return super.mouseClicked(mouseX, mouseY, button);
        if (button == 0 && !pendingGrant && !pendingRandom) {
            if (regionViewport.contains(mouseX, mouseY)) {
                draggingRegions = true;
                draggingStrip = false;
                pressX = mouseX;
                pressedScroll = regionScroll;
                pressedIndex = regionHitTest(mouseX, mouseY);
                movedDuringDrag = false;
                setFocused(null);
                return true;
            }
            if (layout.viewport().contains(mouseX, mouseY) && layout.itemCount() > 0) {
                draggingStrip = true;
                draggingRegions = false;
                pressX = mouseX;
                pressedScroll = layout.scroll();
                layout.scrollTo(pressedScroll);
                pressedIndex = layout.hitTest(mouseX, mouseY);
                movedDuringDrag = false;
                expectedInspectId = null;
                setFocused(null);
                updateButtons();
                return true;
            }
        }
        return super.mouseClicked(mouseX, mouseY, button);
    }

    @Override
    public boolean mouseDragged(double mouseX, double mouseY, int button, double dragX, double dragY) {
        if (button == 0 && (draggingStrip || draggingRegions)) {
            double distance = mouseX - pressX;
            if (Math.abs(distance) > 3) movedDuringDrag = true;
            if (draggingStrip) {
                layout.scrollTo(pressedScroll - distance);
                highlightIndex(layout.centerIndex());
            } else regionScroll = clampRegionScroll(pressedScroll - distance);
            return true;
        }
        return super.mouseDragged(mouseX, mouseY, button, dragX, dragY);
    }

    @Override
    public boolean mouseReleased(double mouseX, double mouseY, int button) {
        if (button == 0 && draggingStrip) {
            draggingStrip = false;
            int clicked = layout.hitTest(mouseX, mouseY);
            int index = !movedDuringDrag && clicked >= 0 && clicked == pressedIndex ? clicked : layout.centerIndex();
            if (index >= 0) selectIndex(index, true);
            updateButtons();
            return true;
        }
        if (button == 0 && draggingRegions) {
            draggingRegions = false;
            int clicked = regionHitTest(mouseX, mouseY);
            if (!movedDuringDrag && clicked >= 0 && clicked == pressedIndex) switchRegion(clicked);
            return true;
        }
        return super.mouseReleased(mouseX, mouseY, button);
    }

    @Override
    public boolean mouseScrolled(double mouseX, double mouseY, double horizontalAmount, double verticalAmount) {
        if (!confirming && !pendingGrant && !pendingRandom && !draggingStrip && !draggingRegions) {
            double amount = horizontalAmount != 0 ? horizontalAmount : verticalAmount;
            if (regionViewport.contains(mouseX, mouseY)) {
                regionScroll = clampRegionScroll(regionScroll - amount * 48);
                return true;
            }
            if (layout.viewport().contains(mouseX, mouseY) && layout.itemCount() > 0) {
                int delta = amount == 0 ? 0 : (int) Math.copySign(Math.max(1, Math.min(20, Math.ceil(Math.abs(amount)))), -amount);
                int next = layout.moveFocus(layout.targetIndex(), delta);
                selectIndex(next, true);
                return true;
            }
        }
        return super.mouseScrolled(mouseX, mouseY, horizontalAmount, verticalAmount);
    }

    @Override
    public boolean keyPressed(int keyCode, int scanCode, int modifiers) {
        if (confirming) {
            if (keyCode == GLFW.GLFW_KEY_ESCAPE) { cancelConfirmation(); return true; }
            return super.keyPressed(keyCode, scanCode, modifiers);
        }
        if (keyCode == GLFW.GLFW_KEY_ESCAPE) { onClose(); return true; }
        if (!pendingGrant && !pendingRandom && !draggingStrip && !draggingRegions && layout.itemCount() > 0) {
            if ((keyCode == GLFW.GLFW_KEY_ENTER || keyCode == GLFW.GLFW_KEY_KP_ENTER)
                    && getFocused() == null && canChoose()) { beginConfirmation(); return true; }
            int next;
            switch (keyCode) {
                case GLFW.GLFW_KEY_LEFT, GLFW.GLFW_KEY_UP -> next = layout.moveFocus(focusedIndex, -1);
                case GLFW.GLFW_KEY_RIGHT, GLFW.GLFW_KEY_DOWN -> next = layout.moveFocus(focusedIndex, 1);
                case GLFW.GLFW_KEY_HOME -> next = 0;
                case GLFW.GLFW_KEY_END -> next = layout.itemCount() - 1;
                case GLFW.GLFW_KEY_PAGE_UP -> next = layout.moveFocus(focusedIndex,
                        -Math.max(1, (int) (layout.viewport().width() / layout.stride())));
                case GLFW.GLFW_KEY_PAGE_DOWN -> next = layout.moveFocus(focusedIndex,
                        Math.max(1, (int) (layout.viewport().width() / layout.stride())));
                default -> { return super.keyPressed(keyCode, scanCode, modifiers); }
            }
            setFocused(null);
            selectIndex(next, true);
            return true;
        }
        return super.keyPressed(keyCode, scanCode, modifiers);
    }

    private void switchRegion(int index) {
        if (confirming || pendingGrant || pendingRandom || index < 0 || index >= state.roster().regions().size()) return;
        if (index == regionIndex) return;
        regionIndex = index;
        selectedEntryId = expectedInspectId = null;
        selectedModel = null;
        focusedIndex = -1;
        randomResult = false;
        inspectionRejected = false;
        notice = "";
        sprites.invalidate();
        init();
    }

    /** Change the locally highlighted descriptor without asking the server or granting. */
    private void highlightIndex(int index) {
        Roster.Region region = currentRegion();
        if (region == null || index < 0 || index >= region.entries().size()) return;
        String id = region.entries().get(index).id();
        focusedIndex = index;
        if (Objects.equals(id, selectedEntryId)) return;
        selectedEntryId = id;
        expectedInspectId = null;
        confirming = false;
        randomResult = false;
        notice = "";
        noticeError = false;
        modelError = "";
        inspectionRejected = false;
        rebuildSelectedModel();
    }

    private void selectIndex(int index, boolean requestInspection) {
        Roster.Region region = currentRegion();
        if (region == null || index < 0 || index >= region.entries().size()) return;
        highlightIndex(index);
        layout.snapTo(index);
        if (requestInspection) {
            if (Objects.equals(selectedEntryId, expectedInspectId)) return;
            // Always reinspect an explicit choice. A cached A token is not enough
            // after B was requested: the B reply may still be in flight. The
            // server itself reuses a still-current candidate for repeated A clicks.
            expectedInspectId = selectedEntryId;
            StarterNetwork.send("INSPECT", state.sessionId(), state.revision(), region.id(), selectedEntryId);
        }
        updateButtons();
    }

    private void requestRandom() {
        if (state.preview() || pendingGrant || pendingRandom || confirming || draggingStrip || draggingRegions
                || currentRegion() == null || state.entries().isEmpty()) return;
        pendingRandom = true;
        expectedInspectId = null;
        randomResult = false;
        notice = "";
        updateButtons();
        StarterNetwork.send("RANDOM_PICK", state.sessionId(), state.revision(), currentRegion().id(), "");
    }

    private void beginConfirmation() {
        if (!canChoose()) return;
        confirming = true;
        updateButtons();
        setFocused(confirmBackButton);
    }
    private void cancelConfirmation() {
        confirming = false;
        updateButtons();
        setFocused(chooseButton);
    }
    private void confirmChoice() {
        if (!confirming || !canChoose()) return;
        PickerState.EntryView selected = selectedView();
        confirming = false;
        pendingGrant = true;
        updateButtons();
        StarterNetwork.send("CHOOSE", state.sessionId(), state.revision(), selected.regionId(), selectedEntryId,
                state.inspectionToken());
    }
    private boolean canChoose() {
        return !state.preview() && !pendingGrant && !pendingRandom && !draggingStrip && !draggingRegions
                && layout != null && layout.isSettled() && !inspectionRejected && expectedInspectId == null
                && selectedEntryId != null && selectedEntryId.equals(state.inspectedEntryId())
                && !safe(state.inspectionToken()).isBlank() && selectedView() != null && modelError.isBlank()
                && selectedModel != null && Objects.equals(modelView, selectedView())
                && Objects.equals(modelInspectionToken, state.inspectionToken());
    }
    private void updateButtons() {
        if (chooseButton == null) return;
        boolean busy = pendingGrant || pendingRandom || confirming || draggingStrip || draggingRegions;
        randomButton.active = !busy && !state.preview() && !state.entries().isEmpty();
        chooseButton.active = !confirming && canChoose();
        closeButton.active = !confirming;
        confirmYesButton.visible = confirming;
        confirmBackButton.visible = confirming;
        confirmYesButton.active = confirming && canChoose();
        confirmBackButton.active = confirming;
    }

    private void rebuildSelectedModel() {
        selectedModel = null;
        modelView = null;
        modelInspectionToken = "";
        renderedPreviewFrames = 0;
        modelError = "";
        PickerState.EntryView view = selectedView();
        if (view == null || previewPanel == null || previewPanel.height() < 16) return;
        try {
            var species = PokemonSpecies.getByIdentifier(ResourceLocation.parse(view.speciesId()));
            if (species == null) throw new IllegalStateException("Species missing on client: " + view.speciesId());
            Set<String> aspects = view.aspects() == null ? Set.of() : Set.copyOf(view.aspects());
            RenderablePokemon renderable = new RenderablePokemon(species, aspects, ItemStack.EMPTY);
            int modelWidth = Math.max(1, (int) previewPanel.width());
            int modelHeight = Math.max(1, (int) previewPanel.height());
            float scale = Math.min(8.0F, Math.min(modelWidth / 48F, modelHeight / 37F));
            selectedModel = new ModelWidget((int) previewPanel.x(), (int) previewPanel.y(), modelWidth, modelHeight,
                    renderable, scale, 35F, 0.0, false, false, 13);
            modelView = view;
            modelInspectionToken = Objects.equals(selectedEntryId, state.inspectedEntryId())
                    ? safe(state.inspectionToken()) : "";
        } catch (RuntimeException exception) {
            modelError = "Model unavailable";
            LOGGER.error("Cannot prepare starter preview {}", selectedEntryId, exception);
        }
    }

    private void applySuggestedSelection(String suggestedId) {
        if (suggestedId == null || suggestedId.isBlank()) return;
        PickerState.EntryView view = state.entries().get(suggestedId);
        if (view == null) return;
        int found = findRegion(view.regionId());
        if (state.roster().regions().isEmpty() || !state.roster().regions().get(found).id().equals(view.regionId())) return;
        regionIndex = found;
        selectedEntryId = suggestedId;
        focusedIndex = indexOfEntry(suggestedId);
    }
    private Roster.Region currentRegion() {
        List<Roster.Region> regions = state.roster().regions();
        return regions.isEmpty() ? null : regions.get(Math.max(0, Math.min(regionIndex, regions.size() - 1)));
    }
    private int findRegion(String id) {
        List<Roster.Region> regions = state.roster().regions();
        for (int i = 0; i < regions.size(); i++) if (Objects.equals(regions.get(i).id(), id)) return i;
        return 0;
    }
    private int indexOfEntry(String id) {
        Roster.Region region = currentRegion();
        if (region == null) return -1;
        for (int i = 0; i < region.entries().size(); i++) if (Objects.equals(region.entries().get(i).id(), id)) return i;
        return -1;
    }
    private PickerState.EntryView selectedView() { return selectedEntryId == null ? null : state.entries().get(selectedEntryId); }
    private String selectedSummary() {
        PickerState.EntryView selected = selectedView();
        return selected == null ? "Choose your starter" : speciesName(selected) + " · " + formLabel(selected) + " · Lv. " + selected.level();
    }

    private double regionTabWidth(int index) { return Math.min(160, font.width(state.roster().regions().get(index).name()) + 16); }
    private PickerLayout.Rect regionTabBounds(int index) {
        double x = regionViewport.x() - regionScroll;
        for (int i = 0; i < index; i++) x += regionTabWidth(i) + 4;
        return new PickerLayout.Rect(x, regionViewport.y(), regionTabWidth(index), regionViewport.height());
    }
    private int regionHitTest(double x, double y) {
        if (!regionViewport.contains(x, y)) return -1;
        for (int i = 0; i < state.roster().regions().size(); i++)
            if (regionTabBounds(i).intersection(regionViewport).contains(x, y)) return i;
        return -1;
    }
    private double clampRegionScroll(double position) {
        double total = 0;
        for (int i = 0; i < state.roster().regions().size(); i++) total += regionTabWidth(i) + 4;
        return Math.max(0, Math.min(Math.max(0, total - 4 - regionViewport.width()), position));
    }
    private void ensureRegionTabVisible() {
        if (state.roster().regions().isEmpty()) return;
        PickerLayout.Rect bounds = regionTabBounds(regionIndex);
        if (bounds.x() < regionViewport.x()) regionScroll = clampRegionScroll(regionScroll - (regionViewport.x() - bounds.x()));
        else if (bounds.right() > regionViewport.right()) regionScroll = clampRegionScroll(regionScroll + bounds.right() - regionViewport.right());
    }
    private static String speciesName(PickerState.EntryView entry) {
        String id = entry.speciesId();
        String path = id.substring(id.indexOf(':') + 1);
        String key = "cobblemon.species." + path + ".name";
        return I18n.exists(key) ? I18n.get(key) : humanize(path);
    }
    private static String formLabel(PickerState.EntryView entry) {
        String form = safe(entry.formName());
        return form.isBlank() || form.equalsIgnoreCase("normal") || form.equalsIgnoreCase("standard") ? "Standard form" : humanize(form);
    }
    private static String shortForm(PickerState.EntryView entry) {
        String form = formLabel(entry);
        return form.equals("Standard form") ? "Lv. " + entry.level() : form + " · Lv. " + entry.level();
    }
    private static String humanize(String text) {
        String spaced = text.replace('_', ' ').replace('-', ' ');
        return spaced.isEmpty() ? spaced : Character.toUpperCase(spaced.charAt(0)) + spaced.substring(1);
    }
    private String fit(String value, int maxWidth) {
        if (maxWidth <= 0) return "";
        return font.width(value) <= maxWidth ? value : font.plainSubstrByWidth(value, Math.max(0, maxWidth - font.width("…"))) + "…";
    }
    private static void fillRect(GuiGraphics graphics, PickerLayout.Rect rect, int color) {
        if (rect.isEmpty()) return;
        graphics.pose().pushPose();
        graphics.pose().translate(rect.x(), rect.y(), 0);
        graphics.pose().scale((float) rect.width(), (float) rect.height(), 1F);
        graphics.fill(0, 0, 1, 1, color);
        graphics.pose().popPose();
    }
    private static String safe(String value) { return value == null ? "" : value; }
    @Override public boolean isPauseScreen() { return false; }
    @Override public void onClose() { ClientHooks.dismiss(state.sessionId()); if (minecraft != null) minecraft.setScreen(null); }
    @Override public void removed() { sprites.close(); super.removed(); }

    /** Read-only geometry/identity hooks used by the hosted actual-client acceptance helper. */
    public void selectEntryForTest(String entryId) {
        PickerState.EntryView view = state.entries().get(entryId);
        if (view == null) throw new IllegalArgumentException("Unknown starter entry: " + entryId);
        int targetRegion = findRegion(view.regionId());
        if (targetRegion != regionIndex) {
            regionIndex = targetRegion;
            selectedEntryId = expectedInspectId = null;
            sprites.invalidate();
            init();
        }
        selectIndex(indexOfEntry(entryId), true);
    }
    public RouletteLayout layoutForTest() { return layout; }
    public String selectedEntryIdForTest() { return selectedEntryId; }
    public PickerState stateForTest() { return state; }
    public int renderedPreviewFramesForTest() { return renderedPreviewFrames; }
    public PickerState.EntryView modelViewForTest() { return modelView; }
    public String modelInspectionTokenForTest() { return modelInspectionToken; }
    public int spriteFramesForTest() { return spriteFrames; }
    public int spriteFailureCountForTest() { return sprites.failureCount(); }
    public int spriteCacheSizeForTest() { return sprites.cacheSize(); }
    public Set<String> renderedSpriteIdsForTest() { return Set.copyOf(renderedSpriteIds); }
    public PickerLayout.Rect modelBoundsForTest() { return previewPanel; }
    public boolean isDraggingForTest() { return draggingStrip; }
    public Button randomButtonForTest() { return randomButton; }
    public Button confirmButtonForTest() { return chooseButton; }
    public Button confirmationButtonForTest() { return confirmYesButton; }
    public PickerLayout.Rect regionTabBoundsForTest(String id) {
        int index = findRegion(id);
        if (state.roster().regions().isEmpty() || !state.roster().regions().get(index).id().equals(id)) return null;
        return regionTabBounds(index).intersection(regionViewport);
    }
}
