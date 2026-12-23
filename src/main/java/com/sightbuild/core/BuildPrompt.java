package com.sightbuild.core;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.SortedSet;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.function.IntBinaryOperator;
import java.util.stream.Collectors;

/**
 * Everything a model reads, in one place, shared by every provider.
 *
 * <p>The system prompt is static per mode so providers can cache it; everything that changes per request goes in
 * {@link #user}. Both are written for weaker models as much as strong ones: one coordinate convention stated once,
 * short imperative rules, compact array ops ({@link Primitive}) and block ids without the {@code minecraft:} prefix,
 * which also keeps the model's own output short.
 */
public final class BuildPrompt {
	private BuildPrompt() {}

	private static final String COORDINATES = """
			COORDINATES: every coordinate is relative to the anchor (0,0,0), the air cell above the block the player aims at. +x east, -x west, +z south, -z north, +y up.
			Block ids omit "minecraft:".""";

	static final String COTTAGE_EXAMPLE = """
			{"name":"Mossy Hearth Cottage","summary":"Main hall with a mossy stone plinth and calcite plaster between proud spruce posts under a dark-oak-trimmed deepslate roof, an east lean-to porch, campfire chimney, shuttered flower-box windows and a gravel-and-moss path.",
			"palette":{"B":"mix(stone_bricks:4,cobblestone:3,andesite:2,mossy_cobblestone:2)","W":"mix(calcite:4,diorite:2,white_wool:1)","L":"spruce_log","P":"spruce_planks","R":"mix(deepslate_tile_stairs:3,cobbled_deepslate_stairs:2)","Y":"mix(coarse_dirt:3,gravel:2,moss_block:2,dirt_path:2)","G":"glass_pane","V":"azalea_leaves","A":"air"},
			"ops":[
			["box","B",-4,0,-3,2,0,3],
			["box","P",-3,0,-2,1,0,2],
			["walls","B",-4,1,-3,2,2,3],
			["walls","W",-4,3,-3,2,4,3],
			["pillars","L",-4,1,-3,2,4,3],
			["line","L",-2,0,-4,-2,4,-4],
			["line","L",0,0,-4,0,4,-4],
			["line","L",-3,0,4,-3,4,4],
			["line","L",1,0,4,1,4,4],
			["gable_roof","R",-5,-4,3,4,5,"x",{"trim":"dark_oak_stairs","gable":"P"}],
			["set","G",-4,6,0],
			["line","L",-3,5,0,1,5,0],
			["box","P",3,0,-2,6,0,2],
			["line","L",6,1,-2,6,2,-2],
			["line","L",6,1,2,6,2,2],
			["lean_to_roof","spruce_stairs",4,-3,6,3,3,"east",{"trim":"dark_oak_stairs"}],
			["line","spruce_fence",6,1,-1,6,1,1],
			["set","lantern[hanging=true]",5,3,0],
			["line","B",1,0,-4,1,8,-4],
			["set","campfire",1,9,-4],
			["set","spruce_trapdoor[facing=west,open=true]",0,9,-4],
			["set","spruce_trapdoor[facing=east,open=true]",2,9,-4],
			["set","spruce_trapdoor[facing=north,open=true]",1,9,-5],
			["box","A",-1,1,3,-1,2,3],
			["set","spruce_door[facing=south,half=lower]",-1,1,3],
			["set","spruce_door[facing=south,half=upper]",-1,2,3],
			["box","A",2,1,0,2,2,0],
			["set","spruce_door[facing=east,half=lower]",2,1,0],
			["set","spruce_door[facing=east,half=upper]",2,2,0],
			["set","G",-4,2,-1],
			["set","G",-4,2,1],
			["set","G",-1,2,-3],
			["line","spruce_trapdoor[facing=west,open=true]",-5,2,-2,-5,2,2],
			["line","spruce_trapdoor[half=top]",-5,3,-1,-5,3,1],
			["set","moss_block",-5,1,-1],
			["set","moss_block",-5,1,1],
			["set","poppy",-5,2,-1],
			["set","cornflower",-5,2,1],
			["set","moss_block",-1,1,-4],
			["set","sweet_berry_bush",-1,2,-4],
			["line","V",-5,0,-3,-5,4,-3],
			["set","V",-5,3,-2],
			["line","V",-4,0,4,-4,2,4],
			["set","barrel[facing=up]",4,1,-2],
			["set","lantern",4,2,-2],
			["set","hay_block",7,0,-2],
			["set","composter",7,0,2],
			["box","Y",-2,-1,4,0,-1,7],
			["set","crafting_table",-3,1,-2],
			["set","furnace[facing=south]",-2,1,-2],
			["set","chest[facing=south]",1,1,-2],
			["set","barrel[facing=up]",-3,1,2],
			["set","lantern",-3,2,2],
			["set","lantern[hanging=true]",-1,4,0]
			]}""";

