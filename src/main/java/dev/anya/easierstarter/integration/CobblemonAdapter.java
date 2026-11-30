package dev.anya.easierstarter.integration;

import com.cobblemon.mod.common.Cobblemon;
import com.cobblemon.mod.common.advancement.CobblemonCriteria;
import com.cobblemon.mod.common.api.events.CobblemonEvents;
import com.cobblemon.mod.common.api.events.starter.StarterChosenEvent;
import com.cobblemon.mod.common.api.pokemon.PokemonProperties;
import com.cobblemon.mod.common.api.pokemon.PokemonSpecies;
import com.cobblemon.mod.common.api.properties.CustomPokemonProperty;
import com.cobblemon.mod.common.api.properties.CustomPokemonPropertyType;
import com.cobblemon.mod.common.api.storage.player.GeneralPlayerData;
import com.cobblemon.mod.common.api.storage.player.PlayerInstancedDataStoreTypes;
import com.cobblemon.mod.common.pokemon.FormData;
import com.cobblemon.mod.common.pokemon.Pokemon;
import com.cobblemon.mod.common.pokemon.Species;
import com.cobblemon.mod.common.world.gamerules.CobblemonGameRules;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerPlayer;

import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.Locale;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Consumer;

/**
 * Small, version-specific boundary for Cobblemon 1.8.4+1.21.1.
 * Uses its public starter event, player-data and storage APIs. This class never
 * clears a prior pick, rewrites a party, or invokes the legacy index-based grant.
 * All methods which touch player state must run on the server thread.
 */
public final class CobblemonAdapter {
    private CobblemonAdapter() {}

    private static final Set<UUID> IN_PROGRESS = ConcurrentHashMap.newKeySet();
    private static final Set<String> BASE_KEYS = Set.of(
            "species", "form", "gender", "level", "lvl", "l", "shiny", "s", "alpha", "is_alpha",
            "friendship", "fullness", "pokeball", "nature", "ability", "status", "nickname", "nick",
            "type", "elemental_type", "tera_type", "tera", "dmax_level", "dmax", "gmax_factor", "gmax",
            "tradeable", "tradable", "originaltrainertype", "ottype", "originaltrainer", "ot", "moves",
            "moveset_builders", "movesetbuilders", "moveset_builder", "movesetbuilder", "helditem", "held_item",
            "min_perfect_ivs", "scale_modifier", "hp_iv", "attack_iv", "defence_iv", "defense_iv",
            "special_attack_iv", "special_defence_iv", "special_defense_iv", "speed_iv", "hp_ev", "attack_ev",
            "defence_ev", "defense_ev", "special_attack_ev", "special_defence_ev", "special_defense_ev", "speed_ev");
    private static final Set<String> BARE_FLAGS = Set.of("shiny", "s", "alpha", "is_alpha", "gmax_factor", "gmax",
            "tradeable", "tradable", "male", "female", "genderless");
    private static final Set<String> REGIONAL_FORMS = Set.of("alolan", "galarian", "hisuian", "paldean");

    public record Descriptor(String speciesId, String formName, Set<String> aspects, int level) {
        public Descriptor { aspects = Set.copyOf(aspects); }
    }

    /** Server-only, ephemeral; retain at most one for each player's open picker. */
    public record PreparedChoice(UUID ownerUuid, String raw, Pokemon pokemon, Descriptor descriptor) {}

    public enum Status { SUCCESS, CANCELLED, INELIGIBLE, VALIDATION_FAILED, STORAGE_REJECTED, UNCERTAIN_FAILURE }

    public record GrantResult(Status status, UUID pokemonUuid, String message) {
        public boolean successful() { return status == Status.SUCCESS; }
    }

