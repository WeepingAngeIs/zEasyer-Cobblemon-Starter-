# Easier Cobblemon Starter

A standalone client/server addon targeting **Minecraft 1.21.1, NeoForge 21.1.249 and the exact Cobblemon NeoForge 1.8.4+1.21.1 binary used by the supplied Unyielding exports**. The addon belongs on both the client and server; it does not require Unyielding's own mod JAR. This branch is a test build and does not install into any existing instance.

## Preserved Unyielding preset

The bundled preset comes from the actual `overrides/config/cobblemon/starters.json` in Anya's supplied **Cobblemon Unyielding 1.0.14** and **1.0.15** exports. Those files are byte-identical (SHA-256 `591835a82ae1bfdc72ef8e07292eae6ea82cd9cd2c2f5971bc41263907d24e6d`). The source copy is in [evidence/source/starters.json](evidence/source/starters.json); source archive hashes are bundled in [presets/provenance.json](src/main/resources/presets/provenance.json). The exact dependency fingerprint and verification scope are recorded in [evidence/README.md](evidence/README.md).

All **16 groups and 153 entries** preserve their sequence, original names, numeric order, display-name keys, raw properties and behavior flags. Kanto 2, Johto 2/3, Hoenn 2/3, Sinnoh 2 and Unova2 remain separate groups. All source entries retain level 10, including Alolan Vulpix and Hisuian Zorua. Paldea alone retains the original global surprise-choice flag. The revised screen also offers a separate visible Random action, described below. Stable IDs are additional explicit fields and should remain unchanged when reordering entries.

## Edit and preview

On first start, the addon writes `config/easierstarter/roster.json`. Edit this readable JSON in a text editor. Every region permits **1–20 Pokémon entries**; a random action is a separate confirmation action, not an extra animated card. All region and entry IDs must be unique across the file. IDs use lowercase letters, digits, dots, underscores or hyphens, start with a letter or digit, and are at most 64 characters. The file order determines region and starter order; preserved `order` values remain available for integrations.

* `/easierstarter` opens the player picker if eligible.
* `/easierstarter preview` is an in-game command requiring operator level 2. It validates the edited candidate and opens a clearly marked preview, including for an administrator who has already chosen a starter. It does not activate the candidate, mark the player prompted, select a starter, write a grant receipt, or add a Pokémon.
* `/easierstarter reload` requires operator level 2 and also works from the server console. It validates species/forms and structure before atomically saving a last-known-good copy and activating the new revision. Open screens receive a refreshed session and require a new inspection and confirmation.

Invalid JSON, duplicate IDs, unknown species/forms, unsupported property tokens, or a 21st entry reject the whole candidate. Failed reloads retain the active roster. On startup, invalid edits fall back to a valid `last-known-good.json` while leaving the edited file intact. With no valid fallback, starter selection stays closed and administrators receive a validation error. No player reset command is included.

The addon owns the roster and requires `useConfigStarters: true`. It does not merge datapack starter categories into the preserved preset. Other gameplay or species datapacks remain available through Cobblemon's registries.

## Picking a starter

The top of the screen contains compact region tabs in their original order and a horizontal roulette strip. Each card shows a static pixel portrait beside its name before selection. Dragging moves the cards and portraits continuously; releasing snaps to a starter. Click, mouse wheel, arrow keys and Home/End also browse. Rendering and hit testing share the same fractional GUI coordinates and clipping bounds. Entries outside the strip cannot be clicked. Browsing never grants a Pokémon.

The highlighted starter appears large in the center, with separate **Confirm** and **Random** buttons below. The Minecraft world remains visible: neither the picker nor its confirmation card adds fullscreen dimming or blur. Only one large model animates. The installed Cobblemon 1.8.4 assets provide the portraits; where no optional 2D sprite is supplied, a small static image is cached from the matching model and form. No Pokémon artwork is bundled in this addon.