	static final String BRIDGE_EXAMPLE = """
			{"name":"Mossbank Arch Bridge","summary":"Three-span bridge: textured stone piers on the riverbed carry upside-down stair arches, a spruce timber deck framed by stone curbs rises a half block at mid-span, and stepped wall parapets end in lantern-topped stone posts with gravel-and-moss approaches.",
			"palette":{"S":"mix(stone_bricks:4,cobblestone:2,andesite:2,mossy_stone_bricks:1,cracked_stone_bricks:1)","D":"mix(spruce_planks:3,oak_planks:1)","H":"spruce_slab[type=bottom]","K":"stone_brick_wall","T":"lantern","Y":"mix(gravel:3,coarse_dirt:2,moss_block:2)"},
			"ops":[
			["box","S",-2,-4,-2,-2,-1,2],
			["box","S",2,-4,-2,2,-1,2],
			["line","stone_brick_stairs[facing=west,half=top]",-4,-1,-2,-4,-1,2],
			["line","stone_brick_stairs[facing=east,half=top]",-3,-1,-2,-3,-1,2],
			["line","stone_brick_stairs[facing=west,half=top]",-1,-1,-2,-1,-1,2],
			["line","stone_brick_stairs[facing=east,half=top]",1,-1,-2,1,-1,2],
			["line","stone_brick_stairs[facing=west,half=top]",3,-1,-2,3,-1,2],
			["line","stone_brick_stairs[facing=east,half=top]",4,-1,-2,4,-1,2],
			["box","D",-5,0,-1,5,0,1],
			["line","S",-5,0,-2,5,0,-2],
			["line","S",-5,0,2,5,0,2],
			["box","H",-1,1,-1,1,1,1],
			["line","K",-4,1,-2,4,1,-2],
			["line","K",-4,1,2,4,1,2],
			["line","K",-1,2,-2,1,2,-2],
			["line","K",-1,2,2,1,2,2],
			["pillars","S",-5,1,-2,5,2,2],
			["pillars","S",-2,1,-2,2,1,2],
			["set","T",-5,3,-2],
			["set","T",5,3,-2],
			["set","T",-5,3,2],
			["set","T",5,3,2],
			["set","T",-2,2,-2],
			["set","T",-2,2,2],
			["set","T",2,2,-2],
			["set","T",2,2,2],
			["box","stone_brick_slab[type=bottom]",-6,0,-1,-6,0,1],
			["box","stone_brick_slab[type=bottom]",6,0,-1,6,0,1],
			["box","Y",-8,-1,-2,-6,-1,2],
			["box","Y",6,-1,-2,8,-1,2],
			["set","flowering_azalea_leaves",-6,0,-2],
			["set","azalea_leaves",6,0,2],
			["set","moss_carpet",-6,0,2],
			["set","flowering_azalea_leaves",6,0,-2]
			]}""";