    /** Parse against the currently loaded species/properties registry; never substitute a random species. */
    public static PokemonProperties parse(String raw) {
        if (raw == null || raw.isBlank() || raw.length() > 2048 || raw.indexOf('\n') >= 0 || raw.indexOf('\r') >= 0) {
            throw new IllegalArgumentException("Starter properties must contain 1–2048 characters on one line.");
        }
        PokemonProperties props = PokemonProperties.Companion.parse(raw.trim());
        String parsedSpecies = props.getSpecies();
        if (parsedSpecies == null || parsedSpecies.equalsIgnoreCase("random")) {
            throw new IllegalArgumentException("Starter entry must name one known species; use the region random option for random choices.");
        }
        ResourceLocation id = ResourceLocation.tryParse(parsedSpecies.indexOf(':') < 0 ? "cobblemon:" + parsedSpecies : parsedSpecies);
        Species species = id == null ? null : PokemonSpecies.INSTANCE.getByIdentifier(id);
        if (species == null) throw new IllegalArgumentException("Unknown starter species: " + parsedSpecies);
        validateTokens(raw.trim(), props, species);
        String form = props.getForm();
        if (form != null && species.getForms().stream().noneMatch(f -> f.formOnlyShowdownId().equalsIgnoreCase(form))) {
            throw new IllegalArgumentException("Unknown form '" + form + "' for " + id + ".");
        }
        return props;
    }

    /**
     * Resolves a deterministic catalogue descriptor without creating any Pokemon.
     * This is suitable for list labels; the selected model must use the descriptor
     * returned by prepare(), so unspecified randomized traits match the final grant.
     */
    public static Descriptor describe(String raw) {
        PokemonProperties props = parse(raw);
        String id = props.getSpecies();
        Species species = PokemonSpecies.INSTANCE.getByIdentifier(ResourceLocation.parse(id.indexOf(':') < 0 ? "cobblemon:" + id : id));
        FormData form = props.getForm() == null ? species.getForm(props.getAspects())
                : species.getForms().stream().filter(f -> f.formOnlyShowdownId().equalsIgnoreCase(props.getForm())).findFirst().orElseThrow();
        Set<String> aspects = new LinkedHashSet<>(props.getAspects());
        aspects.addAll(form.getAspects());
        return new Descriptor(species.getResourceIdentifier().toString(), form.getName(), aspects,
                props.getLevel() == null ? 1 : props.getLevel());
    }

    /**
     * Prepares the selected candidate without a starter event, ownership, storage,
     * eligibility mutation, or grant. Shiny/tera/scale rolls still happen on confirm,
     * so reopening a preview cannot reroll the starter's shiny chance. Preview mode may call this for an administrator
     * who has already picked: eligibility is checked only on the grant path.
     */
    public static PreparedChoice prepare(ServerPlayer player, String raw) {
        requireServerThread(player);
        PokemonProperties props = parse(raw);
        Pokemon pokemon = new Pokemon();
        props.apply(pokemon);
        pokemon.initialize();
        checkRequestedForm(props, pokemon);
        Descriptor catalogue = describe(raw);
        if (!catalogue.speciesId().equals(pokemon.getSpecies().getResourceIdentifier().toString())) {
            throw new IllegalArgumentException("Resolved species differs from the configured species.");
        }
        // Explicit aspect forms must survive property resolution. Unspecified
        // variants keep Cobblemon's normal initialization/randomization behavior.
        if (!props.getAspects().isEmpty()) {
            Species species = pokemon.getSpecies();
            FormData requested = species.getForm(props.getAspects());
            if (!requested.equals(species.getStandardForm()) && !requested.getName().equals(pokemon.getForm().getName())) {
                throw new IllegalArgumentException("Configured form differs from the resolved Pokémon.");
            }
        }
        if (player.level().getGameRules().getBoolean(CobblemonGameRules.SHINY_STARTERS)) pokemon.setShiny(true);
        Descriptor descriptor = new Descriptor(pokemon.getSpecies().getResourceIdentifier().toString(),
                pokemon.getForm().getName(), pokemon.getAspects(), pokemon.getLevel());
        return new PreparedChoice(player.getUUID(), raw, pokemon, descriptor);
    }

