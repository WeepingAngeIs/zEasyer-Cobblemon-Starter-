package dev.anya.easierstarter.core;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;

/** Journal tests use real temporary files; they do not simulate successful insertion into Cobblemon. */
class GrantLedgerTest {
    @TempDir Path temporary;

    @Test void duplicateReservationCannotReplaceFirstPokemon() throws IOException {
        GrantLedger ledger = new GrantLedger(temporary);
        UUID player = UUID.randomUUID(), first = UUID.randomUUID(), duplicate = UUID.randomUUID();
        assertFalse(ledger.blocked(player));
        ledger.reserve(player, first, "revision-a", "entry-a");
        assertTrue(ledger.blocked(player));
        assertThrows(FileAlreadyExistsException.class,
                () -> ledger.reserve(player, duplicate, "revision-b", "entry-b"));
        assertEquals(new GrantLedger.Receipt("PENDING", first, "revision-a", "entry-a"), ledger.read(player));
    }

    @Test void concurrentReservationsHaveExactlyOneWinnerEvenAcrossLedgerInstances() throws Exception {
        GrantLedger firstLedger = new GrantLedger(temporary);
        GrantLedger secondLedger = new GrantLedger(temporary);
        UUID player = UUID.randomUUID();
        int attempts = 24;
        CountDownLatch ready = new CountDownLatch(attempts), start = new CountDownLatch(1);
        ExecutorService workers = Executors.newFixedThreadPool(attempts);
        List<Future<UUID>> outcomes = new ArrayList<>();
        try {
            for (int i = 0; i < attempts; i++) {
                GrantLedger ledger = i % 2 == 0 ? firstLedger : secondLedger;
                UUID pokemon = UUID.randomUUID();
                outcomes.add(workers.submit(() -> {
                    ready.countDown();
                    if (!start.await(10, TimeUnit.SECONDS)) throw new IllegalStateException("Start gate timed out");
                    try {
                        ledger.reserve(player, pokemon, "same-revision", "same-entry");
                        return pokemon;
                    } catch (FileAlreadyExistsException expectedDuplicate) {
                        return null;
                    }
                }));
            }
            assertTrue(ready.await(10, TimeUnit.SECONDS), "Workers reached the reservation gate");
            start.countDown();
            List<UUID> winners = new ArrayList<>();
            for (Future<UUID> outcome : outcomes) {
                UUID result = outcome.get(20, TimeUnit.SECONDS);
                if (result != null) winners.add(result);
            }
            assertEquals(1, winners.size());
            assertEquals(winners.getFirst(), firstLedger.read(player).pokemon());
            assertEquals("PENDING", secondLedger.read(player).state());
            assertTrue(firstLedger.blocked(player));
        } finally {
            start.countDown();
            workers.shutdownNow();
            assertTrue(workers.awaitTermination(10, TimeUnit.SECONDS));
        }
    }

    @Test void committedReceiptSurvivesNewLedgerInstanceAndBlocksReconnectGrant() throws IOException {
        UUID player = UUID.randomUUID(), pokemon = UUID.randomUUID();
        GrantLedger original = new GrantLedger(temporary);
        original.reserve(player, pokemon, "revision", "entry");
        original.commit(player, pokemon);
        GrantLedger reconnected = new GrantLedger(temporary);
        assertTrue(reconnected.blocked(player));
        assertEquals(new GrantLedger.Receipt("COMMITTED", pokemon, "revision", "entry"), reconnected.read(player));
        assertThrows(FileAlreadyExistsException.class,
                () -> reconnected.reserve(player, UUID.randomUUID(), "revision", "entry"));
    }

    @Test void pendingUncertaintySurvivesReconnectInsteadOfGrantingAgain() throws IOException {
        UUID player = UUID.randomUUID(), pokemon = UUID.randomUUID();
        GrantLedger interrupted = new GrantLedger(temporary);
        interrupted.reserve(player, pokemon, "revision", "entry");
        // Deliberately do not commit: insertion or save outcome would be uncertain after interruption.
        GrantLedger reconnected = new GrantLedger(temporary);
        assertTrue(reconnected.blocked(player));
        assertEquals("PENDING", reconnected.read(player).state());
        assertEquals(pokemon, reconnected.read(player).pokemon());
        assertThrows(FileAlreadyExistsException.class,
                () -> reconnected.reserve(player, UUID.randomUUID(), "revision", "entry"));
    }

