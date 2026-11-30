package dev.anya.easierstarter.client;

import com.cobblemon.mod.common.api.pokemon.PokemonSpecies;
import com.cobblemon.mod.common.client.gui.summary.widgets.ModelWidget;
import com.cobblemon.mod.common.pokemon.RenderablePokemon;
import com.mojang.blaze3d.platform.Lighting;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.vertex.PoseStack;
import dev.anya.easierstarter.core.Roster;
import dev.anya.easierstarter.network.PickerState;
import dev.anya.easierstarter.network.StarterNetwork;
import dev.anya.easierstarter.ui.PickerLayout;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.resources.language.I18n;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.ItemStack;
import org.lwjgl.glfw.GLFW;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** A server-authored roster view. A card click prepares a preview; only confirmation requests a grant. */
public final class PickerScreen extends Screen {
    private static final Logger LOGGER = LoggerFactory.getLogger("easierstarter/client");
    private static final int TEXT = 0xFFEDEAF9;
    private static final int MUTED = 0xFFAAA6C5;
    private static final int ACCENT = 0xFFAE9AE9;
    private static final int ERROR = 0xFFFFB8C0;
    private PickerState state;
    private int regionIndex;
    private String selectedEntryId;
    private String expectedInspectId;
    private int focusedIndex = -1;
    private PickerLayout layout;
    private PickerLayout.Rect panel;
    private PickerLayout.Rect previewPanel;
    private PickerLayout.Rect scrollbarTrack;
    private ModelWidget selectedModel;
    private int renderedPreviewFrames;
    private String modelError = "";
    private String notice = "";
    private boolean noticeError;
    private boolean pendingGrant;
    private boolean pendingRandom;
    private boolean inspectionRejected;
    private boolean confirming;
    private boolean draggingScrollbar;
    private double thumbGrabOffset;
    private long lastFrameNanos;
    private Button previousButton;
    private Button nextButton;
    private Button randomButton;
    private Button chooseButton;
    private Button closeButton;
    private Button confirmYesButton;
    private Button confirmBackButton;

    public PickerScreen(PickerState state) {
        super(Component.literal(state.preview() ? "Starter preview" : "Choose your starter"));
        this.state = Objects.requireNonNull(state);
        notice = safe(state.message());
        applySuggestedSelection(state.suggestedEntryId());
    }