    public static GeneralPlayerData playerData(ServerPlayer player) {
        return Cobblemon.INSTANCE.getPlayerDataManager().getGenericData(player);
    }

    public static boolean isEligible(ServerPlayer player) {
        GeneralPlayerData data = playerData(player);
        return !data.getStarterSelected() && data.getStarterUUID() == null && !data.getStarterLocked();
    }

    public static void assertEligible(ServerPlayer player) {
        if (!isEligible(player)) throw new IllegalStateException("This player has already picked a starter or starter selection is locked.");
    }

    public static void markPrompted(ServerPlayer player) {
        requireServerThread(player);
        GeneralPlayerData data = playerData(player);
        data.setStarterPrompted(true);
        savePlayerData(data);
        data.sendToPlayer(player);
    }

    /** Preserve global starter options without altering any existing player's state. */
    public static void setPromptDefaults(boolean allowOnJoin, boolean promptOnce) {
        Cobblemon.INSTANCE.getStarterConfig().setAllowStarterOnJoin(allowOnJoin);
        Cobblemon.INSTANCE.getStarterConfig().setPromptStarterOnceOnly(promptOnce);
    }

    /**
     * The caller must check its current roster revision, entry ID and durable claim
     * ledger before entering here. Its callback MUST durably reserve the given UUID
     * before returning; an exception prevents storage insertion. An uncertain result
     * must retain that reservation and must never be blindly retried.
     */
    public static GrantResult grant(ServerPlayer player, String raw, Consumer<UUID> durableReserveBeforeStorage) {
        try {
            return grantPrepared(player, prepare(player, raw), durableReserveBeforeStorage);
        } catch (Exception failure) {
            return result(Status.VALIDATION_FAILED, null, "Starter validation failed: " + safeMessage(failure));
        }
    }

    /** Grants exactly the unowned candidate that supplied the selected preview. */
    public static GrantResult grantPrepared(ServerPlayer player, PreparedChoice prepared, Consumer<UUID> durableReserveBeforeStorage) {
        requireServerThread(player);
        if (!IN_PROGRESS.add(player.getUUID())) return result(Status.INELIGIBLE, null, "A starter request is already in progress.");
        UUID candidateId = null;
        boolean reserveAttempted = false;
        boolean storageAttempted = false;
        try {
            if (!isEligible(player)) return result(Status.INELIGIBLE, null, "You have already selected a starter, or selection is locked.");
            if (prepared == null || !player.getUUID().equals(prepared.ownerUuid())) return result(Status.VALIDATION_FAILED, null, "Preview does not belong to this player.");
            PokemonProperties props = parse(prepared.raw());
            Descriptor expected = prepared.descriptor();
            Pokemon created = prepared.pokemon();
            if (created.getStoreCoordinates().get() != null) return result(Status.INELIGIBLE, created.getUuid(), "This starter was already delivered.");
            checkIdentity(expected, props, created);
            UUID createdId = created.getUuid();
            props.roll(created, player); // Exactly once, after confirmation; same object/form as the preview.
            checkIdentity(expected, props, created);
            StarterChosenEvent event = new StarterChosenEvent(player, props, created);
            CobblemonEvents.STARTER_CHOSEN.post(event);
            if (event.isCanceled()) return result(Status.CANCELLED, null, "Starter selection was cancelled by another mod.");
            Pokemon pokemon = event.getPokemon();
            if (pokemon == null || !createdId.equals(pokemon.getUuid()) || pokemon.getStoreCoordinates().get() != null) {
                return result(Status.VALIDATION_FAILED, null, "Another mod substituted an existing or unrelated Pokémon; no starter was granted.");
            }
            checkIdentity(expected, props, pokemon);
            if (!isEligible(player)) return result(Status.INELIGIBLE, null, "Starter eligibility changed while the choice was being checked.");
            if (player.level().getGameRules().getBoolean(CobblemonGameRules.SHINY_STARTERS)) pokemon.setShiny(true);
            candidateId = pokemon.getUuid();
            reserveAttempted = true;
            durableReserveBeforeStorage.accept(candidateId);
            storageAttempted = true;
            boolean added = Cobblemon.INSTANCE.getStorage().getParty(player).add(pokemon);
            if (!added) return result(Status.STORAGE_REJECTED, candidateId, "Your party and PC could not accept the starter. No Pokémon was added.");
            GeneralPlayerData data = playerData(player);
            data.setStarterSelected(true);
            data.setStarterUUID(candidateId);
            savePlayerData(data);
            data.sendToPlayer(player);
            CobblemonCriteria.PICK_STARTER.trigger(player, pokemon);
            return result(Status.SUCCESS, candidateId, "Starter selected.");
        } catch (Exception failure) {
            Cobblemon.LOGGER.error("Easier Starter grant failed for {} (reservation attempted={}, storage attempted={})",
                    player.getUUID(), reserveAttempted, storageAttempted, failure);
            // A callback may have written its reservation before throwing; never
            // classify such failures as safely retryable based on this method alone.
            return result(reserveAttempted ? Status.UNCERTAIN_FAILURE : Status.VALIDATION_FAILED,
                    candidateId, reserveAttempted
                            ? "Starter delivery needs administrator review; your choice is reserved to prevent a duplicate."
                            : "Starter validation failed: " + safeMessage(failure));
        } finally {
            IN_PROGRESS.remove(player.getUUID());
        }
    }