Named choices are inspected through the server. It keeps one temporary, unowned candidate for the current selection and confirms that same species/form. Normal shiny, tera and size rolls occur only on confirmation. **Random** now draws uniformly from the complete current roster and reveals the concrete candidate, including its region and form. It requires the same separate confirmation as a manually browsed choice; confirmation does not reroll the visible result. Duplicate species in the original roster remain separate entries with their original weight. The source roster's Paldea-only surprise flag and its legacy server action remain unchanged; the visible Random control is an additional action. Random is disabled in administrator preview sessions.

The server checks the player's session nonce, current roster revision, region/entry ID, inspection token, current eligibility and a durable per-world receipt before adding a Pokémon. A changed selection must be inspected again before confirmation. Old scroll indices and legacy Cobblemon selection packets cannot grant through the installed starter handler. Existing `starterSelected`, `starterUUID`, locks and party/PC contents are respected. Preview sessions cannot grant, including forged confirmation requests.

Receipts live under the world's `data/easierstarter/claims/`. A pending or uncertain receipt prevents automatic retry after reconnect; an administrator must inspect the receipt and the actual party/PC before manual recovery. Do not delete these files to reset a player. The addon does not claim an atomic transaction spanning Cobblemon's asynchronous disk stores and an abrupt host power loss; it fails closed to prevent duplicate delivery.

## Verification

All compilation and test execution for this work is restricted to the standard free `ubuntu-24.04` GitHub-hosted runner in [.github/workflows/hosted-test.yml](.github/workflows/hosted-test.yml). The workflow creates disposable server worlds and a client inside that runner. It does not use a live or TEST instance. No local build is part of this work.

The workflow defines three complementary layers. Their presence in the repository is not a passing result: use the completed reports for the exact commit being reviewed.

| Layer | Coverage | Execution boundary |
| --- | --- | --- |
| JUnit | Exact source mapping; 15/16/20 entries and 21 rejection; logical layout, clipping and hitboxes; last-row focus; reload/fallback; nonce/preview/expiry checks; concurrent receipt reservation and persistence | Java unit tests, including real temporary files and concurrent reservation threads; no rendered game |
| Server GameTests | All 153 source properties in the actual Cobblemon registry; forms; real grants; legacy-handler protection; prior picks; duplicates; reconnects; permission checks; reload while open; event-driven invalidation | Actual Minecraft/NeoForge/Cobblemon dedicated server with simulated players and Netty connections |
| Rendered client acceptance | 15/16/20 entries at GUI scales 1–4, plus a 640×480 window; moving strip and snap, clipped hitboxes, keyboard browsing, sprites and large model; stale inspection rejection; visible Random, confirmation/cancel and exactly matching grant; duplicate and prior-pick rejection | Actual modded client with software OpenGL, connected over loopback TCP to a disposable dedicated server; automated input |

The rendered probe requests **13 size/scale cases** and saves screenshots. It loads the actual distributable JAR in the client and server, with separate CI-only helper classes; loose production outputs are removed from those launch inputs. Both runtimes verify the loaded mod's primary path and JAR hash, and the launcher checks that the JAR bytes did not change. The client and server must observe the same single Pokémon UUID, exact species/form/level, and a committed server receipt. This uses a NeoForge development launcher and a synthetic roster fixture; full Unyielding pack gameplay and visual review are separate checks. A successful process exit alone is insufficient: both server-runtime and real-client evidence gates must complete.

Only a successful workflow uploads `easier-starter-tested-<commit>`, containing the exact JAR and `verification.json` with its SHA-256, byte size, source commit and run ID. `easier-starter-evidence-<commit>` contains available reports, logs and rendered screenshots, including when a run fails. See [evidence/README.md](evidence/README.md) for how to read those results and their limits. CI-only classes and the GameTest structure are excluded from the distributable. Cobblemon and its assets are dependencies and are not redistributed inside this addon.