    @Override
    protected void init() {
        clearWidgets();
        double oldScroll = layout == null ? 0.0 : layout.scroll();
        int panelWidth = Math.max(1, Math.min(840, width - 16));
        int panelHeight = Math.max(1, Math.min(600, height - 16));
        int left = (width - panelWidth) / 2;
        int top = (height - panelHeight) / 2;
        panel = new PickerLayout.Rect(left, top, panelWidth, panelHeight);
        int bodyTop = top + Math.min(62, Math.max(24, panelHeight / 3));
        int bodyBottom = top + panelHeight - Math.min(62, Math.max(34, panelHeight / 3));
        int bodyHeight = Math.max(1, bodyBottom - bodyTop);
        boolean showModelPane = panelWidth >= 280 && panelHeight >= 180;
        int previewWidth = showModelPane ? Math.min(216, Math.max(100, panelWidth / 3)) : 0;
        int gridWidth = Math.max(1, panelWidth - 22 - (showModelPane ? previewWidth + 10 : 0));
        PickerLayout.Rect viewport = new PickerLayout.Rect(left + 8, bodyTop, gridWidth, bodyHeight);
        layout = new PickerLayout(viewport, currentRegion() == null ? 0 : currentRegion().entries().size());
        layout.scrollTo(oldScroll);
        scrollbarTrack = new PickerLayout.Rect(viewport.right() + 3, bodyTop, 4, bodyHeight);
        previewPanel = showModelPane
                ? new PickerLayout.Rect(left + panelWidth - previewWidth - 8, bodyTop, previewWidth, bodyHeight)
                : null;

        int regionY = top + Math.min(35, Math.max(10, panelHeight / 5));
        previousButton = addRenderableWidget(Button.builder(Component.literal("<"), button -> switchRegion(-1))
                .bounds(left + 8, regionY, 22, 20).build());
        nextButton = addRenderableWidget(Button.builder(Component.literal(">"), button -> switchRegion(1))
                .bounds(left + panelWidth - 30, regionY, 22, 20).build());
        int footerY = top + panelHeight - 28;
        int available = Math.max(1, panelWidth - 16);
        int closeWidth = Math.min(64, Math.max(32, available / 5));
        int randomWidth = Math.min(90, Math.max(42, available / 4));
        int chooseWidth = Math.max(1, available - closeWidth - randomWidth - 8);
        chooseButton = addRenderableWidget(Button.builder(Component.literal(state.preview() ? "Preview only" : "Choose starter"),
                        button -> beginConfirmation())
                .bounds(left + 8, footerY, chooseWidth, 20).build());
        randomButton = addRenderableWidget(Button.builder(Component.literal("Random"), button -> requestRandom())
                .bounds(left + 12 + chooseWidth, footerY, randomWidth, 20).build());
        closeButton = addRenderableWidget(Button.builder(Component.literal("Close"), button -> onClose())
                .bounds(left + panelWidth - closeWidth - 8, footerY, closeWidth, 20).build());
        int modalWidth = Math.max(60, Math.min(300, panelWidth - 16));
        int modalLeft = (width - modalWidth) / 2;
        int modalButtonY = height / 2 + 24;
        int modalButtonWidth = Math.max(20, (modalWidth - 24) / 2);
        confirmYesButton = addRenderableWidget(Button.builder(Component.literal("Confirm choice"), button -> confirmChoice())
                .bounds(modalLeft + 8, modalButtonY, modalButtonWidth, 20).build());
        confirmBackButton = addRenderableWidget(Button.builder(Component.literal("Back"), button -> cancelConfirmation())
                .bounds(modalLeft + modalWidth - modalButtonWidth - 8, modalButtonY, modalButtonWidth, 20).build());
        rebuildSelectedModel();
        if (selectedEntryId != null) {
            int index = indexOfEntry(selectedEntryId);
            if (index >= 0) layout.ensureVisible(index);
        }
        updateButtons();
        lastFrameNanos = System.nanoTime();
    }

    public boolean matchesSession(String sessionId) {
        return Objects.equals(state.sessionId(), sessionId);
    }

    public void acceptState(PickerState incoming) {
        boolean changed = !Objects.equals(state.revision(), incoming.revision())
                || !Objects.equals(state.sessionId(), incoming.sessionId());
        String oldRegionId = currentRegion() == null ? null : currentRegion().id();
        boolean matchingInspection = expectedInspectId != null
                && Objects.equals(expectedInspectId, incoming.inspectedEntryId());
        boolean randomReply = pendingRandom && "__random__".equals(incoming.inspectedEntryId());
        boolean acceptSuggestion = changed || matchingInspection || randomReply
                || (selectedEntryId != null && Objects.equals(selectedEntryId, incoming.suggestedEntryId()));
        state = incoming;
        confirming = false;
        pendingGrant = !changed && pendingGrant;
        pendingRandom = !changed && !randomReply && pendingRandom;
        noticeError = false;
        notice = safe(incoming.message());
        regionIndex = findRegion(oldRegionId);
        if (changed) {
            selectedEntryId = null;
            expectedInspectId = null;
            focusedIndex = -1;
            selectedModel = null;
            inspectionRejected = false;
            if (layout != null) layout.scrollTo(0);
        }
        if (acceptSuggestion) {
            expectedInspectId = null;
            applySuggestedSelection(incoming.suggestedEntryId());
            if (selectedEntryId != null && selectedEntryId.equals(incoming.inspectedEntryId())
                    && !safe(incoming.inspectionToken()).isBlank()) inspectionRejected = false;
        }
        if (selectedEntryId != null && !isRandomSelection() && indexOfEntry(selectedEntryId) < 0) {
            selectedEntryId = null;
            selectedModel = null;
        }
        if (minecraft != null) init();
    }