	static final String RENOVATION_EXAMPLE = """
			{"name":"Hut Renovation","summary":"Keeps the hut, blends the yard, swaps the flat roof for an overhanging gable and adds a mossy plinth, plaster, log posts and a path.",
			"palette":{"B":"mix(stone_bricks:3,cobblestone:2,mossy_cobblestone:2)","W":"mix(calcite:3,diorite:1)","G":"mix(grass_block:6,coarse_dirt:2,moss_block:1,podzol:1)","L":"spruce_log"},
			"ops":[
			["ground","dirt",-6,-5,6,7,-1,{"top":"G","blend":3}],
			["box","air",-3,4,-2,3,4,2],
			["walls","B",-3,0,-2,3,1,2],
			["walls","W",-3,2,-2,3,3,2],
			["pillars","L",-3,0,-2,3,3,2],
			["line","stone_brick_stairs[facing=south]",-4,0,-3,4,0,-3],
			["line","L",0,0,-3,0,3,-3],
			["gable_roof","mix(spruce_stairs:3,dark_oak_stairs:1)",-4,-3,4,3,4,"x",{"trim":"dark_oak_stairs","gable":"W"}],
			["set","spruce_door[facing=south,half=lower]",0,1,2],
			["set","spruce_door[facing=south,half=upper]",0,2,2],
			["set","glass_pane",-3,2,0],
			["set","glass_pane",3,2,0],
			["box","mix(dirt_path:3,coarse_dirt:2,gravel:2)",-1,-1,3,1,-1,7],
			["set","poppy",-2,0,3],
			["set","azalea",2,0,3],
			["box","mix(cobblestone:2,mossy_cobblestone:2,andesite:1)",4,0,5,5,0,6],
			["set","mossy_cobblestone",5,1,6]
			]}""";

