package dev.anya.easierstarter.ui;

import static org.junit.jupiter.api.Assertions.*;

import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

class PickerLayoutTest {
    static Stream<Arguments> countsAndScreens() {
        return Stream.of(15, 16, 20).flatMap(count -> Stream.of(
                new int[]{320, 240}, new int[]{426, 240}, new int[]{640, 360},
                new int[]{854, 480}, new int[]{1280, 720})
                .map(screen -> Arguments.of(count, screen[0], screen[1])));
    }

    @ParameterizedTest(name = "{0} entries at {1}x{2}")
    @MethodSource("countsAndScreens")
    void everyEntryIncludingTheLastRowCanBeExposedAndPicked(int count, int width, int height) {
        PickerLayout layout = new PickerLayout(width, height, count);
        for (int index = 0; index < count; index++) {
            layout.ensureVisible(index);
            PickerLayout.Rect visible = layout.visibleBounds(index);
            assertFalse(visible.isEmpty(), "focused entry " + index + " must be visible");
            assertEquals(index, layout.hitTest(visible.x() + visible.width() / 2.0,
                    visible.y() + visible.height() / 2.0));
            assertTrue(visible.x() >= layout.viewport().x());
            assertTrue(visible.right() <= layout.viewport().right() + 0.000001);
            assertTrue(visible.y() >= layout.viewport().y());
            assertTrue(visible.bottom() <= layout.viewport().bottom() + 0.000001);
        }
        layout.scrollTo(layout.maxScroll());
        assertTrue(layout.visibleIndices().contains(count - 1), "last row must survive maximum scrolling");
        assertEquals(-1, layout.hitTest(layout.viewport().right(), layout.viewport().y() + 1));
        assertEquals(-1, layout.hitTest(layout.viewport().x() + 1, layout.viewport().bottom()));
    }

    @Test
    void partiallyVisibleCardsOnlyAcceptClicksInsideTheirVisiblePortion() {
        PickerLayout layout = new PickerLayout(new PickerLayout.Rect(12, 76, 296, 112), 20);
        layout.scrollTo(30.5);
        PickerLayout.Rect first = layout.cellBounds(0);
        assertTrue(first.y() < layout.viewport().y());
        double centerX = first.x() + first.width() / 2.0;
        assertEquals(-1, layout.hitTest(centerX, layout.viewport().y() - 0.001));
        assertEquals(0, layout.hitTest(centerX, layout.viewport().y() + 0.001));
        assertEquals(-1, layout.hitTest(centerX, first.bottom() + PickerLayout.GAP / 2.0));
        layout.scrollTo(layout.maxScroll());
        assertFalse(layout.isVisible(0));
        assertFalse(layout.visibleIndices().contains(0));
        PickerLayout.Rect hidden = layout.cellBounds(0);
        assertEquals(-1, layout.hitTest(hidden.x() + 1, hidden.y() + 1));
    }

    @Test
    void emptyCellsAndColumnGapsDoNotSelectAnAdjacentStarter() {
        PickerLayout layout = new PickerLayout(new PickerLayout.Rect(0, 0, 402, 400), 15);
        assertEquals(4, layout.columns());
        PickerLayout.Rect zero = layout.cellBounds(0);
        assertEquals(-1, layout.hitTest(zero.right() + PickerLayout.GAP / 2.0, 10));
        PickerLayout.Rect last = layout.cellBounds(14);
        double emptySlotX = last.right() + PickerLayout.GAP + last.width() / 2.0;
        assertTrue(layout.viewport().contains(emptySlotX, last.y() + 10));
        assertEquals(-1, layout.hitTest(emptySlotX, last.y() + 10));
    }

    @Test
    void resizingAndShrinkingTheRosterReclampBothScrollPositions() {
        PickerLayout layout = new PickerLayout(320, 240, 20);
        layout.scrollTo(layout.maxScroll());
        layout.scrollBy(1000);
        assertTrue(layout.scroll() > 0);
        layout.resize(1280, 720);
        assertEquals(0.0, layout.maxScroll());
        assertEquals(0.0, layout.scroll());
        assertEquals(0.0, layout.targetScroll());
        assertEquals(20, layout.visibleIndices().size());
        layout.resize(320, 240);
        layout.scrollTo(layout.maxScroll());
        layout.setItemCount(1);
        assertEquals(0.0, layout.scroll());
        assertEquals(0.0, layout.targetScroll());
        assertEquals(0, layout.hitTest(layout.cellBounds(0).x() + 1, layout.cellBounds(0).y() + 1));
    }

