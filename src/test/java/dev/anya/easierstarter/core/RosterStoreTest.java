package dev.anya.easierstarter.core;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.*;

class RosterStoreTest {
    @TempDir Path temporary;

    @Test void firstLoadCopiesBundledPresetAndSavesFallback() throws IOException {
        RosterStore store = new RosterStore(temporary);
        RosterStore.Snapshot snapshot = store.load();
        assertEquals(16, snapshot.roster().regions().size());
        assertEquals(153, snapshot.roster().regions().stream().mapToInt(r -> r.entries().size()).sum());
        assertTrue(Files.exists(store.rosterPath()));
        assertEquals(snapshot.roster(), RosterCodec.decode(Files.readAllBytes(store.lastKnownGoodPath())));
    }

    @Test void previewDoesNotActivateOrWriteCandidateOrFallback() throws IOException {
        RosterStore store = prepared(RosterCodecTest.roster(15));
        RosterStore.Snapshot before = store.active();
        byte[] fallbackBefore = Files.readAllBytes(store.lastKnownGoodPath());
        String candidate = RosterCodec.encode(RosterCodecTest.roster(20));
        Files.writeString(store.rosterPath(), candidate);
        RosterStore.Snapshot preview = store.preview();
        assertEquals(20, preview.roster().regions().getFirst().entries().size());
        assertSame(before, store.active());
        assertArrayEquals(fallbackBefore, Files.readAllBytes(store.lastKnownGoodPath()));
        assertEquals(candidate, Files.readString(store.rosterPath()));
    }

    @Test void successfulReloadChangesRevisionAndPreservesOldImmutableSnapshot() throws IOException {
        RosterStore store = prepared(RosterCodecTest.roster(16));
        RosterStore.Snapshot oldOpenScreen = store.active();
        Roster changed = RosterCodecTest.changedProperties(oldOpenScreen.roster(), "Vulpix Alolan level=10");
        Files.writeString(store.rosterPath(), RosterCodec.encode(changed));
        RosterStore.Snapshot newScreen = store.reload();
        assertNotEquals(oldOpenScreen.revision(), newScreen.revision());
        assertEquals("Bulbasaur level=10", oldOpenScreen.roster().regions().getFirst().entries().getFirst().properties());
        assertEquals(changed, RosterCodec.decode(Files.readAllBytes(store.lastKnownGoodPath())));
    }

    @Test void invalidReloadRetainsActiveAndFallbackAndInvalidEditedFile() throws IOException {
        RosterStore store = prepared(RosterCodecTest.roster(20));
        RosterStore.Snapshot active = store.active();
        byte[] previousFallback = Files.readAllBytes(store.lastKnownGoodPath());
        Files.writeString(store.rosterPath(), "{broken");
        assertThrows(IOException.class, store::reload);
        assertSame(active, store.active());
        assertArrayEquals(previousFallback, Files.readAllBytes(store.lastKnownGoodPath()));
        assertEquals("{broken", Files.readString(store.rosterPath()));
    }

    @Test void restartedStoreUsesLastKnownGoodWithoutReplacingInvalidEdits() throws IOException {
        RosterStore before = prepared(RosterCodecTest.roster(20));
        RosterStore.Snapshot snapshot = before.active();
        Files.writeString(before.rosterPath(), "invalid edits");
        RosterStore reconnected = new RosterStore(temporary);
        assertEquals(snapshot, reconnected.load());
        assertTrue(reconnected.lastLoadWarning().contains("last-known-good"));
        assertEquals("invalid edits", Files.readString(reconnected.rosterPath()));
    }

    @Test void runtimeValidationRejectsUnknownSpeciesBeforeActivation() throws IOException {
        RosterStore store = new RosterStore(temporary, value -> {
            if (value.regions().stream().flatMap(r -> r.entries().stream())
                    .anyMatch(e -> e.properties().startsWith("Unknown")))
                throw new IllegalArgumentException("Unknown species: Unknown");
        });
        Files.writeString(store.rosterPath(), RosterCodec.encode(RosterCodecTest.roster(16)));
        RosterStore.Snapshot before = store.load();
        Files.writeString(store.rosterPath(), RosterCodec.encode(
                RosterCodecTest.changedProperties(before.roster(), "Unknown level=10")));
        IOException previewError = assertThrows(IOException.class, store::preview);
        assertTrue(previewError.getMessage().contains("Unknown species"));
        assertThrows(IOException.class, store::reload);
        assertSame(before, store.active());
    }

    @Test void invalidCandidateAndInvalidFallbackFailClosed() throws IOException {
        Files.writeString(temporary.resolve("roster.json"), "invalid edits");
        Files.writeString(temporary.resolve("last-known-good.json"), "invalid fallback");
        RosterStore store = new RosterStore(temporary);
        IOException error = assertThrows(IOException.class, store::load);
        assertTrue(error.getMessage().contains("fallback also failed"));
        assertThrows(IllegalStateException.class, store::active);
        assertEquals("invalid edits", Files.readString(store.rosterPath()));
    }

    @Test void persistenceFailureCannotSwapActiveRevision() throws IOException {
        RosterStore store = prepared(RosterCodecTest.roster(15));
        RosterStore.Snapshot before = store.active();
        Files.delete(store.lastKnownGoodPath());
        Files.createDirectory(store.lastKnownGoodPath());
        Files.writeString(store.lastKnownGoodPath().resolve("prevent-replacement"), "keep");
        Files.writeString(store.rosterPath(), RosterCodec.encode(RosterCodecTest.roster(16)));
        assertThrows(IOException.class, store::reload);
        assertSame(before, store.active());
    }

    private RosterStore prepared(Roster roster) throws IOException {
        RosterStore store = new RosterStore(temporary);
        Files.writeString(store.rosterPath(), RosterCodec.encode(roster));
        store.load();
        return store;
    }
}
