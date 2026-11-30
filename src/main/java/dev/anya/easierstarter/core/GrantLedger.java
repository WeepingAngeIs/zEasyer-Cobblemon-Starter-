package dev.anya.easierstarter.core;

import com.google.gson.Gson;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.UUID;

/** Durable deny-on-uncertainty journal. A pending grant never becomes eligible merely on reconnect. */
public final class GrantLedger {
    private static final Gson GSON = new Gson();
    private final Path directory;
    public record Receipt(String state, UUID pokemon, String revision, String entryId) {}
    public GrantLedger(Path directory) throws IOException { this.directory = directory; Files.createDirectories(directory); }
    private Path path(UUID player) { return directory.resolve(player + ".json"); }
    public synchronized boolean blocked(UUID player) { return Files.exists(path(player)); }
    public synchronized Receipt read(UUID player) throws IOException {
        try {
            Receipt receipt = GSON.fromJson(Files.readString(path(player)), Receipt.class);
            if (receipt == null || receipt.pokemon() == null || !("PENDING".equals(receipt.state()) || "COMMITTED".equals(receipt.state())))
                throw new IOException("Unrecognized starter receipt; selection remains locked.");
            return receipt;
        } catch (RuntimeException e) { throw new IOException("Unreadable starter receipt; selection remains locked.", e); }
    }
    public synchronized void reserve(UUID player, UUID pokemon, String revision, String entryId) throws IOException {
        byte[] bytes = GSON.toJson(new Receipt("PENDING", pokemon, revision, entryId)).getBytes(StandardCharsets.UTF_8);
        try (FileChannel file = FileChannel.open(path(player), StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE)) {
            ByteBuffer buffer = ByteBuffer.wrap(bytes);
            while (buffer.hasRemaining()) file.write(buffer);
            file.force(true);
        }
    }
    public synchronized void commit(UUID player, UUID pokemon) throws IOException {
        Receipt old = read(player);
        if (!pokemon.equals(old.pokemon())) throw new IOException("Starter receipt identity mismatch.");
        Path temporary = Files.createTempFile(directory, player + "-", ".tmp");
        try {
            byte[] bytes = GSON.toJson(new Receipt("COMMITTED", pokemon, old.revision(), old.entryId())).getBytes(StandardCharsets.UTF_8);
            try (FileChannel file = FileChannel.open(temporary, StandardOpenOption.WRITE)) {
                ByteBuffer buffer = ByteBuffer.wrap(bytes); while (buffer.hasRemaining()) file.write(buffer); file.force(true);
            }
            Files.move(temporary, path(player), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        } finally { Files.deleteIfExists(temporary); }
    }
    /** Only used when storage explicitly reported no insertion; never for uncertain exceptions. */
    public synchronized void clearRejected(UUID player, UUID pokemon) throws IOException {
        Receipt old = read(player);
        if (!"PENDING".equals(old.state()) || !pokemon.equals(old.pokemon())) throw new IOException("Cannot clear a completed starter grant.");
        Files.delete(path(player));
    }
}