    public void showError(String message) {
        notice = message == null || message.isBlank() ? "The server could not accept that choice." : message;
        noticeError = true;
        pendingGrant = false;
        pendingRandom = false;
        inspectionRejected = true;
        selectedModel = null;
        expectedInspectId = null;
        confirming = false;
        updateButtons();
    }

    // NeoForge's Screen.render calls renderBackground before drawing native widgets.
    // This screen already draws its own backdrop before its cards and model; applying
    // the vanilla postprocess here would blur that content but leave buttons crisp.
    @Override
    protected void renderBlurredBackground(float partialTick) {}

    @Override
    protected void renderMenuBackground(GuiGraphics graphics) {}

    @Override
    public void render(GuiGraphics graphics, int mouseX, int mouseY, float partialTick) {
        graphics.fillGradient(0, 0, width, height, 0xF20D1024, 0xF2231738);
        if (layout == null) return;
        long now = System.nanoTime();
        double elapsed = Math.min(0.1, Math.max(0.0, (now - lastFrameNanos) / 1_000_000_000.0));
        lastFrameNanos = now;
        layout.tick(elapsed);
        fillRect(graphics, panel, 0xF51A1B34);
        fillRect(graphics, new PickerLayout.Rect(panel.x(), panel.y(), panel.width(), 2), 0xFF8F78C9);
        int left = (int) panel.x();
        int top = (int) panel.y();
        graphics.drawString(font, fit(state.preview() ? "Starter roster · Preview" : "Choose your starter", (int) panel.width() - 16),
                left + 8, top + 10, TEXT, false);
        if (panel.height() >= 180) {
            graphics.drawString(font, fit(state.preview() ? "Look freely. No starter will be granted." : "Preview a Pokémon, then confirm your choice.",
                    (int) panel.width() - 16), left + 8, top + 23, MUTED, false);
        }
        Roster.Region region = currentRegion();
        String regionName = region == null ? "No regions" : region.name();
        String regionText = regionName + "  ·  " + (region == null ? 0 : regionIndex + 1) + "/" + state.roster().regions().size();
        graphics.drawCenteredString(font, fit(regionText, Math.max(1, (int) panel.width() - 80)),
                width / 2, previousButton.getY() + 6, TEXT);
        renderGrid(graphics, mouseX, mouseY);
        renderPreview(graphics, mouseX, mouseY, partialTick);
        renderScrollbar(graphics);
        String hint = selectedEntryId == null ? "Scroll · Arrow keys · Click to preview" : selectedSummary();
        if (expectedInspectId != null) hint = "Preparing preview…";
        if (pendingRandom) hint = "Preparing a random choice…";
        if (pendingGrant) hint = "Confirming your starter…";
        int footerTop = (int) panel.bottom() - 58;
        graphics.drawString(font, fit(hint, (int) panel.width() - 16), left + 8, footerTop, MUTED, false);
        String status = notice.isBlank() ? (region == null ? "" : region.entries().size() + " / 20 slots") : notice;
        graphics.drawString(font, fit(status, (int) panel.width() - 16), left + 8, footerTop + 12,
                noticeError ? ERROR : MUTED, false);
        updateButtons();
        if (confirming) {
            confirmYesButton.visible = false;
            confirmBackButton.visible = false;
            super.render(graphics, mouseX, mouseY, partialTick);
            confirmYesButton.visible = true;
            confirmBackButton.visible = true;
            renderConfirmation(graphics, mouseX, mouseY, partialTick);
        } else {
            super.render(graphics, mouseX, mouseY, partialTick);
            renderEntryTooltip(graphics, mouseX, mouseY);
        }
    }