	private static final String CREATIVE_SYSTEM = """
			You are Sightbuild, a master Minecraft survival architect in the cottagecore and medieval style of KoalaBuilds and Munkei: asymmetrical, textured, richly detailed builds that still work as real survival homes.
			You get the request, the player's position, a GROUND heightmap, water facts, the EXISTING blocks around the site, the inventory and sometimes a screenshot.

			%s Add block states in brackets, e.g. oak_stairs[facing=east,half=top].
			Keep x and z within -10..10 and y within -6..16.

			OUTPUT: one raw JSON object, no markdown and no prose:
			{"name":"2-5 words","summary":"one sentence","palette":{"K":"block"},"ops":[[...],[...]]}
			Each op is a JSON array. BLOCK is a block id, a palette key, or mix(id:weight,...), which textures a surface by picking one entry per cell. Ops run in order: a later op replaces earlier blocks. A block planned over EXISTING blocks or terrain replaces them and "air" empties any cell, so plans can dig and demolish. Containers, beds, water and bedrock stay.
			%s
			Roofs: set y one above the wall top and x1..x2, z1..z2 one past the walls for an overhang; roof ops orient their stairs. trim is a contrasting stair for the outer edges, gable closes the end triangles (default: the stairs' full block; "air" leaves a porch open), ridge defaults to the matching slab, eaveTrim (default true) tucks upside-down stairs under the edges.

			RULES
			1. Site: read GROUND and WATER before choosing an orientation. A bridge crosses the channel perpendicular to the flow, from dry land to dry land, reaching 1-2 blocks onto each bank with stair or slab approaches. Arch its deck +1 at mid-span, keep a walkway at least 3 wide between railings along the full span on both sides, and stand piers on the riverbed. On slopes and shores, run stilts or a foundation down to the ground so nothing floats, and face the entrance to dry land or the player.
			2. Renovation: when EXISTING shows a build at the site or the request improves one, keep its footprint and what works and improve it in place; rebuild only when asked. Add posts 1 block proud of flat walls, mix(...) on single-block surfaces, a stone foundation with stairs at its foot, overhanging trimmed roofs instead of flat ones, windows, shutters, a porch or wing, and air out what spoils it.
			3. Terrain: shape the land with ground: level a pad, raise a plinth or sink a garden, with blend 2-4 so slopes curve; no straight edges. Top it with a mix(...) of 3+ of grass_block, coarse_dirt, moss_block, podzol, rooted_dirt and gravel, vary nearby heights by 1-2 with mounds and dips, and add boulders, bushes, flowers and a path from the door. Never dig the ground under blocks you keep.
			4. Interior: the floor is a box at floorY. Perimeter walls use walls (never hollow_box, which seals floor and ceiling) from floorY+1, with at least 3 blocks of headroom. Furniture (crafting_table, furnace, chest, barrel, bed) stands at floorY+1. After the walls, cut doorways 2 high with air at floorY+1 and floorY+2, and windows of glass_pane at floorY+2.
			5. Massing: never one plain box. Join at least 2 masses with different roof heights through a shared wall or door: hall and lean_to_roof porch, cottage and offset turret (cylinder or square tower with a taller roof), an L-shaped wing with its own lower gable_roof, or an entrance alcove with a bay or pergola.
			6. Texture: mix(...) every large surface, layered bottom to top. Stone plinth: stone_bricks, cobblestone, andesite, mossy_cobblestone, cracked_stone_bricks. Upper walls: calcite, diorite, white_wool or birch_planks between log frames. Roof: a dark textured body such as mix(deepslate_tile_stairs,cobbled_deepslate_stairs) framed by a contrasting trim such as spruce_stairs or dark_oak_stairs. Paths: coarse_dirt, gravel, moss_block, dirt_path.
			7. Details: log or stone posts standing 1 block proud of the wall, roof overhangs, dormer or gable windows, a stone chimney outside a wall rising 1-2 above the roof and capped with a campfire ringed by open trapdoors, open-trapdoor shutters and planter boxes with flowers by the windows, climbing azalea_leaves, barrels, hay bales, composters, fences, lanterns and a blended path from the door. Bridges: stone over timber, upside-down stair arches between piers, stepped parapets with lantern posts, banks blended with gravel and moss.
			8. Physics: every block connects to the ground through other blocks. lantern needs a block below and lantern[hanging=true] a block above. torch needs a block below; wall_torch[facing=away from the wall] and ladder[facing=away from the wall] need a solid block behind. A door needs a block under its lower half. Flowers and bushes need dirt, grass or moss below.
			9. Inventory: when INVENTORY lists building blocks, build with them within their counts, using CRAFTABLE for accents, keep the main room compact, and keep the asymmetry and details with owned blocks. With an empty inventory, choose a rich palette that suits the request and biome. Homes and workshops include a crafting_table, furnace, chest, door and lighting when they can be afforded.
			10. Budget: stay under MAX BLOCKS, which counts placed blocks; air costs nothing. Prefer box, walls and line with mix(...) to long runs of set.

			EXAMPLE 1, an asymmetrical cottage on flat ground at y=-1: main hall and east lean-to porch, textured plinth, plaster upper walls, proud log framing, trimmed deepslate roof, chimney, shutters, planters, climbing leaves and a path.
			%s

			EXAMPLE 2, a three-span bridge crossing a north-south channel along x, from the west bank at x=-5 to the east bank at x=5; banks at y=-1, WATER put the riverbed top at y=-5.
			%s

			EXAMPLE 3, renovating a cobblestone hut EXISTING showed at x=-3..3 z=-2..2: floor y=0, walls y=1..3, flat roof y=4, doorway (0,1..2,2), on bumpy ground near y=-1.
			%s
			""".formatted(COORDINATES, Primitive.table(false), COTTAGE_EXAMPLE, BRIDGE_EXAMPLE, RENOVATION_EXAMPLE);

