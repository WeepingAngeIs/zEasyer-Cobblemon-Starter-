package dev.anya.easierstarter.core;

import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class RosterCodecTest {
    static Roster roster(int count) {
        List<Roster.Entry> entries = new ArrayList<>();
        for (int i = 0; i < count; i++) entries.add(new Roster.Entry("entry-" + i, "Bulbasaur level=10"));
        return new Roster(1, true, true, true,
                List.of(new Roster.Region("region", "Region", -110, "Region", entries, false)));
    }

    @Test void acceptsFifteenSixteenAndTwentySlots() {
        for (int count : List.of(15, 16, 20)) {
            Roster input = roster(count);
            Roster copy = RosterCodec.decode(RosterCodec.encode(input));
            assertEquals(input, copy);
            assertEquals("entry-" + (count - 1), copy.regions().getFirst().entries().getLast().id());
        }
    }

    @Test void rejectsTwentyOneSlotsThroughBothRoutes() {
        assertThrows(IllegalArgumentException.class, () -> RosterCodec.validate(roster(21)));
        String valid = RosterCodec.encode(roster(20));
        String entry = "{\"id\":\"entry-20\",\"properties\":\"Eevee level=10\"},";
        String tooMany = valid.replace("\"entries\": [", "\"entries\": [" + entry);
        assertThrows(IllegalArgumentException.class, () -> RosterCodec.decode(tooMany));
    }

    @Test void rejectsDuplicateIdsAcrossRegionsAndEntries() {
        Roster.Region a = new Roster.Region("one", "One", 1, "One",
                List.of(new Roster.Entry("shared", "Eevee")), false);
        Roster.Region b = new Roster.Region("two", "Two", 2, "Two",
                List.of(new Roster.Entry("shared", "Vulpix Alolan")), false);
        assertThrows(IllegalArgumentException.class,
                () -> RosterCodec.validate(new Roster(1, true, true, true, List.of(a, b))));
        Roster.Region collision = new Roster.Region("shared", "One", 1, "One",
                List.of(new Roster.Entry("shared", "Eevee")), false);
        assertThrows(IllegalArgumentException.class,
                () -> RosterCodec.validate(new Roster(1, true, true, true, List.of(collision))));
    }

    @Test void rejectsMalformedTypesDuplicateFieldsAndUnknownFields() {
        String valid = RosterCodec.encode(roster(1));
        List<String> invalid = List.of(
                valid.replace("\"schemaVersion\": 1", "\"schemaVersion\": \"1\""),
                valid.replace("\"schemaVersion\": 1", "\"schemaVersion\": 1.0"),
                valid.replace("\"allowStarterOnJoin\": true", "\"allowStarterOnJoin\": \"true\""),
                valid.replace("\"schemaVersion\": 1", "\"schemaVersion\": 1, \"schemaVersion\": 1"),
                valid.replace("\"schemaVersion\": 1", "\"schemaVersion\": 1, \"unknown\": 1"),
                valid.replace("\"schemaVersion\": 1,", ""),
                valid + "{}", "null", "[]", "{", "/*comment*/" + valid);
        for (String candidate : invalid)
            assertThrows(IllegalArgumentException.class, () -> RosterCodec.decode(candidate), candidate);
    }

    @Test void rejectsEmptyOversizedAndInvalidUnicodeData() {
        assertThrows(IllegalArgumentException.class,
                () -> RosterCodec.validate(new Roster(1, true, true, true, List.of())));
        assertThrows(IllegalArgumentException.class, () -> RosterCodec.validate(roster(0)));
        Roster tooLong = changedProperties(roster(1), "a".repeat(257));
        assertThrows(IllegalArgumentException.class, () -> RosterCodec.validate(tooLong));
        Roster multibyte = changedProperties(roster(1), "é".repeat(129));
        assertThrows(IllegalArgumentException.class, () -> RosterCodec.validate(multibyte));
        assertThrows(IllegalArgumentException.class,
                () -> RosterCodec.validate(changedProperties(roster(1), "Eevee\nlevel=10")));
        assertThrows(IllegalArgumentException.class,
                () -> RosterCodec.validate(changedProperties(roster(1), "Eevee \uD800")));
        assertThrows(IllegalArgumentException.class, () -> RosterCodec.decode(new byte[] {(byte) 0xc3, 0x28}));
        assertThrows(IllegalArgumentException.class, () -> RosterCodec.decode(new byte[RosterCodec.MAX_JSON_BYTES + 1]));
    }

    @Test void rejectsMoreThanSixtyFourRegions() {
        List<Roster.Region> regions = new ArrayList<>();
        for (int i = 0; i < 65; i++) regions.add(new Roster.Region("region-" + i, "Region", i, "Region",
                List.of(new Roster.Entry("entry-" + i, "Eevee")), false));
        assertThrows(IllegalArgumentException.class,
                () -> RosterCodec.validate(new Roster(1, true, true, true, regions)));
    }

    @Test void revisionChangesWhenSameLengthRosterChangesContents() {
        Roster original = roster(16);
        Roster changed = changedProperties(original, "Vulpix Alolan level=10");
        assertNotEquals(RosterCodec.revision(original), RosterCodec.revision(changed));
        assertEquals(RosterCodec.revision(original),
                RosterCodec.revision(RosterCodec.decode(RosterCodec.encode(original))));
        assertEquals(64, RosterCodec.revision(original).length());
    }

    @Test void rawPropertiesAndOrderAreNotNormalized() {
        Roster value = changedProperties(roster(16), "Zorua level=10 Hisuian");
        Roster copy = RosterCodec.decode(RosterCodec.encode(value).getBytes(StandardCharsets.UTF_8));
        assertEquals("Zorua level=10 Hisuian", copy.regions().getFirst().entries().getFirst().properties());
        assertEquals(value, copy);
        assertThrows(UnsupportedOperationException.class, () -> copy.regions().clear());
        assertThrows(UnsupportedOperationException.class, () -> copy.regions().getFirst().entries().clear());
    }

    static Roster changedProperties(Roster original, String property) {
        Roster.Region old = original.regions().getFirst();
        List<Roster.Entry> entries = new ArrayList<>(old.entries());
        entries.set(0, new Roster.Entry(entries.getFirst().id(), property));
        return new Roster(original.schemaVersion(), original.allowStarterOnJoin(), original.promptStarterOnceOnly(),
                original.useConfigStarters(), List.of(new Roster.Region(old.id(), old.name(), old.order(),
                old.displayName(), entries, old.randomStarter())));
    }
}
