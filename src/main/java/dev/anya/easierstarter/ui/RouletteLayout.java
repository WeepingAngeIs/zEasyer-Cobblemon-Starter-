package dev.anya.easierstarter.ui;

import java.util.ArrayList;
import java.util.List;

/**
 * Horizontal, center-snapping geometry in Minecraft GUI coordinates. Rendering,
 * clipping and picking use the same fractional rectangles. Only the screen maps
 * an immutable-roster index to a stable entry ID; indices never cross the wire.
 */
public final class RouletteLayout {
    public static final int MAX_ENTRIES = 20;
    public static final double CARD_WIDTH = 144.0;
    public static final double GAP = 6.0;
    private static final double RESPONSE = 18.0;
    private final PickerLayout.Rect viewport;
    private final int itemCount;
    private final double cardWidth;
    private double scroll;
    private double targetScroll;

    public RouletteLayout(PickerLayout.Rect viewport, int itemCount) {
        if (viewport == null || viewport.width() <= 0 || viewport.height() <= 0)
            throw new IllegalArgumentException("The roulette viewport must have positive dimensions");
        if (itemCount < 0 || itemCount > MAX_ENTRIES)
            throw new IllegalArgumentException("A region must contain 0 to 20 starter entries");
        this.viewport = viewport;
        this.itemCount = itemCount;
        cardWidth = Math.min(CARD_WIDTH, Math.max(48.0, viewport.width() - 8.0));
    }

    public PickerLayout.Rect viewport() { return viewport; }
    public int itemCount() { return itemCount; }
    public double cellWidth() { return cardWidth; }
    public double cellHeight() { return viewport.height(); }
    public double stride() { return cardWidth + GAP; }
    public double scroll() { return scroll; }
    public double targetScroll() { return targetScroll; }
    public double maxScroll() { return Math.max(0, itemCount - 1) * stride(); }
    public boolean isSettled() { return Math.abs(scroll - targetScroll) <= 0.01; }
    public int centerIndex() { return itemCount == 0 ? -1 : clampIndex(Math.round(scroll / stride())); }
    public int targetIndex() { return itemCount == 0 ? -1 : clampIndex(Math.round(targetScroll / stride())); }

    public PickerLayout.Rect cellBounds(int index) {
        checkIndex(index);
        return new PickerLayout.Rect(viewport.x() + (viewport.width() - cardWidth) / 2.0
                + index * stride() - scroll, viewport.y(), cardWidth, viewport.height());
    }

    public PickerLayout.Rect visibleBounds(int index) { return cellBounds(index).intersection(viewport); }
    public boolean isVisible(int index) { return !visibleBounds(index).isEmpty(); }
    public List<Integer> visibleIndices() {
        List<Integer> visible = new ArrayList<>();
        for (int index = 0; index < itemCount; index++) if (isVisible(index)) visible.add(index);
        return List.copyOf(visible);
    }

    public int hitTest(double x, double y) {
        if (!Double.isFinite(x) || !Double.isFinite(y) || !viewport.contains(x, y)) return -1;
        for (int index : visibleIndices()) if (visibleBounds(index).contains(x, y)) return index;
        return -1;
    }

    /** Immediate finger-following motion. No snapping occurs until release. */
    public void scrollTo(double position) {
        finite(position);
        scroll = targetScroll = clampScroll(position);
    }

    /** Smooth movement; callers snap the target to an actual entry after input. */
    public void scrollBy(double delta) { finite(delta); targetScroll = clampScroll(targetScroll + delta); }
    public void snapTo(int index) { checkIndex(index); targetScroll = index * stride(); }
    public void centerOn(int index) { checkIndex(index); scrollTo(index * stride()); }
    public void ensureVisible(int index) { centerOn(index); }
    public int snapNearest() { int index = centerIndex(); if (index >= 0) snapTo(index); return index; }
    public int moveFocus(int index, int delta) {
        if (itemCount == 0) return -1;
        int start = index < 0 ? 0 : index;
        checkIndex(start);
        return clampIndex((long) start + delta);
    }

    /** Frame-rate-independent easing never overshoots an entry or a strip edge. */
    public void tick(double elapsedSeconds) {
        finite(elapsedSeconds);
        if (elapsedSeconds < 0) throw new IllegalArgumentException("Negative elapsed time");
        scroll = clampScroll(scroll + (targetScroll - scroll) * -Math.expm1(-RESPONSE * elapsedSeconds));
        if (Math.abs(targetScroll - scroll) <= 0.01) scroll = targetScroll;
    }

    private int clampIndex(long index) { return (int) Math.max(0, Math.min(itemCount - 1L, index)); }
    private double clampScroll(double position) { return Math.max(0, Math.min(maxScroll(), position)); }
    private void checkIndex(int index) {
        if (index < 0 || index >= itemCount) throw new IndexOutOfBoundsException("Starter index: " + index);
    }
    private static void finite(double value) {
        if (!Double.isFinite(value)) throw new IllegalArgumentException("Coordinates must be finite");
    }
}
