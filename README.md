# Sightbuild

A **100% client-side Minecraft 26.3 Fabric mod** that looks at where you're aiming, scans the terrain and riverbed depth around it, reads your survival inventory, and projects a custom build blueprint hologram right onto that spot using Claude, Gemini, or ChatGPT.

No server-side mod, no OP permissions, and no cheating blocks in during survival.

Check me out on X [@mylom01](https://x.com/mylom01).

| Cottage Blueprint (Headless Render) | Stone & Timber Bridge (Headless Render) |
|---|---|
| ![Cottage Render](docs/assets/example1.png) | ![Bridge Render](docs/assets/example2.png) |

---

## How It Works

1. **Aim at a spot** (a cliffside, river channel, meadow, or beach) and run `/sightbuild <prompt>` (for example, `/sightbuild tower` or `/sightbuild bridge`).
2. **Client-side context capture:**
   - Raycasts up to 48 blocks from your crosshair to pick the build anchor.
   - Scans a 15x15 2D terrain & water map, the natural ground height under any building, riverbed depth and biome, and lists every built block around the anchor so a plan can improve what is already there.
   - Direct API providers can receive a downscaled first-person screenshot (toggleable).
   - Scans your inventory for exact `{block_id: count}`. Survival auto-build plans use supported blocks already owned.
3. **Live streaming & hologram:**
   - Requests a compact architectural JSON plan through the selected provider and shows progress in the top-left HUD. Every provider reads the same prompt, and each operation is a short array such as `["box","B",-4,0,-3,2,0,3]`, which keeps plans short to write.
   - Compiles architectural primitives (`box`, `walls`, `pillars`, `gable_roof` with two-tone trim and upside-down eave stairs, `lean_to_roof`, `cylinder`, `line`, `set`, the `ground` terraform, and deterministic `mix(...)` block texturing) into world-anchored block states, including the cells to dig out.
   - Renders a color-coded ghost-block hologram in survival:
     - **Cyan:** block is in your inventory
     - **Amber:** need to gather or craft
     - **Red:** a block to dig out first, either because the plan empties that cell or because another block goes there
     - **Hidden:** already placed correctly

---

## Requirements

- **Minecraft:** `26.3`
- **Mod Loader:** Fabric Loader `>=0.20.1` + Fabric API (`26.3`)
- **Java:** `25+`
- **AI access:** Use your own signed-in [Codex CLI](https://developers.openai.com/codex) or [Claude Code CLI](https://code.claude.com/docs/en/overview), or an Anthropic or Gemini API key.

---

## Installation

1. Download the Minecraft 26.3 mod JAR from [Releases](../../releases) or build this version from source below.
2. Drop the `.jar` into your Fabric 26.3 `mods/` folder.
3. Launch Minecraft and select your subscription provider using the instructions below, or configure a direct API key.
   - Run `/sightbuild demo` to test the hologram offline first.

---

## Subscription sign-in

Each player installs this client mod on their own computer and signs into their own subscription.
Install the corresponding official CLI, then sign in using `codex login` or `claude auth login`.
The mod uses the existing local CLI session for that player. It does not require the server to
store anyone's subscription credentials.

Use `/sightbuild provider chatgpt` for the ChatGPT account signed into Codex, or
`/sightbuild provider claude` for the Claude account signed into Claude Code. Run
`/sightbuild provider` to see which is active. Aim at a spot and run `/sightbuild <prompt>`.

Use `/sightbuild model gpt-6.2-sol` with ChatGPT or `/sightbuild model haiku` with
Claude Code. Each provider remembers its own model. Run `/sightbuild model` to see
the current choice. The blueprint HUD shows the model's progress while it thinks and writes, and the HUD and
`/sightbuild status` show the generating model and provider-reported input and output tokens
for the completed request. The CLI and its sign-in are checked once per game session.

These modes use locally installed CLIs to send the prompt, terrain scan, and inventory
counts to the selected provider. They use text context without screenshots and need no
Sightbuild API key. Both CLIs are discovered automatically from the game process's PATH and
common per-user and system installation locations on Windows, macOS and Linux, including
Homebrew and npm. An old missing executable path falls back to automatic discovery.
Custom installations can optionally use `codexExecutable` or `claudeExecutable` in
`config/sightbuild.json`. On SteamOS and other Linux distributions, a native launcher
can access the installed CLI. Flatpak launchers with existing host-command permission
also detect a host installation automatically. A launcher that restricts host access
needs a CLI available inside its sandbox or a native launcher such as the Prism AppImage.

## Survival auto-build

When playing in Survival, AI requests use the exact quantities of supported building blocks
in the main inventory and hotbar. The complete scanned placement area identifies occupied
blocks at every height. A plan builds in air where it can, and replaces or digs out occupied cells
where the request needs it, such as improving an existing build or levelling a pad. The model
chooses from the available lighting items and omits lighting if none are owned. In either mode, when
the game cannot use a plan, because it cannot be parsed, conflicts with the inventory or digs a block no tool you
carry can harvest, SightBuild rescans the site and sends the reason back to the model, which corrects its own design.
It gives up after three attempts. Common full building blocks, ground blocks such as dirt and grass, standing
torches and standing lanterns are supported for automatic placement, with no assumed crafting or gathering.
Dug blocks drop as usual, but plans never count on them.

During automatic construction, the builder first mines reachable cells the plan empties or
replaces, highest first so sand and gravel do not fall into the work, using the fastest tool in your
inventory that still harvests the block and skipping tools one use from breaking. It then places
reachable blocks lowest layer first and farthest first, so a placed block never hides the support of one
behind it, with the block under the crosshair taking priority. It recalculates the order every placement.
Planned dirt that grass has since spread over counts as done.
The next suggested placement turns green and the HUD shows its direction and distance when
the player needs to move or look elsewhere.

1. Aim at a building site, empty or with a build to improve, and run `/sightbuild <prompt>`.
2. Review the hologram, then run `/sightbuild build`.
3. Keep the remaining blocks within normal placement reach and stand where their support faces
   are visible. The client selects or swaps inventory stacks using regular Minecraft interactions.
   The server controls placement and consumes the items.
4. `/sightbuild stop` pauses construction. Run `/sightbuild build` to resume. Unaffordable plans,
   blocks no carried tool can harvest, and server-denied placements stop automatically.

Mining uses the same packets as holding the attack key, and a mixin keeps vanilla from cancelling it
while the key is up. Use the mode only on a server where automated building is allowed.

## Improving existing builds and terraforming

Every request lists the built blocks around the anchor in `EXISTING`, so `/sightbuild improve my house`
or `/sightbuild add a garden and level the yard` works on what stands there instead of starting over. A plan
is the state it wants for each cell it touches:

- A block planned over an existing block or terrain replaces it.
- `air` empties a cell of whatever is there, so a plan can demolish a flat roof, widen a doorway or dig a
  sunken garden. Air costs nothing against the block limit.
- `["ground",BLOCK,x1,z1,x2,z2,y,{"top":...,"blend":N}]` terraforms: each column in the area gets its ground
  top at `y`, filled with `BLOCK` from the natural ground or dug down to it, with `top` as the surface. `blend`
  slopes N columns around the area back to the existing land, rounded at the corners and roughened by a
  deterministic jitter of under half a block, so edges never read as straight terraces.

The prompt teaches renovation in place: proud posts on flat walls, textured surfaces, a stone foundation
with stairs at its foot, overhanging trimmed roofs, mixed ground cover and varied heights, with a worked
example. Blocks holding items or data (chests, furnaces, beds, signs), unbreakable blocks and fluids are never
removed or replaced, in either mode; the chat says how many were kept. Creative instant builds dig top down
before building bottom up.

## Commands

| Command | What it does |
|---|---|
| `/sightbuild <prompt>` | Scans sight, terrain, and inventory, then generates a blueprint with the current model |
| `/sightbuild build` | Automatically places reachable blocks from inventory in Survival; instantly builds in Creative |
| `/sightbuild stop` | Pauses Survival auto-build |
| `/sightbuild status` | Shows progress, remaining materials, and subscription model token usage |
| `/sightbuild inspect` | Dry-run that prints the captured anchor, biome, and inventory blocks |
| `/sightbuild demo` | Offline slope-adapted shelter using your current inventory (no API key needed) |
| `/sightbuild clear` | Stops auto-build and clears the active hologram |
| `/sightbuild apikey <key>` | Saves your Anthropic API key to `config/sightbuild.json` |
| `/sightbuild geminikey <key>` | Saves your Gemini API key to `config/sightbuild.json` |
| `/sightbuild provider <chatgpt\|claude>` | Selects the signed-in local CLI provider |
| `/sightbuild model <name>` | Chooses a model for the selected provider by alias or full ID |
| `/sightbuild effort <level>` | Sets reasoning effort for every model: `low`, `medium` (default), `high`, `xhigh` or `max` (Gemini uses `xhigh` for `max`) |
| `/sightbuild vision <on\|off>` | Toggles screenshots for direct API providers |
| `/sightbuild maxblocks <n>` | Sets maximum block budget (16 to 4096, default 1024) |

---

## Models

The same prompt ("cozy medieval cottage with a small stone turret, cottagecore style with lots of detail"), terrain and inventory, run once on each model at `high` effort through the headless eval harness:

![Opus 5.5, Fable 5.2 and Gemini 4 Neon building the same cottage](docs/assets/model-comparison.png)

| Model | Build | Eval score | Time |
|---|---|---|---|
| Opus 5.5 (`opus`) | Thistledown Turret Cottage | 87.9 / 100 | ~3 min |
| Fable 5.2 (`fable`) | Meadowmoss Turret Cottage | 89.6 / 100 | ~7 min |
| Gemini 4 Neon (`gemini`) | Meadowspire Turret Cottage | 93.8 / 100 | ~3.5 min |

That's one build per model, so treat the scores as an example rather than a ranking. Times are wall-clock for the whole run.

### Cost per build

You pay your provider directly for every build. Each request sends a system prompt of about 4,200 tokens (900 in Survival), which the Anthropic API caches after the first build, plus 200 to 600 tokens describing the site and inventory, about 15 more for each `EXISTING` line (none on bare land, at most 200 lines), and roughly 1,100 more when the screenshot is on. Output is the plan itself plus the model's thinking, which is billed as output and can be 1 to 3 times the plan's length at `high` effort. The table below was estimated from the cottage runs above, before plans moved to the array format, which writes the same build in about 60% fewer tokens; treat it as an upper bound, not a measured bill:

| Model | Price (input / output per 1M tokens) | Plan only | Likely with thinking |
|---|---|---|---|
| Opus 5.5 | $4 / $20 | ~$0.14 | ~$0.15–0.45 |
| Fable 5.2 | $8 / $40 | ~$0.30 | ~$0.30–1.00 |
| Gemini 4 Neon | $3 / $15 | ~$0.14 | ~$0.15–0.45 |

Thinking is most of a build's time, so the default effort is `medium`. `/sightbuild effort high` thinks longer for more detailed builds, and `low` is faster still. Smaller builds cost less too.

---

## Building from Source

```bash
# Run offline unit tests and build the mod JAR
./gradlew test build
# or with system Gradle + Java 25+:
gradle test build --no-daemon
```

The built JAR is written to `build/libs/sightbuild-<version>.jar`.

Run `gradle runClientGameTest` to play the client game tests in a game window. They check that a blueprint
from one world cannot be used in another, and renovate a prepared site end to end: in Survival on a real
dedicated server, mining with the player's own tools through the network, and in Creative on an integrated
server. They also check the `EXISTING` scan and the HUD's progress count.

To run them with no window, `headless/` has an image with Xvfb and Mesa's software Vulkan renderer. Minecraft's
Linux natives are x86_64 only, so on Apple silicon the image runs under emulation:

```bash
docker build --platform linux/amd64 -t sightbuild-gametest headless
docker run --rm --platform linux/amd64 -v "$PWD":/src -v sightbuild-gradle:/gradle sightbuild-gametest
```

It copies the checkout so the host's build stays untouched, and writes the game log and the tests' screenshots
to `build/headless/`. Accepting the Minecraft EULA for the test server is set in `build.gradle`.

`gradle runRenovationEval -PevalArgs="--models chatgpt,claude-code --samples 1"` asks each model to improve a
plain cobblestone hut with a flat roof, measures whether the plan kept the hut, replaced the roof, terraformed
with blended slopes and textured the yard without touching the chest, and renders each result to
`eval-output/renovation/`. It calls the real providers, so it is never part of `gradle test`.

---

## Headless Voxel Simulator & Quality Eval Harness

The core planner (`BuildContext`, `BuildPlan`, `ClaudeBuildClient`, `GeminiBuildClient`) is 100% pure Java with zero Minecraft runtime dependency, so you can benchmark and hillclimb build quality offline without launching Minecraft:

```bash
# Fast offline unit tests, including scorer, primitive and provider tests
gradle test --no-daemon

# Run live multi-scenario eval against your configured model
gradle runEval -PevalArgs="--run-id my-run --samples 3" --no-daemon

# Compare models on the same scenarios (--model takes an alias or full id)
gradle runEval -PevalArgs="--run-id fable-high --model fable --effort high --samples 1" --no-daemon

# Re-score a saved eval run offline
gradle runEval -PevalArgs="--rescore my-run --out my-run-rescored" --no-daemon
```

The eval harness scores builds across 8 synthetic scenarios (N-S and E-W rivers, sloping beach, steep cliff, tight survival inventory, neighboring house, medieval cottage + turret, stone-timber bridge) on structural validity, grounding, bridge shore-to-shore crossing, interior walkability, survival budget compliance, and architectural craft (asymmetrical compound massing, block texturing, and micro-details), and renders isometric PNG previews to `eval-output/`.

## Prompt and plan format

Everything a model reads is built in `BuildPrompt`, so Claude, Gemini, ChatGPT and Claude Code all receive the same text. The system prompt is static for each mode, Creative or Survival, so providers can cache it. Everything that changes between requests is in the user message, with the request last:

- `GROUND` gives the natural ground height of each column, under any building or tree, with `~` marking water. Identical neighbouring rows share one `z=a..b` line.
- `EXISTING` lists the built blocks as `y=1 oak_planks z=-2..2 x=-3,1..2`: one line per layer, block and run of rows with the same x runs. Natural terrain, plants, water and buried geology are left out, and the layers nearest the anchor come first, up to 200 lines.
- In Survival, `PLACEMENT` gives the exact occupied cells: each column's ground height plus anything occupied above it.
- Block ids leave out the `minecraft:` prefix, and the parser adds it back.

`Primitive` lists every operation a model may write, with its argument order and description. The parser, the compiler and the prompt's operation table all read that list. Adding a primitive takes a new constant there and a case in `PlanCompiler.draw`, whose exhaustive switch flags the missing case. Plans in the older object form (`{"type":"box","block":...}`) still parse.

A new provider implements `BuildModelClient`. It sends `BuildPrompt.system(context)` and `BuildPrompt.user(context, prompt, maxBlocks)`, then hands the reply to `BuildPlan.fromProviderResponse`. `ProviderSupport` has the shared streaming progress, timeouts and error helpers. `PromptBudgetTest` fails when a prompt grows past its size budget, and it writes every prompt to `build/prompts/` so you can read them.

## Code layout

`src/main` is plain Java, with no Minecraft classes, so the eval harness and unit tests run it directly:

- `BuildContext` is what the scan found. `BuildPrompt` turns it into the prompt.
- `BuildModelClient` and its implementations ask one provider each. `BuildModels` picks the client for a model id.
- `BuildPlan` is the model's JSON. `PlanCompiler` expands its ops into cells, `BlockSpec` reads block states and `mix(...)` textures, and `DemoPlan` is the offline shelter.

`src/client` holds the mod, with one job per class:

- `SightbuildClient` holds the mod's state: its settings, the blueprint bound to its world, and the request in flight.
- `SightbuildCommands` is the `/sightbuild` command tree.
- `PlanRequest` takes one prompt through scan, model, load and correction. `ContextScanner` reads the world into a `BuildContext`.
- `PlanLoader` compiles a plan at the site, checks it in Survival and makes it the active `ActiveBlueprint`.
- `SurvivalBuilder` mines and places through normal player packets. `CreativeBuilder` builds everything at once.
- `BlueprintRenderer` draws the hologram and the HUD from a view it works out once a tick, rather than every frame.

---

## License

MIT. See [LICENSE](LICENSE).