    @Test void malformedOrTruncatedReceiptRemainsBlockedAndCannotBeCleared() throws IOException {
        List<String> broken = List.of("", "{", "null", "{}", "[]", "not-json",
                "{\"state\":\"UNKNOWN\",\"pokemon\":\"" + UUID.randomUUID() + "\"}",
                "{\"state\":\"PENDING\",\"pokemon\":\"not-a-uuid\"}");
        GrantLedger ledger = new GrantLedger(temporary);
        for (String content : broken) {
            UUID player = UUID.randomUUID();
            Path receiptPath = temporary.resolve(player + ".json");
            Files.writeString(receiptPath, content);
            assertTrue(ledger.blocked(player), "Even malformed receipt files lock the player");
            assertThrows(IOException.class, () -> ledger.read(player), content);
            assertThrows(IOException.class, () -> ledger.clearRejected(player, UUID.randomUUID()));
            assertThrows(FileAlreadyExistsException.class,
                    () -> ledger.reserve(player, UUID.randomUUID(), "revision", "entry"));
            assertEquals(content, Files.readString(receiptPath));
        }
    }

    @Test void mismatchedPokemonCannotCommitOrClearReservation() throws IOException {
        GrantLedger ledger = new GrantLedger(temporary);
        UUID player = UUID.randomUUID(), pokemon = UUID.randomUUID(), different = UUID.randomUUID();
        ledger.reserve(player, pokemon, "revision", "entry");
        assertThrows(IOException.class, () -> ledger.commit(player, different));
        assertThrows(IOException.class, () -> ledger.clearRejected(player, different));
        assertEquals("PENDING", ledger.read(player).state());
        assertEquals(pokemon, ledger.read(player).pokemon());
        assertTrue(ledger.blocked(player));
    }

    @Test void committedReceiptCannotBeClearedEvenWithMatchingPokemon() throws IOException {
        GrantLedger ledger = new GrantLedger(temporary);
        UUID player = UUID.randomUUID(), pokemon = UUID.randomUUID();
        ledger.reserve(player, pokemon, "revision", "entry");
        ledger.commit(player, pokemon);
        assertThrows(IOException.class, () -> ledger.clearRejected(player, pokemon));
        assertEquals("COMMITTED", ledger.read(player).state());
        assertTrue(ledger.blocked(player));
        ledger.commit(player, pokemon); // Idempotent bookkeeping, no new Pokémon insertion.
        assertEquals("COMMITTED", ledger.read(player).state());
    }

    @Test void definiteStorageRejectionCanClearPendingReservationAndPermitLaterRetry() throws IOException {
        GrantLedger ledger = new GrantLedger(temporary);
        UUID player = UUID.randomUUID(), rejected = UUID.randomUUID(), retry = UUID.randomUUID();
        ledger.reserve(player, rejected, "revision", "entry");
        ledger.clearRejected(player, rejected);
        assertFalse(ledger.blocked(player));
        assertFalse(Files.exists(temporary.resolve(player + ".json")));
        GrantLedger reconnected = new GrantLedger(temporary);
        reconnected.reserve(player, retry, "revision", "entry");
        assertEquals(retry, reconnected.read(player).pokemon());
        assertEquals("PENDING", reconnected.read(player).state());
    }

    @Test void playerReceiptsAreIndependent() throws IOException {
        GrantLedger ledger = new GrantLedger(temporary);
        UUID alice = UUID.randomUUID(), bob = UUID.randomUUID();
        UUID alicePokemon = UUID.randomUUID(), bobPokemon = UUID.randomUUID();
        ledger.reserve(alice, alicePokemon, "revision", "entry");
        assertFalse(ledger.blocked(bob));
        ledger.reserve(bob, bobPokemon, "revision", "entry");
        ledger.commit(alice, alicePokemon);
        assertEquals("COMMITTED", ledger.read(alice).state());
        assertEquals("PENDING", ledger.read(bob).state());
        assertEquals(bobPokemon, ledger.read(bob).pokemon());
    }
}
