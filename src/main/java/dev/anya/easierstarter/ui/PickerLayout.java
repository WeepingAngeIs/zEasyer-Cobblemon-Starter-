package dev.anya.easierstarter.ui;

import java.util.ArrayList;
import java.util.List;

/**
 * Geometry shared by drawing, clipping, mouse picking and keyboard focus.
 * Coordinates are Minecraft GUI coordinates, not framebuffer pixels.
 * The caller retains stable entry IDs; an index here only addresses the current
 * immutable region snapshot and must never be sent to the server.
 */
public final class PickerLayout {
    public static final int MAX_ENTRIES = 20;
    public static final int MAX_COLUMNS = 4;
    public static final double MIN_CELL_WIDTH = 84.0;
    public static final double CELL_HEIGHT = 64.0;
    public static final double GAP = 6.0;
    private static final double SCROLL_RESPONSE = 18.0;
    private static final double SCROLL_SNAP_EPSILON = 0.01;

    private Rect viewport;
    private int itemCount;
    private int columns;
    private double cellWidth;
    private double scroll;
    private double targetScroll;

    /** Default grid area leaves room for a title/region selector and confirmation. */
    public PickerLayout(int screenWidth, int screenHeight, int itemCount) {
        this(screenViewport(screenWidth, screenHeight), itemCount);
    }

    /** Use this constructor when the screen has a separate selected-model panel. */
    public PickerLayout(Rect viewport, int itemCount) {
        validateViewport(viewport);
        validateCount(itemCount);
        this.viewport = viewport;
        this.itemCount = itemCount;
        recompute();
    }

    public Rect viewport() { return viewport; }
    public int itemCount() { return itemCount; }
    public int columns() { return columns; }
    public int rows() { return (itemCount + columns - 1) / columns; }
    public double cellWidth() { return cellWidth; }
    public double cellHeight() { return CELL_HEIGHT; }
    public double rowStride() { return CELL_HEIGHT + GAP; }
    public double scroll() { return scroll; }
    public double targetScroll() { return targetScroll; }

    public double contentHeight() {
        return rows() == 0 ? 0.0 : rows() * CELL_HEIGHT + (rows() - 1) * GAP;
    }

    public double maxScroll() {
        return Math.max(0.0, contentHeight() - viewport.height());
    }

    public void resize(int screenWidth, int screenHeight) {
        setViewport(screenViewport(screenWidth, screenHeight));
    }

    public void setViewport(Rect viewport) {
        validateViewport(viewport);
        this.viewport = viewport;
        recompute();
    }

    public void setItemCount(int itemCount) {
        validateCount(itemCount);
        this.itemCount = itemCount;
        recompute();
    }

    /** Unclipped rectangle. Draw this under the viewport's scissor. */
    public Rect cellBounds(int index) {
        checkIndex(index);
        int column = index % columns;
        int row = index / columns;
        return new Rect(viewport.x() + column * (cellWidth + GAP),
                viewport.y() + row * rowStride() - scroll, cellWidth, CELL_HEIGHT);
    }

    /** The only portion of a cell that is currently visible and clickable. */
    public Rect visibleBounds(int index) {
        return cellBounds(index).intersection(viewport);
    }

    public boolean isVisible(int index) {
        return !visibleBounds(index).isEmpty();
    }

    /** At most 20 inexpensive geometry checks; no model or animation is allocated. */
    public List<Integer> visibleIndices() {
        List<Integer> indices = new ArrayList<>();
        for (int index = 0; index < itemCount; index++) {
            if (isVisible(index)) indices.add(index);
        }
        return List.copyOf(indices);
    }

    /** Returns -1 for gaps, empty slots and all positions outside the scissor. */
    public int hitTest(double x, double y) {
        if (!Double.isFinite(x) || !Double.isFinite(y) || !viewport.contains(x, y)) return -1;
        for (int index = 0; index < itemCount; index++) {
            if (visibleBounds(index).contains(x, y)) return index;
        }
        return -1;
    }

    /** Wheel/trackpad input changes a bounded target; tick moves the visible grid. */
    public void scrollBy(double pixels) {
        requireFinite(pixels, "scroll delta");
        targetScroll = clampScroll(targetScroll + pixels);
    }

    /** Immediate movement for scrollbar dragging, restoring a view, or focus. */
    public void scrollTo(double pixels) {
        requireFinite(pixels, "scroll position");
        scroll = targetScroll = clampScroll(pixels);
    }