    /** Queries the public stores for recovery/audit; never moves or creates a Pokémon. */
    public static boolean containsOwnedPokemon(ServerPlayer player, UUID pokemonId) {
        if (pokemonId == null) return false;
        for (var party : Cobblemon.INSTANCE.getStorage().getParties(player.getUUID(), player.registryAccess())) {
            if (party.get(pokemonId) != null) return true;
        }
        for (var pc : Cobblemon.INSTANCE.getStorage().getPCs(player.getUUID(), player.registryAccess())) {
            if (pc.get(pokemonId) != null) return true;
        }
        return false;
    }

    private static void savePlayerData(GeneralPlayerData data) {
        Cobblemon.INSTANCE.getPlayerDataManager().saveSingle(data, PlayerInstancedDataStoreTypes.INSTANCE.getGENERAL());
    }

    private static void checkIdentity(Descriptor expected, PokemonProperties props, Pokemon pokemon) {
        if (!expected.speciesId().equals(pokemon.getSpecies().getResourceIdentifier().toString())
                || !expected.formName().equals(pokemon.getForm().getName())
                || expected.level() != pokemon.getLevel()) {
            throw new IllegalArgumentException("The resolved species, form or level differs from the preview; no starter was granted.");
        }
        checkRequestedForm(props, pokemon);
    }

    private static void checkRequestedForm(PokemonProperties props, Pokemon pokemon) {
        if (props.getForm() != null && !pokemon.getForm().formOnlyShowdownId().equalsIgnoreCase(props.getForm())) {
            throw new IllegalArgumentException("Form '" + props.getForm() + "' does not survive Cobblemon's property resolution. Use its registered form/region property.");
        }
    }

