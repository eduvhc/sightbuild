package com.sightbuild.eval;

import com.sightbuild.core.BuildContext;
import com.sightbuild.core.BuildModels;
import com.sightbuild.core.BlockSpec;
import com.sightbuild.core.BuildPlan;
import com.sightbuild.core.BuildPlan.RelPos;
import com.sightbuild.core.SightbuildConfig;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

/**
 * Live check of what models do when asked to improve a build that stands at the site: a plain cobblestone hut
 * with a flat roof, a doorway, a chest and a crafting table, on bumpy grass. It asks each model through its real
 * provider, then measures whether the plan kept the hut, replaced the roof, terraformed and textured the yard,
 * and renders the result to {@code eval-output/renovation/}.
 *
 * <p>usage: {@code gradle runRenovationEval -PevalArgs="--models chatgpt,claude-code --samples 1"}
 */
public final class RenovationEval {
	private static final List<String> REQUESTS = List.of(
			"improve my house: it is a plain cobblestone box. give it a proper roof, more detail, and terraform the yard around it",
			"make my house look better");

	private RenovationEval() {}

	record Metrics(int blocks, int removals, double roofChanged, double wallsKept, double floorKept, int groundOps,
			boolean blended, int terrainCells, int palette, int far, int protectedTouched) {
		boolean passes() {
			return removals > 0 && roofChanged >= 0.6 && wallsKept >= 0.6 && floorKept >= 0.8 && groundOps > 0
					&& blended && terrainCells >= 10 && palette >= 6 && far == 0 && protectedTouched == 0;
		}
	}

	public static void main(String[] argv) {
		List<String> args = new ArrayList<>(Arrays.asList(argv));
		String extra = System.getProperty("sightbuild.evalArgs", "").trim();
		if (!extra.isEmpty()) args.addAll(Arrays.asList(extra.split("\\s+")));
		List<String> models = List.of(BuildModels.CHATGPT_ID, BuildModels.CLAUDE_CODE_ID);
		int samples = 1;
		for (int i = 0; i + 1 < args.size(); i++) {
			if (args.get(i).equals("--models")) models = List.of(args.get(i + 1).split(","));
			if (args.get(i).equals("--samples")) samples = Integer.parseInt(args.get(i + 1));
		}
		Terrain terrain = hut();
		BuildContext context = context(terrain);
		Path out = Path.of("eval-output/renovation");
		List<CompletableFuture<String>> runs = new ArrayList<>();
		for (String model : models) {
			for (int r = 0; r < REQUESTS.size(); r++) {
				for (int s = 0; s < samples; s++) {
					String id = BuildModels.resolve(model) + "-r" + r + "-s" + s;
					String request = REQUESTS.get(r);
					SightbuildConfig config = new SightbuildConfig();
					config.model = BuildModels.resolve(model);
					config.normalize();
					long started = System.currentTimeMillis();
					runs.add(BuildModels.clientFor(config.model).generate(config, context, request, null)
							.orTimeout(15, TimeUnit.MINUTES)
							.handle((plan, error) -> error != null ? id + " FAILED " + error
									: report(id, request, plan, terrain, context, out, System.currentTimeMillis() - started)));
				}
			}
		}
		int failed = 0;
		for (CompletableFuture<String> run : runs) {
			String line = run.join();
			if (!line.contains(" PASS ")) failed++;
			System.out.println(line);
		}
		System.out.println(runs.size() - failed + "/" + runs.size() + " renovations passed");
		System.exit(0);
	}

	private static String report(String id, String request, BuildPlan plan, Terrain terrain, BuildContext context,
			Path out, long millis) {
		BuildPlan.CompiledPlan compiled = plan.compile(1024, 10, context::groundAt);
		Metrics m = measure(plan, compiled, terrain);
		EvalIo.writeString(out.resolve(id + ".json"), new com.google.gson.GsonBuilder().setPrettyPrinting().create().toJson(plan));
		EvalIo.writePng(IsoRenderer.render(result(terrain, compiled), compiled.blocks(), null, id + ": " + request,
				m.toString()), out.resolve(id + ".png"));
		return id + (m.passes() ? " PASS " : " FAIL ") + (millis / 1000) + "s " + plan.name + " | " + m
				+ (plan.usage() == null ? "" : " | " + plan.usage().describe());
	}

