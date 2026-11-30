package dev.anya.easierstarter.core;

import java.util.List;
import java.util.Objects;

/** Immutable, ordered starter data. IDs are stored explicitly and never derived from a screen index. */
public record Roster(
        int schemaVersion,
        boolean allowStarterOnJoin,
        boolean promptStarterOnceOnly,
        boolean useConfigStarters,
        List<Region> regions) {
    public static final int SCHEMA_VERSION = 1;
    public static final int MAX_REGIONS = 64;
    public static final int MAX_ENTRIES_PER_REGION = 20;
    public static final int MAX_PROPERTIES_BYTES = 256;

    public Roster {
        regions = List.copyOf(Objects.requireNonNull(regions, "regions"));
    }

    public record Region(String id, String name, int order, String displayName,
                         List<Entry> entries, boolean randomStarter) {
        public Region {
            Objects.requireNonNull(id, "region id");
            Objects.requireNonNull(name, "region name");
            Objects.requireNonNull(displayName, "region displayName");
            entries = List.copyOf(Objects.requireNonNull(entries, "entries"));
        }
    }

    public record Entry(String id, String properties) {
        public Entry {
            Objects.requireNonNull(id, "entry id");
            Objects.requireNonNull(properties, "entry properties");
        }
    }
}