    @Test
    void scrollSmoothingUsesTheActuallyDrawnPositionWithoutOvershooting() {
        PickerLayout layout = new PickerLayout(320, 240, 20);
        layout.scrollBy(100.75);
        assertEquals(0.0, layout.scroll());
        assertEquals(100.75, layout.targetScroll());
        double previous = 0;
        for (int frame = 0; frame < 60; frame++) {
            layout.tick(1.0 / 60.0);
            assertTrue(layout.scroll() >= previous);
            assertTrue(layout.scroll() <= 100.75);
            previous = layout.scroll();
            for (int index : layout.visibleIndices()) {
                PickerLayout.Rect drawn = layout.visibleBounds(index);
                assertEquals(index, layout.hitTest(drawn.x() + drawn.width() / 2.0,
                        drawn.y() + drawn.height() / 2.0));
            }
        }
        assertEquals(100.75, layout.scroll(), 0.01);
        layout.scrollBy(-10000);
        previous = layout.scroll();
        for (int frame = 0; frame < 60; frame++) {
            layout.tick(1.0 / 60.0);
            assertTrue(layout.scroll() <= previous);
            assertTrue(layout.scroll() >= 0.0);
            previous = layout.scroll();
        }
        assertEquals(0.0, layout.scroll(), 0.01);
    }

    @Test
    void keyboardNavigationNeverPointsAtAnEmptyLastRowSlot() {
        PickerLayout layout = new PickerLayout(426, 240, 15);
        assertEquals(4, layout.columns());
        assertEquals(14, layout.moveFocus(11, 0, 1));
        assertEquals(14, layout.moveFocus(14, 1, 0));
        assertEquals(0, layout.moveFocus(0, -1, 0));
        assertEquals(0, layout.moveFocus(-1, 0, 0));
        assertEquals(10, layout.moveFocus(14, 0, -1));
        layout.scrollBy(1000);
        layout.ensureVisible(14);
        assertEquals(layout.scroll(), layout.targetScroll());
        assertEquals(PickerLayout.CELL_HEIGHT, layout.visibleBounds(14).height(), 0.000001);
        layout.ensureVisible(0);
        assertEquals(0.0, layout.scroll());
    }

    @Test
    void responsiveLayoutUsesOneToFourColumnsAndFitsOddWidths() {
        PickerLayout single = new PickerLayout(new PickerLayout.Rect(0, 0, 70, 100), 20);
        assertEquals(1, single.columns());
        assertEquals(70.0, single.cellWidth());
        PickerLayout two = new PickerLayout(new PickerLayout.Rect(0, 0, 174, 100), 20);
        assertEquals(2, two.columns());
        PickerLayout three = new PickerLayout(320, 240, 20);
        assertEquals(3, three.columns());
        PickerLayout four = new PickerLayout(new PickerLayout.Rect(12.5, 76.5, 401.25, 112.25), 20);
        assertEquals(4, four.columns());
        assertEquals(four.viewport().right(), four.cellBounds(3).right(), 0.000001);
        assertEquals(-1, four.hitTest(four.viewport().right(), four.viewport().y() + 1));
    }

    @Test
    void rejectsTwentyOneWithoutChangingTheExistingLayout() {
        assertThrows(IllegalArgumentException.class, () -> new PickerLayout(320, 240, 21));
        PickerLayout layout = new PickerLayout(320, 240, 20);
        assertThrows(IllegalArgumentException.class, () -> layout.setItemCount(21));
        assertEquals(20, layout.itemCount());
        assertThrows(IllegalArgumentException.class, () -> layout.setItemCount(-1));
        assertThrows(IllegalArgumentException.class, () -> layout.scrollBy(Double.NaN));
        assertThrows(IllegalArgumentException.class, () -> layout.scrollTo(Double.POSITIVE_INFINITY));
        assertThrows(IllegalArgumentException.class, () -> layout.tick(-1));
        assertEquals(-1, layout.hitTest(Double.NaN, 100));
    }

    @Test
    void emptyRegionsAndVerySmallWindowsAreWellDefined() {
        PickerLayout empty = new PickerLayout(320, 240, 0);
        assertTrue(empty.visibleIndices().isEmpty());
        assertEquals(-1, empty.moveFocus(-1, 0, 1));
        assertEquals(-1, empty.hitTest(100, 100));
        assertEquals(0.0, empty.maxScroll());
        PickerLayout tiny = new PickerLayout(80, 80, 20);
        tiny.ensureVisible(19);
        assertTrue(tiny.isVisible(19));
        PickerLayout.Rect clipped = tiny.visibleBounds(19);
        assertEquals(19, tiny.hitTest(clipped.x() + clipped.width() / 2.0,
                clipped.y() + clipped.height() / 2.0));
    }
}