    private static void validateTokens(String raw, PokemonProperties props, Species species) {
        Set<String> seen = new HashSet<>();
        for (String token : raw.split("\\s+")) {
            int separator = token.indexOf('=');
            if (separator >= 0) {
                String key = token.substring(0, separator).toLowerCase(Locale.ROOT);
                String value = token.substring(separator + 1);
                if (value.isEmpty()) throw new IllegalArgumentException("Empty value for property '" + key + "'.");
                if (!seen.add(key)) throw new IllegalArgumentException("Duplicate property '" + key + "'.");
                if (!BASE_KEYS.contains(key) && !recognizedCustom(key, value, false, props)) {
                    throw new IllegalArgumentException("Unknown or invalid starter property '" + key + "'.");
                }
                if (key.equals("level") || key.equals("lvl") || key.equals("l")) {
                    int requested;
                    try { requested = Integer.parseInt(value); }
                    catch (NumberFormatException invalid) { throw new IllegalArgumentException("Starter level must be a whole number."); }
                    if (props.getLevel() == null || requested != props.getLevel()) throw new IllegalArgumentException("Starter level is outside Cobblemon's allowed range.");
                }
                if (Set.of("shiny", "s", "alpha", "is_alpha", "gmax_factor", "gmax", "tradeable", "tradable").contains(key)
                        && !Set.of("true", "yes", "1", "false", "no", "0").contains(value.toLowerCase(Locale.ROOT))) {
                    throw new IllegalArgumentException("Starter property '" + key + "' requires true or false.");
                }
                if ((key.equals("pokeball") && props.getPokeball() == null)
                        || (key.equals("nature") && props.getNature() == null)
                        || (key.equals("ability") && props.getAbility() == null)
                        || (key.equals("status") && props.getStatus() == null)
                        || (key.equals("gender") && props.getGender() == null)) {
                    throw new IllegalArgumentException("Unknown value for starter property '" + key + "'.");
                }
                if (REGIONAL_FORMS.contains(key) && Set.of("true", "yes", "1").contains(value.toLowerCase(Locale.ROOT))) {
                    validateRegionalForm(key, props, species);
                }
            } else {
                String normalized = token.toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9_:]", "");
                String speciesId = species.getResourceIdentifier().toString();
                boolean speciesToken = normalized.equals(speciesId)
                        || (species.getResourceIdentifier().getNamespace().equals("cobblemon") && normalized.equals(species.getResourceIdentifier().getPath()));
                if (!speciesToken && !BARE_FLAGS.contains(normalized) && !recognizedCustom("", token, true, props)) {
                    throw new IllegalArgumentException("Unknown starter property or form '" + token + "'.");
                }
                if (REGIONAL_FORMS.contains(normalized)) validateRegionalForm(normalized, props, species);
            }
        }
    }

    private static boolean recognizedCustom(String key, String value, boolean bare, PokemonProperties parsed) {
        for (CustomPokemonPropertyType<?> type : CustomPokemonProperty.Companion.getProperties()) {
            // A bare feature such as Alolan is a named boolean key, with a null
            // value, in Cobblemon's parser. It is not restricted to !needsKey.
            for (String registered : type.getKeys()) {
                if (registered.equalsIgnoreCase(bare ? value : key)) {
                    if (wasParsed(type.fromString(bare ? null : value), parsed)) return true;
                    if (!bare && wasParsed(type.fromString(value.toLowerCase(Locale.ROOT)), parsed)) return true;
                }
            }
            if (bare && !type.getNeedsKey()) {
                if (wasParsed(type.fromString(value), parsed)
                        || wasParsed(type.fromString(value.toLowerCase(Locale.ROOT)), parsed)) return true;
            }
        }
        return false;
    }

    private static boolean wasParsed(CustomPokemonProperty candidate, PokemonProperties parsed) {
        if (candidate == null) return false;
        String canonical = candidate.asString();
        return parsed.getCustomProperties().stream().anyMatch(property -> canonical.equals(property.asString()));
    }

    private static void validateRegionalForm(String requested, PokemonProperties properties, Species species) {
        FormData resolved = species.getForm(properties.getAspects());
        if (!resolved.formOnlyShowdownId().equalsIgnoreCase(requested)
                && resolved.getAspects().stream().noneMatch(aspect -> aspect.equalsIgnoreCase(requested))) {
            throw new IllegalArgumentException("Regional form '" + requested + "' is unavailable for "
                    + species.getResourceIdentifier() + ".");
        }
    }

    private static void requireServerThread(ServerPlayer player) {
        if (player.getServer() == null || !player.getServer().isSameThread()) throw new IllegalStateException("Starter operations must run on the server thread.");
    }

    private static GrantResult result(Status status, UUID pokemonId, String message) { return new GrantResult(status, pokemonId, message); }
    private static String safeMessage(Exception failure) { return failure.getMessage() == null ? failure.getClass().getSimpleName() : failure.getMessage(); }
}