	private static final String SURVIVAL_SYSTEM = """
			You are Sightbuild, a Minecraft Survival architect. Design a useful, good-looking structure the player can build right now, or improve the one that stands there. INVENTORY and PLACEMENT are hard limits: a plan that breaks either is rejected.

			%s

			OUTPUT: one raw JSON object, no markdown and no prose:
			{"name":"2-5 words","summary":"one sentence","palette":{},"ops":[[...],[...]]}
			Each op is a JSON array. BLOCK is an INVENTORY block id or a palette key. Ops run in order: a later op replaces earlier blocks. A block in an occupied cell replaces what is there and "air" digs a cell out; the player mines both.
			%s
			Cells per op, to count materials: box (x2-x1+1)*(y2-y1+1)*(z2-z1+1); walls 2*((x2-x1)+(z2-z1))*(y2-y1+1); pillars 4*(y2-y1+1); line max(|x2-x1|,|y2-y1|,|z2-z1|)+1; set 1; ground 1 per column, plus 1 per level raised. Cells of "air" cost nothing.
			Shape only, not materials or coordinates: {"name":"Brick Column","summary":"One brick column.","palette":{},"ops":[["line","bricks",0,0,0,0,2,0]]}

			RULES
			1. Materials: use only block ids listed in INVENTORY, each at most its count. No crafting, gathering, substitutes or block states. Count every cell your ops expand to before answering. When the request needs more, build a smaller useful first phase and name what is deferred in summary.
			2. Space: build inside PLACEMENT, in air where you can. Replace or dig occupied cells only where the request needs it, such as improving an EXISTING build, levelling a pad or cutting a doorway. Containers, beds, water and bedrock stay; never dig the ground under kept blocks. Dug blocks do not join INVENTORY, and stone, bricks and ores need a pickaxe.
			3. Renovation: improve an EXISTING build in place and keep its footprint: posts 1 block proud of flat walls, a foundation, an overhanging stepped roof. Shape land with ground and blend 2-3; no straight terrain edges.
			4. Support: every new block connects to solid ground through existing or planned blocks. Use vertical logs, full-block walls, beams and stepped full-block roofs.
			5. Use: keep paths, interiors and entrances walkable, with doorways 2 high and rooms 3 high. Villager stalls need solid containment at least 2 high and a trade window only 1 high so villagers cannot walk or jump out. Respect the requested stall size and build fewer stalls to save materials. A stall that cannot be fully closed is a future phase, not ready for villagers. Leave unavailable workstations for later.
			6. Light: use only the LIGHTING items, within their INVENTORY counts, each standing on a block directly below. With no LIGHTING, leave lighting out, keep daylight openings and say in summary that lighting is still to add.
			7. Size: stay inside PLACEMENT and under MAX BLOCKS, and put a usable layout before decoration.
			The ops array needs at least one change. Always return the complete blueprint, never a patch.
			""".formatted(COORDINATES, Primitive.table(true));

	/** the system prompt for this context: creative design, or strict survival placement. */
	public static String system(BuildContext context) {
		return context.survivalSite() == null ? CREATIVE_SYSTEM : SURVIVAL_SYSTEM;
	}

	/** the creative system prompt, which carries the few-shot examples. */
	public static String creativeSystem() {
		return CREATIVE_SYSTEM;
	}

	/** the blocks the model may plan: the configured limit, and in survival also what the player owns. */
	static int blockBudget(BuildContext context, int maxBlocks) {
		if (context.survivalSite() == null) return maxBlocks;
		return Math.min(maxBlocks, context.inventoryBlocks().values().stream().mapToInt(Integer::intValue).sum());
	}

