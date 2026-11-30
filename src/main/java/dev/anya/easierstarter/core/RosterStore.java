package dev.anya.easierstarter.core;

import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.util.Objects;
import java.util.function.Consumer;

/** Owns the editable candidate and a durable, validated last-known-good snapshot. */
public final class RosterStore {
    public record Snapshot(String revision, Roster roster) {
        public Snapshot {
            Objects.requireNonNull(revision, "revision");
            Objects.requireNonNull(roster, "roster");
        }
    }

    private final Path directory;
    private final Path rosterPath;
    private final Path lastKnownGoodPath;
    private final Consumer<Roster> runtimeValidator;
    private volatile Snapshot active;
    private volatile String lastLoadWarning = "";

    /** directory is the mod directory, normally FMLPaths.CONFIGDIR.resolve("easierstarter"). */
    public RosterStore(Path directory, Consumer<Roster> runtimeValidator) {
        this.directory = Objects.requireNonNull(directory, "directory").toAbsolutePath().normalize();
        this.rosterPath = this.directory.resolve("roster.json");
        this.lastKnownGoodPath = this.directory.resolve("last-known-good.json");
        this.runtimeValidator = Objects.requireNonNull(runtimeValidator, "runtimeValidator");
    }

    public RosterStore(Path directory) { this(directory, ignored -> {}); }

    public Path rosterPath() { return rosterPath; }
    public Path lastKnownGoodPath() { return lastKnownGoodPath; }
    public String lastLoadWarning() { return lastLoadWarning; }

    public Snapshot active() {
        Snapshot value = active;
        if (value == null) throw new IllegalStateException("Starter roster is not loaded");
        return value;
    }

    /** Startup only: invalid edits are left intact; a valid saved snapshot may be used instead. */
    public synchronized Snapshot load() throws IOException {
        Files.createDirectories(directory);
        if (!Files.exists(rosterPath)) {
            try (InputStream in = RosterStore.class.getResourceAsStream("/presets/unyielding.json")) {
                if (in == null) throw new IOException("Missing bundled Unyielding preset");
                byte[] bytes = in.readNBytes(RosterCodec.MAX_JSON_BYTES + 1);
                // Validate even the bundled copy before writing it, including runtime species checks.
                checked(bytes, "bundled Unyielding preset");
                atomicWrite(rosterPath, bytes);
            }
        }
        try {
            Snapshot candidate = readChecked(rosterPath);
            persist(candidate);
            active = candidate;
            lastLoadWarning = "";
            return candidate;
        } catch (IOException candidateFailure) {
            if (!Files.exists(lastKnownGoodPath)) throw candidateFailure;
            try {
                Snapshot fallback = readChecked(lastKnownGoodPath);
                active = fallback;
                lastLoadWarning = "The edited roster was not activated: " + candidateFailure.getMessage()
                        + ". Using last-known-good.json; roster.json was preserved for correction.";
                return fallback;
            } catch (IOException fallbackFailure) {
                candidateFailure.addSuppressed(fallbackFailure);
                throw new IOException(candidateFailure.getMessage() + "; last-known-good fallback also failed: "
                        + fallbackFailure.getMessage(), candidateFailure);
            }
        }
    }

    /** Reads and validates the candidate only. Does not write files, alter eligibility or activate it. */
    public synchronized Snapshot preview() throws IOException {
        return readChecked(rosterPath);
    }

    /** Invalid edits throw while retaining the currently active snapshot and saved fallback. */
    public synchronized Snapshot reload() throws IOException {
        Snapshot candidate = readChecked(rosterPath);
        persist(candidate); // Do not advertise a new revision until its fallback is durably written.
        active = candidate;
        lastLoadWarning = "";
        return candidate;
    }

    private Snapshot readChecked(Path path) throws IOException {
        try (InputStream in = Files.newInputStream(path)) {
            return checked(in.readNBytes(RosterCodec.MAX_JSON_BYTES + 1), path.getFileName().toString());
        } catch (IOException e) {
            throw new IOException("Cannot load " + path.getFileName() + ": " + e.getMessage(), e);
        }
    }

    private Snapshot checked(byte[] bytes, String source) throws IOException {
        try {
            Roster roster = RosterCodec.decode(bytes);
            runtimeValidator.accept(roster);
            return new Snapshot(RosterCodec.revision(roster), roster);
        } catch (RuntimeException e) {
            throw new IOException(source + " failed validation: " + e.getMessage(), e);
        }
    }

    private void persist(Snapshot candidate) throws IOException {
        atomicWrite(lastKnownGoodPath, RosterCodec.encode(candidate.roster()).getBytes(StandardCharsets.UTF_8));
    }

    private void atomicWrite(Path target, byte[] bytes) throws IOException {
        Files.createDirectories(directory);
        Path temporary = Files.createTempFile(directory, ".roster-", ".tmp");
        try {
            try (FileChannel channel = FileChannel.open(temporary, StandardOpenOption.WRITE,
                    StandardOpenOption.TRUNCATE_EXISTING)) {
                ByteBuffer remaining = ByteBuffer.wrap(bytes);
                while (remaining.hasRemaining()) channel.write(remaining);
                channel.force(true);
            }
            // No non-atomic fallback: an unsupported file system must leave the active roster alone.
            Files.move(temporary, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        } finally {
            Files.deleteIfExists(temporary);
        }
    }
}
