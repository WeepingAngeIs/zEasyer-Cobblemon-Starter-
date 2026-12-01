package dev.anya.easierstarter.ui;

import static org.junit.jupiter.api.Assertions.*;

import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

class RouletteLayoutTest {
    static Stream<Arguments> screensAndCounts() {
        return Stream.of(15, 16, 20).flatMap(count -> Stream.of(304, 411, 464, 624, 984)
                .map(width -> Arguments.of(count, width)));
    }

    @ParameterizedTest(name = "{0} starters in {1} GUI pixels")
    @MethodSource("screensAndCounts")
    void everyStarterCanBeCenteredAndPickedAtEveryScale(int count, int width) {
        RouletteLayout layout = new RouletteLayout(new PickerLayout.Rect(8, 32, width, 48), count);
        for (int index = 0; index < count; index++) {
            layout.centerOn(index);
            PickerLayout.Rect cell = layout.cellBounds(index);
            assertEquals(layout.viewport().x() + layout.viewport().width() / 2, cell.x() + cell.width() / 2, 0.000001);
            assertEquals(index, layout.centerIndex());
            assertEquals(index, layout.hitTest(cell.x() + cell.width() / 2, cell.y() + 24));
            assertEquals(cell.width(), layout.visibleBounds(index).width(), 0.000001);
        }
        assertEquals(layout.maxScroll(), layout.scroll());
        assertEquals(-1, layout.hitTest(layout.viewport().right(), 40));
        assertEquals(-1, layout.hitTest(10, layout.viewport().bottom()));
    }

    @Test void draggingMovesVisibleCardsExactlyAndReleaseSnapsNearest() {
        RouletteLayout layout = new RouletteLayout(new PickerLayout.Rect(8, 32, 304, 48), 20);
        double initialX = layout.cellBounds(0).x();
        double distance = layout.stride() * 0.7;
        layout.scrollTo(distance);
        assertEquals(initialX - distance, layout.cellBounds(0).x(), 0.000001);
        assertEquals(1, layout.snapNearest());
        assertEquals(layout.stride(), layout.targetScroll());
        double previous = layout.scroll();
        for (int frame = 0; frame < 120; frame++) {
            layout.tick(1.0 / 60);
            assertTrue(layout.scroll() >= previous);
            assertTrue(layout.scroll() <= layout.targetScroll());
            previous = layout.scroll();
            for (int index : layout.visibleIndices()) {
                PickerLayout.Rect visible = layout.visibleBounds(index);
                assertEquals(index, layout.hitTest(visible.x() + visible.width() / 2, visible.y() + 1));
            }
        }
        assertTrue(layout.isSettled());
        assertEquals(layout.stride(), layout.scroll());
    }

    @Test void clippingGapsAndOverscrollCannotPickInvisibleCards() {
        RouletteLayout layout = new RouletteLayout(new PickerLayout.Rect(8.5, 32, 304, 48), 20);
        layout.scrollTo(87.25);
        PickerLayout.Rect zero = layout.cellBounds(0);
        assertEquals(-1, layout.hitTest(zero.right() + RouletteLayout.GAP / 2, 40));
        assertEquals(-1, layout.hitTest(layout.viewport().x() - 0.01, 40));
        layout.scrollTo(Double.MAX_VALUE);
        assertEquals(layout.maxScroll(), layout.scroll());
        assertFalse(layout.isVisible(0));
        assertTrue(layout.isVisible(19));
        assertEquals(-1, layout.hitTest(layout.cellBounds(0).x() + 1, 40));
        layout.scrollTo(-1000);
        assertEquals(0, layout.scroll());
    }

    @Test void aResizeCanPreserveTheSelectedStableIndexAtTheNewCenter() {
        RouletteLayout old = new RouletteLayout(new PickerLayout.Rect(8, 32, 984, 48), 20);
        old.centerOn(19);
        RouletteLayout resized = new RouletteLayout(new PickerLayout.Rect(8, 32, 304, 48), 20);
        resized.centerOn(old.centerIndex());
        assertEquals(19, resized.centerIndex());
        assertEquals(19, resized.hitTest(160, 56));
        assertEquals(0, resized.moveFocus(0, -1));
        assertEquals(19, resized.moveFocus(19, 1));
        assertEquals(18, resized.moveFocus(19, -1));
    }

    @Test void countCapEmptyAndNonFiniteInputsAreRejectedSafely() {
        PickerLayout.Rect viewport = new PickerLayout.Rect(8, 32, 304, 48);
        assertThrows(IllegalArgumentException.class, () -> new RouletteLayout(viewport, 21));
        assertThrows(IllegalArgumentException.class, () -> new RouletteLayout(viewport, -1));
        RouletteLayout empty = new RouletteLayout(viewport, 0);
        assertEquals(-1, empty.centerIndex());
        assertEquals(-1, empty.snapNearest());
        assertTrue(empty.visibleIndices().isEmpty());
        assertEquals(-1, empty.hitTest(160, 56));
        RouletteLayout layout = new RouletteLayout(viewport, 20);
        assertThrows(IllegalArgumentException.class, () -> layout.scrollTo(Double.NaN));
        assertThrows(IllegalArgumentException.class, () -> layout.scrollBy(Double.POSITIVE_INFINITY));
        assertThrows(IllegalArgumentException.class, () -> layout.tick(-1));
        assertEquals(-1, layout.hitTest(Double.NaN, 40));
    }
}