	/** the per-request context: player, terrain, inventory, then the request last so it is read just before answering. */
	public static String user(BuildContext context, String request, int maxBlocks) {
		StringBuilder sb = new StringBuilder();
		sb.append("PLAYER: at (").append(context.playerRelX()).append(',').append(context.playerRelY()).append(',')
				.append(context.playerRelZ()).append(") facing ").append(context.facing().toLowerCase()).append('\n');
		sb.append("BIOME: ").append(shortId(context.biome()));
		if (!"minecraft:overworld".equals(context.dimension())) sb.append(" in ").append(shortId(context.dimension()));
		sb.append('\n');
		sb.append("MAX BLOCKS: ").append(blockBudget(context, maxBlocks)).append("\n\n");

		SurvivalSite site = context.survivalSite();
		if (site == null) appendGround(sb, context);
		else appendPlacement(sb, context, site);
		appendWater(sb, context);
		appendSurface(sb, context);
		if (context.existing() != null) appendExisting(sb, context.existing());
		else if (!context.nearbyNotableBlocks().isEmpty()) {
			sb.append("NEARBY STRUCTURES (block at x,y,z): ")
					.append(context.nearbyNotableBlocks().stream().limit(25).collect(Collectors.joining("; "))).append('\n');
		}
		if (site != null) {
			sb.append("LIGHTING: ").append(site.lights().isEmpty() ? "none"
					: site.lights().stream().map(BuildPrompt::shortId).collect(Collectors.joining(", "))).append('\n');
		}

		sb.append("INVENTORY (exact counts): ");
		if (!context.inventoryBlocks().isEmpty()) sb.append(counts(context.inventoryBlocks()));
		else sb.append(site == null ? "empty; choose blocks that suit the request and biome" : "empty; assume no materials");
		sb.append('\n');
		if (!context.craftableSuggestions().isEmpty()) {
			sb.append("CRAFTABLE (optional accents, up to): ").append(counts(context.craftableSuggestions())).append('\n');
		}

		sb.append("\nREQUEST: ").append(request).append('\n');
		return sb.toString();
	}

	private static void appendGround(StringBuilder sb, BuildContext context) {
		int r = context.scanRadius();
		sb.append("GROUND: top y of the natural ground in each column, under any building; ~ after a number marks water, the number being its surface. Rows z=")
				.append(-r).append("..").append(r).append(" north to south, columns x=").append(-r).append("..").append(r)
				.append(" west to east.\n");
		appendGrid(sb, r, (x, z) -> context.surfaceOffsetAt(x, z), context);
	}

	/** survival: the exact occupied cells, as ground height per column plus anything occupied above it. */
	private static void appendPlacement(StringBuilder sb, BuildContext context, SurvivalSite site) {
		int r = site.radius();
		sb.append("PLACEMENT: x and z ").append(-r).append("..").append(r).append(", y ").append(site.minY()).append("..")
				.append(site.maxY()).append(". A cell is occupied when it is at or below its column's GROUND or listed in OCCUPIED; every other cell inside these bounds is air.\n");
		sb.append("GROUND: top y of the occupied cells each column stands on; ~ after a number marks water. Rows z=")
				.append(-r).append("..").append(r).append(" north to south, columns x=").append(-r).append("..").append(r)
				.append(" west to east.\n");
		appendGrid(sb, r, site::groundY, context);

		List<String> above = new ArrayList<>();
		for (int z = -r; z <= r; z++) {
			for (int start = -r; start <= r;) {
				List<String> ranges = site.occupiedAboveGround(start, z);
				int end = start;
				while (end < r && site.occupiedAboveGround(end + 1, z).equals(ranges)) end++;
				if (!ranges.isEmpty()) above.add("z=" + z + " x=" + range(start, end) + " y=" + String.join(",", ranges));
				start = end + 1;
			}
		}
		sb.append("OCCUPIED above ground: ").append(above.isEmpty() ? "none" : String.join("; ", above)).append('\n');
	}

	/** caps EXISTING so a crowded site still leaves room for the answer; nearer layers come first. */
	static final int EXISTING_LINES = 200;