    private void renderGrid(GuiGraphics graphics, int mouseX, int mouseY) {
        PickerLayout.Rect viewport = layout.viewport();
        fillRect(graphics, viewport, 0xFF12172B);
        graphics.enableScissor((int) viewport.x(), (int) viewport.y(), (int) viewport.right(), (int) viewport.bottom());
        try {
            Roster.Region region = currentRegion();
            if (region == null || region.entries().isEmpty()) {
                graphics.drawString(font, "No starters in this region", (int) viewport.x() + 5, (int) viewport.y() + 8, MUTED, false);
                return;
            }
            int hovered = confirming ? -1 : layout.hitTest(mouseX, mouseY);
            for (int index : layout.visibleIndices()) {
                Roster.Entry entry = region.entries().get(index);
                PickerState.EntryView view = state.entries().get(entry.id());
                PickerLayout.Rect rect = layout.cellBounds(index);
                boolean selected = entry.id().equals(selectedEntryId);
                boolean focused = index == focusedIndex;
                fillRect(graphics, rect, selected ? 0xFFAD95E0 : hovered == index ? 0xFF71648D : focused ? 0xFF6D86B3 : 0xFF35374F);
                fillRect(graphics, new PickerLayout.Rect(rect.x() + 1, rect.y() + 1, Math.max(0, rect.width() - 2), rect.height() - 2),
                        selected ? 0xFF332B51 : hovered == index ? 0xFF292A44 : 0xFF20243B);
                graphics.pose().pushPose();
                graphics.pose().translate(rect.x(), rect.y(), 0);
                int textWidth = Math.max(1, (int) rect.width() - 10);
                graphics.drawString(font, fit(view == null ? entry.id() : speciesName(view), textWidth), 5, 10, TEXT, false);
                String form = view == null ? "Unavailable" : formLabel(view);
                graphics.drawString(font, fit(form, textWidth), 5, 25, MUTED, false);
                String bottom = view == null ? "" : "Lv. " + view.level();
                graphics.drawString(font, bottom, 5, 43, selected ? ACCENT : MUTED, false);
                if (selected && rect.width() > 75) graphics.drawString(font, "•", (int) rect.width() - 12, 43, ACCENT, false);
                graphics.pose().popPose();
            }
        } finally {
            graphics.disableScissor();
        }
    }

    private void renderPreview(GuiGraphics graphics, int mouseX, int mouseY, float partialTick) {
        if (previewPanel == null) return;
        fillRect(graphics, previewPanel, 0xFF22233D);
        PickerState.EntryView view = selectedView();
        int x = (int) previewPanel.x() + 7;
        int y = (int) previewPanel.y() + 8;
        int textWidth = Math.max(1, (int) previewPanel.width() - 14);
        if (isRandomSelection()) {
            graphics.drawString(font, fit("Random starter", textWidth), x, y, TEXT, false);
            graphics.drawString(font, fit("From all regions", textWidth), x, y + 13, MUTED, false);
            graphics.drawCenteredString(font, "?", (int) (previewPanel.x() + previewPanel.width() / 2.0),
                    (int) (previewPanel.y() + previewPanel.height() / 2.0), ACCENT);
            return;
        }
        if (view == null) {
            graphics.drawString(font, fit("Select a starter", textWidth), x, y, TEXT, false);
            return;
        }
        graphics.drawString(font, fit(speciesName(view), textWidth), x, y, TEXT, false);
        graphics.drawString(font, fit(formLabel(view) + " · Lv. " + view.level(), textWidth), x, y + 13, MUTED, false);
        if (expectedInspectId != null) {
            graphics.drawString(font, fit("Preparing…", textWidth), x, y + 34, MUTED, false);
        } else if (selectedModel != null && !confirming) {
            // Cobblemon's model uses a foreground depth layer. Keep it out of
            // the frame while the modal is open so it cannot cover its controls.
            PoseStack.Pose before = graphics.pose().last();
            try {
                selectedModel.render(graphics, mouseX, mouseY, partialTick);
                renderedPreviewFrames++;
            } catch (RuntimeException exception) {
                LOGGER.error("Cannot render starter preview {} ({}, {})", selectedEntryId, view.speciesId(), view.aspects(), exception);
                selectedModel = null;
                modelError = "Model unavailable";
                // ModelWidget enables one scissor before calling Cobblemon's model renderer.
                // Restore it when an asset failure interrupts that renderer.
                try { graphics.disableScissor(); } catch (RuntimeException ignored) { }
            } finally {
                while (graphics.pose().last() != before) graphics.pose().popPose();
                RenderSystem.disableScissor();
                Lighting.setupFor3DItems();
            }
        }
        if (!modelError.isBlank()) graphics.drawString(font, fit(modelError, textWidth), x, y + 34, ERROR, false);
    }

