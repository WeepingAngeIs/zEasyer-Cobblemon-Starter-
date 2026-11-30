# Easier Cobblemon Starter

A standalone client/server addon for **Minecraft 1.21.1, NeoForge 21.1.249 and Cobblemon 1.8.4**. This branch is a test build; it does not install into any existing instance.

## Preserved Unyielding preset

The bundled preset comes from the actual `overrides/config/cobblemon/starters.json` in Anya's supplied **Cobblemon Unyielding 1.0.14** and **1.0.15** exports. Those files are byte-identical (SHA-256 `591835a82ae1bfdc72ef8e07292eae6ea82cd9cd2c2f5971bc41263907d24e6d`). The source copy is in `evidence/source/starters.json`; complete hashes and dependency provenance are bundled in `presets/provenance.json`.

All **16 groups and 153 entries** preserve their sequence, original names, numeric order, display-name keys, raw properties and behavior flags. Kanto 2, Johto 2/3, Hoenn 2/3, Sinnoh 2 and Unova2 remain separate groups. All source entries retain level 10, including Alolan Vulpix and Hisuian Zorua. Paldea alone offers the original global random choice. Stable IDs are additional explicit fields and should remain unchanged when reordering entries.

## Edit and preview

On first start, the addon writes `config/easierstarter/roster.json`. Edit this readable JSON in a text editor. Every region permits **1–20 Pokémon entries**; a random action is a separate confirmation action, not an extra animated card. All IDs must be unique. The file order determines region and starter order; preserved `order` values remain available for integrations.

* `/easierstarter` opens the player picker if eligible.
* `/easierstarter preview` requires operator level 2. It validates the edited candidate and opens a clearly marked preview. It does not activate the candidate, mark the player prompted, select a starter, write a grant receipt, or add a Pokémon.
* `/easierstarter reload` requires operator level 2. It validates species/forms and structure before atomically saving a last-known-good copy and activating the new revision. Open screens receive a refreshed session and require a new inspection and confirmation.

Invalid JSON, duplicate IDs, unknown species/forms, unsupported property tokens, or a 21st entry reject the whole candidate. Failed reloads retain the active roster. On startup, invalid edits fall back to a valid `last-known-good.json` while leaving the edited file intact. With no valid fallback, starter selection stays closed and administrators receive a validation error. No player reset command is included.

The addon owns the roster and requires `useConfigStarters: true`. It does not merge datapack starter categories into the preserved preset. Other gameplay or species datapacks remain available through Cobblemon's registries.

## Picking a starter

The scrolling grid uses the same fractional coordinates for drawing, clipping and clicks. It adapts to window size and GUI scale. Mouse wheel, scrollbar, keyboard navigation and an explicit confirmation panel are supported. Only the currently inspected Pokémon has a model widget. Entries outside the viewport cannot be clicked.

Named choices are inspected through the server. It keeps one temporary, unowned candidate for the current selection and confirms that same species/form. Normal shiny, tera and size rolls occur only on confirmation. Random remains a surprise and draws uniformly from the complete current roster when confirmed, matching Cobblemon's original behavior.

The server checks the connection's nonce, current roster revision, region/entry ID, current eligibility and a durable per-world receipt before adding a Pokémon. Old scroll indices and legacy Cobblemon selection packets cannot grant through the installed starter handler. Existing `starterSelected`, `starterUUID`, locks and party/PC contents are respected. Preview sessions cannot grant, including forged confirmation requests.

Receipts live under the world's `data/easierstarter/claims/`. A pending or uncertain receipt prevents automatic retry after reconnect; an administrator must inspect the receipt and the actual party/PC before manual recovery. Do not delete these files to reset a player. The addon does not claim an atomic transaction spanning Cobblemon's asynchronous disk stores and an abrupt host power loss; it fails closed to prevent duplicate delivery.

## Verification

All compilation and test execution is restricted to the standard free `ubuntu-24.04` GitHub-hosted runner in `.github/workflows/hosted-test.yml`. No local build is part of this work. A successful server exit alone is insufficient: the workflow requires the completed runtime evidence file and its assertions.

Focused JUnit tests cover the exact source mapping, 15/16/20 entries and 21 rejection, multiple logical GUI sizes, clipping/hitboxes, last-row focus, immutable revisions, reload/fallback, nonce/preview/expiry protection, concurrent reservation, and reconnect persistence. CI GameTests exercise actual Minecraft/Cobblemon data and server logic using simulated connected players. This distinction is deliberate: those connections are not manual full-modpack gameplay.

The successful workflow's test artifact contains the exact JAR and `verification.json` with its SHA-256, byte size, source commit and run ID. CI-only classes are excluded from the distributable. Cobblemon and its assets are dependencies and are not redistributed inside this addon.