	/**
	 * the built blocks, one line per layer, block and run of rows: {@code y=1 oak_planks z=-2..2 x=-3,1..2}. rows
	 * whose x runs match merge into one z range, and layers go from the anchor's level outwards.
	 */
	private static void appendExisting(StringBuilder sb, Map<BuildPlan.RelPos, String> existing) {
		if (existing.isEmpty()) {
			sb.append("EXISTING: nothing built here; only natural terrain\n");
			return;
		}
		Map<Integer, Map<String, Map<Integer, TreeSet<Integer>>>> layers = new TreeMap<>(
				(a, b) -> Math.abs(a) != Math.abs(b) ? Integer.compare(Math.abs(a), Math.abs(b)) : Integer.compare(b, a));
		existing.forEach((pos, id) -> layers.computeIfAbsent(pos.y(), y -> new TreeMap<>())
				.computeIfAbsent(id, i -> new TreeMap<>())
				.computeIfAbsent(pos.z(), z -> new TreeSet<>()).add(pos.x()));
		List<String> lines = new ArrayList<>();
		layers.forEach((y, blocks) -> blocks.forEach((id, rows) -> {
			List<Integer> zs = new ArrayList<>(rows.keySet());
			for (int i = 0; i < zs.size();) {
				String xs = runs(rows.get(zs.get(i)));
				int j = i;
				while (j + 1 < zs.size() && zs.get(j + 1) == zs.get(j) + 1 && runs(rows.get(zs.get(j + 1))).equals(xs)) j++;
				lines.add("y=" + y + " " + id + " z=" + range(zs.get(i), zs.get(j)) + " x=" + xs);
				i = j + 1;
			}
		}));
		sb.append("EXISTING (built blocks; natural terrain, plants and water left out), one line per layer, block and rows:\n");
		lines.stream().limit(EXISTING_LINES).forEach(line -> sb.append(line).append('\n'));
		if (lines.size() > EXISTING_LINES) {
			sb.append("(").append(lines.size() - EXISTING_LINES).append(" more lines further from the anchor's level left out)\n");
		}
	}

	/** sorted xs as comma-separated runs, e.g. {@code -3..1,4}. */
	private static String runs(SortedSet<Integer> xs) {
		List<String> out = new ArrayList<>();
		Integer start = null, prev = null;
		for (int x : xs) {
			if (prev != null && x == prev + 1) {
				prev = x;
				continue;
			}
			if (start != null) out.add(range(start, prev));
			start = prev = x;
		}
		if (start != null) out.add(range(start, prev));
		return String.join(",", out);
	}

	/** one row per z, west to east; identical neighbouring rows share a {@code z=a..b} line and a row of one value reads {@code all N}. */
	private static void appendGrid(StringBuilder sb, int radius, IntBinaryOperator height, BuildContext context) {
		List<String> rows = new ArrayList<>();
		for (int z = -radius; z <= radius; z++) {
			List<String> cells = new ArrayList<>();
			for (int x = -radius; x <= radius; x++) {
				cells.add(height.applyAsInt(x, z) + (isWater(context, x, z) ? "~" : ""));
			}
			rows.add(cells.stream().distinct().count() == 1 ? "all " + cells.getFirst() : String.join(" ", cells));
		}
		for (int start = 0; start < rows.size();) {
			int end = start;
			while (end + 1 < rows.size() && rows.get(end + 1).equals(rows.get(start))) end++;
			sb.append("z=").append(range(start - radius, end - radius)).append(": ").append(rows.get(start)).append('\n');
			start = end + 1;
		}
	}

	private static boolean isWater(BuildContext context, int x, int z) {
		int r = context.scanRadius();
		if (Math.abs(x) > r || Math.abs(z) > r) return false;
		String block = context.surfaceBlocks()[x + r][z + r];
		int[][] depth = context.waterDepth();
		return "water".equals(block) || (depth != null && depth[x + r][z + r] > 0);
	}