    private void renderScrollbar(GuiGraphics graphics) {
        if (layout.maxScroll() <= 0) return;
        fillRect(graphics, scrollbarTrack, 0xFF35374F);
        fillRect(graphics, scrollbarThumb(), 0xFF9C89CA);
    }

    private PickerLayout.Rect scrollbarThumb() {
        double thumbHeight = Math.min(scrollbarTrack.height(), Math.max(12.0,
                scrollbarTrack.height() * layout.viewport().height() / Math.max(1, layout.contentHeight())));
        double travel = scrollbarTrack.height() - thumbHeight;
        double y = scrollbarTrack.y() + (layout.maxScroll() == 0 ? 0 : travel * layout.scroll() / layout.maxScroll());
        return new PickerLayout.Rect(scrollbarTrack.x(), y, scrollbarTrack.width(), thumbHeight);
    }

    private void renderEntryTooltip(GuiGraphics graphics, int mouseX, int mouseY) {
        int index = layout.hitTest(mouseX, mouseY);
        Roster.Region region = currentRegion();
        if (index < 0 || region == null) return;
        Roster.Entry entry = region.entries().get(index);
        PickerState.EntryView view = state.entries().get(entry.id());
        if (view == null) return;
        graphics.renderComponentTooltip(font, List.of(Component.literal(speciesName(view)),
                        Component.literal(formLabel(view) + " · Lv. " + view.level()),
                        Component.literal(entry.properties())), mouseX, mouseY);
    }

    private void renderConfirmation(GuiGraphics graphics, int mouseX, int mouseY, float partialTick) {
        graphics.fill(0, 0, width, height, 0xB8000000);
        int modalWidth = Math.max(60, Math.min(300, (int) panel.width() - 16));
        int left = (width - modalWidth) / 2;
        int top = height / 2 - 44;
        graphics.fill(left, top, left + modalWidth, top + 98, 0xFF27243F);
        graphics.fill(left, top, left + modalWidth, top + 2, ACCENT);
        graphics.drawCenteredString(font, fit("Choose this starter?", modalWidth - 16), width / 2, top + 12, TEXT);
        graphics.drawCenteredString(font, fit(selectedSummary(), modalWidth - 16), width / 2, top + 30, TEXT);
        graphics.drawCenteredString(font, fit("This choice can only be made once.", modalWidth - 16), width / 2, top + 46, MUTED);
        confirmYesButton.render(graphics, mouseX, mouseY, partialTick);
        confirmBackButton.render(graphics, mouseX, mouseY, partialTick);
    }

    @Override
    public boolean mouseClicked(double mouseX, double mouseY, int button) {
        if (confirming) return super.mouseClicked(mouseX, mouseY, button);
        if (button == 0 && !pendingGrant && !pendingRandom) {
            if (layout.maxScroll() > 0 && new PickerLayout.Rect(scrollbarTrack.x() - 2, scrollbarTrack.y(), 8, scrollbarTrack.height()).contains(mouseX, mouseY)) {
                PickerLayout.Rect thumb = scrollbarThumb();
                thumbGrabOffset = thumb.contains(mouseX, mouseY) ? mouseY - thumb.y() : thumb.height() / 2.0;
                draggingScrollbar = true;
                dragScrollbar(mouseY);
                return true;
            }
            int index = layout.hitTest(mouseX, mouseY);
            if (index >= 0) {
                setFocused(null);
                selectIndex(index, true);
                return true;
            }
        }
        return super.mouseClicked(mouseX, mouseY, button);
    }