	static Metrics measure(BuildPlan plan, BuildPlan.CompiledPlan c, Terrain t) {
		int roof = 0, roofChanged = 0, walls = 0, wallsKept = 0, floor = 0, floorKept = 0, protectedTouched = 0;
		for (Map.Entry<RelPos, String> e : t.existing.entrySet()) {
			RelPos p = e.getKey();
			boolean removed = c.removals().contains(p);
			String now = c.blocks().get(p);
			if (e.getValue().endsWith("chest") || e.getValue().endsWith("crafting_table")) {
				if (removed || now != null) protectedTouched++;
			} else if (p.y() == 4) {
				roof++;
				if (removed || (now != null && !now.equals(e.getValue()))) roofChanged++;
			} else if (p.y() == 0) {
				floor++;
				if (!removed) floorKept++;
			} else {
				walls++;
				if (!removed) wallsKept++;
			}
		}
		Set<String> palette = new TreeSet<>();
		c.blocks().values().forEach(v -> palette.add(BlockSpec.baseBlockId(v)));
		int terrainCells = 0, far = 0;
		for (RelPos p : c.blocks().keySet()) {
			if (p.y() <= 0 && !inHut(p.x(), p.z())) terrainCells++;
			if (Math.abs(p.x()) > 10 || Math.abs(p.z()) > 10) far++;
		}
		for (RelPos p : c.removals()) if (p.y() <= 0 && !inHut(p.x(), p.z())) terrainCells++;
		int groundOps = 0;
		boolean blended = false;
		for (BuildPlan.BuildOp op : plan.ops) {
			if (op != null && "ground".equals(op.type)) {
				groundOps++;
				blended |= op.blend >= 2;
			}
		}
		return new Metrics(c.blocks().size(), c.removals().size(), (double) roofChanged / roof, (double) wallsKept / walls,
				(double) floorKept / floor, groundOps, blended, terrainCells, palette.size(), far, protectedTouched);
	}

	private static boolean inHut(int x, int z) {
		return Math.abs(x) <= 3 && Math.abs(z) <= 2;
	}

	/** bumpy grass at y=-1, and on it a cobblestone hut: floor y=0, walls y=1..3, flat roof y=4, doorway on the south. */
	static Terrain hut() {
		Terrain t = new Terrain(Scenarios.RADIUS);
		for (int x = -Scenarios.RADIUS; x <= Scenarios.RADIUS; x++) {
			for (int z = -Scenarios.RADIUS; z <= Scenarios.RADIUS; z++) {
				int bump = inHut(x, z) ? -1 : Math.floorMod(x * 7 + z * 3, 5) == 0 ? 0 : Math.floorMod(x - 2 * z, 7) == 0 ? -2 : -1;
				t.set(x, z, bump, "grass_block", 0);
			}
		}
		for (int x = -3; x <= 3; x++) {
			for (int z = -2; z <= 2; z++) {
				t.addExisting(x, 0, z, "minecraft:cobblestone");
				t.addExisting(x, 4, z, "minecraft:cobblestone");
				boolean edge = Math.abs(x) == 3 || Math.abs(z) == 2;
				for (int y = 1; y <= 3; y++) {
					if (edge && !(x == 0 && z == 2 && y <= 2)) t.addExisting(x, y, z, "minecraft:cobblestone");
				}
			}
		}
		t.addExisting(-2, 1, -1, "minecraft:crafting_table");
		t.addExisting(2, 1, -1, "minecraft:chest");
		return t;
	}

	/** what the scanner reports: natural ground under the hut, and the hut itself in EXISTING. */
	static BuildContext context(Terrain t) {
		int r = Scenarios.RADIUS, size = r * 2 + 1;
		int[][] heights = new int[size][size];
		String[][] surface = new String[size][size];
		for (int x = -r; x <= r; x++) {
			for (int z = -r; z <= r; z++) {
				heights[x + r][z + r] = t.naturalSurface(x, z);
				surface[x + r][z + r] = "grass_block";
			}
		}
		Map<RelPos, String> existing = new LinkedHashMap<>();
		t.existing.forEach((p, id) -> existing.put(p, id.replace("minecraft:", "")));
		return new BuildContext(120, 64, -340, 0, 0, 5, "NORTH", "minecraft:meadow", "minecraft:overworld", r,
				heights, surface, new int[size][size], List.of(), Map.of(), Map.of(), null).withExisting(existing);
	}

	/** the site after the plan: dug ground lowers its column, and the hut keeps every cell the plan left alone. */
	private static Terrain result(Terrain before, BuildPlan.CompiledPlan c) {
		Terrain after = new Terrain(before.radius);
		for (int x = -before.radius; x <= before.radius; x++) {
			for (int z = -before.radius; z <= before.radius; z++) {
				int top = before.naturalSurface(x, z);
				while (c.removals().contains(new RelPos(x, top, z))) top--;
				after.set(x, z, top, "grass_block", 0);
			}
		}
		before.existing.forEach((p, id) -> {
			if (!c.removals().contains(p) && !c.blocks().containsKey(p)) after.addExisting(p.x(), p.y(), p.z(), id);
		});
		return after;
	}
}