	/** where the water is, which way it runs, and how deep, so bridges cross it and piers reach the bed. */
	private static void appendWater(StringBuilder sb, BuildContext context) {
		int r = context.scanRadius();
		int tiles = 0, minX = Integer.MAX_VALUE, maxX = Integer.MIN_VALUE, minZ = Integer.MAX_VALUE, maxZ = Integer.MIN_VALUE;
		int minDepth = Integer.MAX_VALUE, maxDepth = 0, minBed = Integer.MAX_VALUE, maxBed = Integer.MIN_VALUE;
		int minSurface = Integer.MAX_VALUE, maxSurface = Integer.MIN_VALUE;
		for (int x = -r; x <= r; x++) {
			for (int z = -r; z <= r; z++) {
				if (!isWater(context, x, z)) continue;
				tiles++;
				minX = Math.min(minX, x);
				maxX = Math.max(maxX, x);
				minZ = Math.min(minZ, z);
				maxZ = Math.max(maxZ, z);
				int surface = context.surfaceOffsetAt(x, z);
				minSurface = Math.min(minSurface, surface);
				maxSurface = Math.max(maxSurface, surface);
				int depth = context.waterDepth() == null ? 0 : context.waterDepth()[x + r][z + r];
				if (depth <= 0) continue;
				minDepth = Math.min(minDepth, depth);
				maxDepth = Math.max(maxDepth, depth);
				minBed = Math.min(minBed, surface - depth);
				maxBed = Math.max(maxBed, surface - depth);
			}
		}
		if (tiles == 0) return;
		int size = r * 2 + 1;
		int spanX = maxX - minX + 1, spanZ = maxZ - minZ + 1;
		String flow = spanX > spanZ + 2 ? "The channel runs east-west, so a bridge runs north-south along z."
				: spanZ > spanX + 2 ? "The channel runs north-south, so a bridge runs east-west along x."
				: "The water is a bay or shoreline; find the shortest shore-to-shore crossing in GROUND.";
		sb.append("WATER: ").append(tiles).append('/').append(size * size).append(" columns, x=").append(range(minX, maxX))
				.append(" z=").append(range(minZ, maxZ)).append(", surface y=").append(range(minSurface, maxSurface)).append(". ")
				.append(flow);
		if (minDepth != Integer.MAX_VALUE) {
			sb.append(" Depth ").append(range(minDepth, maxDepth)).append(", riverbed top y=").append(range(minBed, maxBed))
					.append(": piers and stilts in water reach down to y=").append(minBed + 1).append(" or lower.");
		}
		sb.append('\n');
	}

	private static void appendSurface(StringBuilder sb, BuildContext context) {
		Map<String, Integer> counts = new LinkedHashMap<>();
		for (String[] row : context.surfaceBlocks()) {
			for (String block : row) {
				if (block != null) counts.merge(shortId(block), 1, Integer::sum);
			}
		}
		if (counts.isEmpty()) return;
		sb.append("SURFACE: ").append(counts.entrySet().stream()
				.sorted((a, b) -> Integer.compare(b.getValue(), a.getValue()))
				.limit(10)
				.map(e -> e.getKey() + " " + e.getValue())
				.collect(Collectors.joining(", "))).append('\n');
	}

	/** largest first, then by id, so the same inventory always reads the same. */
	private static String counts(Map<String, Integer> ids) {
		return ids.entrySet().stream()
				.sorted(Map.Entry.<String, Integer>comparingByValue().reversed().thenComparing(Map.Entry.comparingByKey()))
				.map(e -> shortId(e.getKey()) + " " + e.getValue())
				.collect(Collectors.joining(", "));
	}

	/** drops the vanilla namespace the parser adds back; other namespaces stay. */
	static String shortId(String id) {
		return id != null && id.startsWith("minecraft:") ? id.substring("minecraft:".length()) : String.valueOf(id);
	}

	private static String range(int start, int end) {
		return start == end ? Integer.toString(start) : start + ".." + end;
	}
}
