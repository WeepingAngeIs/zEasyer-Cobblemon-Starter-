package dev.anya.easierstarter.network;

import dev.anya.easierstarter.core.Roster;
import java.util.Map;
import java.util.Set;

/** Server-authored immutable view; entry IDs, never view positions, cross the wire. */
public record PickerState(String status, String message, String sessionId, String revision,
                          boolean preview, Roster roster, Map<String, EntryView> entries,
                          String suggestedEntryId, String inspectedEntryId, String inspectionToken) {
    public record EntryView(String id, String regionId, String speciesId, String formName,
                            Set<String> aspects, int level) {}
}