    /** Frame-rate-independent smoothing, with no overshoot or integer truncation. */
    public void tick(double elapsedSeconds) {
        requireFinite(elapsedSeconds, "elapsed seconds");
        if (elapsedSeconds < 0.0) throw new IllegalArgumentException("elapsed seconds must be nonnegative");
        double fraction = -Math.expm1(-SCROLL_RESPONSE * elapsedSeconds);
        scroll = clampScroll(scroll + (targetScroll - scroll) * fraction);
        if (Math.abs(targetScroll - scroll) < SCROLL_SNAP_EPSILON) scroll = targetScroll;
    }

    /**
     * Immediately exposes keyboard focus. If a very small viewport cannot fit a
     * complete card, the card's top is made visible. Cancels an old wheel target.
     */
    public void ensureVisible(int index) {
        checkIndex(index);
        double top = (index / columns) * rowStride();
        double bottom = top + CELL_HEIGHT;
        double next = scroll;
        if (viewport.height() < CELL_HEIGHT || top < scroll) {
            next = top;
        } else if (bottom > scroll + viewport.height()) {
            next = bottom - viewport.height();
        }
        scrollTo(next);
    }

    /**
     * Moves through the row-major roster, clamping at the first/last real entry.
     * Horizontal arrows may wrap rows. For no current focus, pass -1.
     * This does not select/grant anything; the screen maps the result to an ID.
     */
    public int moveFocus(int currentIndex, int columnDelta, int rowDelta) {
        if (itemCount == 0) return -1;
        int start = currentIndex == -1 ? 0 : currentIndex;
        checkIndex(start);
        long candidate = (long) start + columnDelta + (long) rowDelta * columns;
        return (int) Math.max(0L, Math.min(itemCount - 1L, candidate));
    }

    private void recompute() {
        columns = Math.max(1, Math.min(MAX_COLUMNS,
                (int) Math.floor((viewport.width() + GAP) / (MIN_CELL_WIDTH + GAP))));
        cellWidth = (viewport.width() - (columns - 1) * GAP) / columns;
        scroll = clampScroll(scroll);
        targetScroll = clampScroll(targetScroll);
    }

    private double clampScroll(double value) {
        return Math.max(0.0, Math.min(maxScroll(), value));
    }

    private void checkIndex(int index) {
        if (index < 0 || index >= itemCount) throw new IndexOutOfBoundsException("entry index: " + index);
    }

    private static void validateCount(int itemCount) {
        if (itemCount < 0 || itemCount > MAX_ENTRIES) {
            throw new IllegalArgumentException("A region must contain 0 to 20 starter entries");
        }
    }

    private static void validateViewport(Rect viewport) {
        if (viewport == null || viewport.width() <= 0.0 || viewport.height() <= 0.0) {
            throw new IllegalArgumentException("The grid viewport must have positive dimensions");
        }
    }

    private static Rect screenViewport(int width, int height) {
        if (width <= 0 || height <= 0) throw new IllegalArgumentException("Screen dimensions must be positive");
        double margin = Math.min(12.0, width * 0.05);
        double top = Math.min(76.0, height * 0.32);
        double bottom = Math.min(52.0, height * 0.22);
        return new Rect(margin, top, width - 2.0 * margin, height - top - bottom);
    }

    private static void requireFinite(double value, String name) {
        if (!Double.isFinite(value)) throw new IllegalArgumentException(name + " must be finite");
    }

    /** Half-open bounds avoid ambiguous clicks on a shared edge. */
    public record Rect(double x, double y, double width, double height) {
        public Rect {
            requireFinite(x, "x");
            requireFinite(y, "y");
            requireFinite(width, "width");
            requireFinite(height, "height");
            if (width < 0.0 || height < 0.0) throw new IllegalArgumentException("Rectangle dimensions must be nonnegative");
        }

        public double right() { return x + width; }
        public double bottom() { return y + height; }
        public boolean isEmpty() { return width == 0.0 || height == 0.0; }

        public boolean contains(double px, double py) {
            return px >= x && px < right() && py >= y && py < bottom();
        }

        public Rect intersection(Rect other) {
            double left = Math.max(x, other.x);
            double top = Math.max(y, other.y);
            return new Rect(left, top, Math.max(0.0, Math.min(right(), other.right()) - left),
                    Math.max(0.0, Math.min(bottom(), other.bottom()) - top));
        }
    }
}