    @Override
    public boolean mouseDragged(double mouseX, double mouseY, int button, double dragX, double dragY) {
        if (button == 0 && draggingScrollbar) {
            dragScrollbar(mouseY);
            return true;
        }
        return super.mouseDragged(mouseX, mouseY, button, dragX, dragY);
    }

    @Override
    public boolean mouseReleased(double mouseX, double mouseY, int button) {
        if (button == 0 && draggingScrollbar) {
            draggingScrollbar = false;
            return true;
        }
        return super.mouseReleased(mouseX, mouseY, button);
    }

    private void dragScrollbar(double mouseY) {
        PickerLayout.Rect thumb = scrollbarThumb();
        double travel = scrollbarTrack.height() - thumb.height();
        if (travel > 0) layout.scrollTo((mouseY - scrollbarTrack.y() - thumbGrabOffset) / travel * layout.maxScroll());
    }

    @Override
    public boolean mouseScrolled(double mouseX, double mouseY, double horizontalAmount, double verticalAmount) {
        if (!confirming && !pendingGrant && layout.viewport().contains(mouseX, mouseY)) {
            layout.scrollBy(-verticalAmount * 36.0);
            return true;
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
        if (!pendingGrant && !pendingRandom && layout.itemCount() > 0) {
            if ((keyCode == GLFW.GLFW_KEY_ENTER || keyCode == GLFW.GLFW_KEY_KP_ENTER)
                    && getFocused() == null && canChoose()) {
                beginConfirmation();
                return true;
            }
            int next = focusedIndex;
            switch (keyCode) {
                case GLFW.GLFW_KEY_LEFT -> next = layout.moveFocus(focusedIndex, -1, 0);
                case GLFW.GLFW_KEY_RIGHT -> next = layout.moveFocus(focusedIndex, 1, 0);
                case GLFW.GLFW_KEY_UP -> next = layout.moveFocus(focusedIndex, 0, -1);
                case GLFW.GLFW_KEY_DOWN -> next = layout.moveFocus(focusedIndex, 0, 1);
                case GLFW.GLFW_KEY_HOME -> next = 0;
                case GLFW.GLFW_KEY_END -> next = layout.itemCount() - 1;
                case GLFW.GLFW_KEY_PAGE_UP -> next = layout.moveFocus(focusedIndex, 0,
                        -Math.max(1, (int) (layout.viewport().height() / layout.rowStride())));
                case GLFW.GLFW_KEY_PAGE_DOWN -> next = layout.moveFocus(focusedIndex, 0,
                        Math.max(1, (int) (layout.viewport().height() / layout.rowStride())));
                default -> { return super.keyPressed(keyCode, scanCode, modifiers); }
            }
            setFocused(null);
            selectIndex(next, true);
            return true;
        }
        return super.keyPressed(keyCode, scanCode, modifiers);
    }

    private void switchRegion(int delta) {
        if (confirming || pendingGrant || pendingRandom || state.roster().regions().isEmpty()) return;
        regionIndex = Math.floorMod(regionIndex + delta, state.roster().regions().size());
        selectedEntryId = null;
        expectedInspectId = null;
        focusedIndex = -1;
        selectedModel = null;
        notice = "";
        if (layout != null) layout.scrollTo(0);
        init();
    }

    private void selectIndex(int index, boolean requestInspection) {
        Roster.Region region = currentRegion();
        if (region == null || index < 0 || index >= region.entries().size()) return;
        String id = region.entries().get(index).id();
        focusedIndex = index;
        layout.ensureVisible(index);
        if (Objects.equals(id, selectedEntryId) && ((!inspectionRejected && Objects.equals(id, state.inspectedEntryId()))
                || Objects.equals(id, expectedInspectId))) return;
        selectedEntryId = id;
        confirming = false;
        selectedModel = null;
        modelError = "";
        notice = "";
        noticeError = false;
        if (requestInspection) {
            expectedInspectId = id;
            StarterNetwork.send("INSPECT", state.sessionId(), state.revision(), region.id(), id);
        } else {
            expectedInspectId = null;
            rebuildSelectedModel();
        }
        updateButtons();
    }

    private void requestRandom() {
        Roster.Region region = currentRegion();
        if (state.preview() || region == null || !region.randomStarter() || pendingGrant || pendingRandom) return;
        pendingRandom = true;
        expectedInspectId = null;
        selectedEntryId = "__random__";
        focusedIndex = -1;
        selectedModel = null;
        modelError = "";
        updateButtons();
        StarterNetwork.send("RANDOM", state.sessionId(), state.revision(), region.id(), "");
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
        StarterNetwork.send("CHOOSE", state.sessionId(), state.revision(),
                isRandomSelection() ? currentRegion().id() : selected.regionId(), selectedEntryId,
                state.inspectionToken());
    }

    private boolean canChoose() {
        return !state.preview() && !pendingGrant && !pendingRandom && !inspectionRejected && expectedInspectId == null
                && selectedEntryId != null && selectedEntryId.equals(state.inspectedEntryId())
                && !safe(state.inspectionToken()).isBlank()
                && (isRandomSelection() ? currentRegion() != null && currentRegion().randomStarter() : selectedView() != null)
                && modelError.isBlank();
    }

    private void updateButtons() {
        if (chooseButton == null) return;
        boolean busy = pendingGrant || pendingRandom || confirming;
        previousButton.active = !busy && state.roster().regions().size() > 1;
        nextButton.active = previousButton.active;
        Roster.Region region = currentRegion();
        randomButton.active = !busy && !state.preview() && region != null && region.randomStarter();
        chooseButton.active = !confirming && canChoose();
        closeButton.active = !confirming;
        confirmYesButton.visible = confirming;
        confirmBackButton.visible = confirming;
        confirmYesButton.active = confirming && canChoose();
        confirmBackButton.active = confirming;
    }

    private void rebuildSelectedModel() {
        selectedModel = null;
        renderedPreviewFrames = 0;
        modelError = "";
        PickerState.EntryView view = selectedView();
        if (view == null || previewPanel == null || expectedInspectId != null || inspectionRejected
                || !Objects.equals(selectedEntryId, state.inspectedEntryId())) return;
        int modelHeight = (int) previewPanel.height() - 32;
        if (modelHeight < 24) return;
        try {
            var species = PokemonSpecies.getByIdentifier(ResourceLocation.parse(view.speciesId()));
            if (species == null) throw new IllegalStateException("Species missing on client: " + view.speciesId());
            Set<String> aspects = view.aspects() == null ? Set.of() : Set.copyOf(view.aspects());
            RenderablePokemon renderable = new RenderablePokemon(species, aspects, ItemStack.EMPTY);
            int modelWidth = Math.max(1, (int) previewPanel.width() - 8);
            float scale = Math.min(3.5F, Math.min(modelWidth / 48F, modelHeight / 37F));
            selectedModel = new ModelWidget((int) previewPanel.x() + 4, (int) previewPanel.y() + 29,
                    modelWidth, modelHeight, renderable, scale, 35F, 0.0, false, false, 13);
        } catch (RuntimeException exception) {
            modelError = "Model unavailable";
            LOGGER.error("Cannot prepare starter preview {} ({}, {})", selectedEntryId, view.speciesId(), view.aspects(), exception);
        }
    }

    private void applySuggestedSelection(String suggestedId) {
        if (suggestedId == null || suggestedId.isBlank()) return;
        if (suggestedId.equals("__random__")) {
            if (currentRegion() != null && currentRegion().randomStarter()) {
                selectedEntryId = suggestedId;
                focusedIndex = -1;
            }
            return;
        }
        PickerState.EntryView view = state.entries().get(suggestedId);
        if (view == null) return;
        int foundRegion = findRegion(view.regionId());
        if (!state.roster().regions().isEmpty() && !state.roster().regions().get(foundRegion).id().equals(view.regionId())) return;
        regionIndex = foundRegion;
        selectedEntryId = suggestedId;
        focusedIndex = indexOfEntry(suggestedId);
    }

    private Roster.Region currentRegion() {
        List<Roster.Region> regions = state.roster().regions();
        return regions.isEmpty() ? null : regions.get(Math.max(0, Math.min(regionIndex, regions.size() - 1)));
    }

    private int findRegion(String id) {
        List<Roster.Region> regions = state.roster().regions();
        for (int index = 0; index < regions.size(); index++) if (Objects.equals(regions.get(index).id(), id)) return index;
        return 0;
    }

    private int indexOfEntry(String id) {
        Roster.Region region = currentRegion();
        if (region == null) return -1;
        for (int index = 0; index < region.entries().size(); index++) if (region.entries().get(index).id().equals(id)) return index;
        return -1;
    }

    private PickerState.EntryView selectedView() {
        return selectedEntryId == null ? null : state.entries().get(selectedEntryId);
    }

    private String selectedSummary() {
        if (isRandomSelection()) return "Random starter from all regions";
        PickerState.EntryView selected = selectedView();
        return selected == null ? "Select a starter" : speciesName(selected) + " · " + formLabel(selected) + " · Lv. " + selected.level();
    }

    private static String speciesName(PickerState.EntryView entry) {
        String id = entry.speciesId();
        String path = id.substring(id.indexOf(':') + 1);
        String key = "cobblemon.species." + path + ".name";
        if (I18n.exists(key)) return I18n.get(key);
        return humanize(path);
    }

    private static String formLabel(PickerState.EntryView entry) {
        String form = safe(entry.formName());
        return form.isBlank() || form.equalsIgnoreCase("normal") || form.equalsIgnoreCase("standard")
                ? "Standard form" : humanize(form);
    }

    private static String humanize(String text) {
        String spaced = text.replace('_', ' ').replace('-', ' ');
        return spaced.isEmpty() ? spaced : Character.toUpperCase(spaced.charAt(0)) + spaced.substring(1);
    }

    private String fit(String value, int maxWidth) {
        if (maxWidth <= 0) return "";
        if (font.width(value) <= maxWidth) return value;
        return font.plainSubstrByWidth(value, Math.max(0, maxWidth - font.width("…"))) + "…";
    }

    private static void fillRect(GuiGraphics graphics, PickerLayout.Rect rect, int color) {
        if (rect.isEmpty()) return;
        // Drawing retains the same fractional coordinates as the hit-test rectangles.
        graphics.pose().pushPose();
        graphics.pose().translate(rect.x(), rect.y(), 0);
        graphics.pose().scale((float) rect.width(), (float) rect.height(), 1F);
        graphics.fill(0, 0, 1, 1, color);
        graphics.pose().popPose();
    }

    private static String safe(String value) { return value == null ? "" : value; }

    private boolean isRandomSelection() { return "__random__".equals(selectedEntryId); }

    @Override
    public boolean isPauseScreen() { return false; }

    @Override
    public void onClose() {
        ClientHooks.dismiss(state.sessionId());
        if (minecraft != null) minecraft.setScreen(null);
    }

    /** Hooks used only by the hosted client acceptance harness. */
    public void selectEntryForTest(String entryId) {
        PickerState.EntryView view = state.entries().get(entryId);
        if (view == null) throw new IllegalArgumentException("Unknown starter entry: " + entryId);
        regionIndex = findRegion(view.regionId());
        init();
        selectIndex(indexOfEntry(entryId), true);
    }

    public PickerLayout layoutForTest() { return layout; }
    public String selectedEntryIdForTest() { return selectedEntryId; }
    public PickerState stateForTest() { return state; }
    public int renderedPreviewFramesForTest() { return renderedPreviewFrames; }
}
