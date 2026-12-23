package com.sightbuild.core;

import java.util.ArrayList;
import java.util.List;

/** The offline demo: a small shelter from the player's first three block types, on stilts down to the scanned slope. */
public final class DemoPlan {
	private DemoPlan() {}

	public static BuildPlan hut(BuildContext ctx) {
		List<String> owned = new ArrayList<>(ctx.inventoryBlocks().keySet());
		String primary = owned.size() > 0 ? owned.get(0) : "minecraft:cobblestone";
		String secondary = owned.size() > 1 ? owned.get(1) : "minecraft:oak_planks";
		String accent = owned.size() > 2 ? owned.get(2) : "minecraft:oak_log";

		BuildPlan plan = new BuildPlan();
		plan.name = "Terrain-Adapted Shelter (Demo)";
		plan.summary = "5x5 survival shelter using " + shortName(primary) + " and " + shortName(secondary)
				+ " with foundation pillars adapted to the ground slope.";
		plan.palette.put("F", primary);
		plan.palette.put("W", secondary);
		plan.palette.put("P", accent);
		plan.palette.put("A", "minecraft:air");

		// Foundation stilts under the 4 corners down to the scanned terrain
		int[][] corners = {{-2, -2}, {2, -2}, {-2, 2}, {2, 2}};
		for (int[] c : corners) {
			int groundDy = ctx.surfaceOffsetAt(c[0], c[1]);
			if (groundDy < 0) {
				BuildPlan.BuildOp stilt = new BuildPlan.BuildOp();
				stilt.type = "line";
				stilt.block = "F";
				stilt.x1 = c[0]; stilt.y1 = groundDy; stilt.z1 = c[1];
				stilt.x2 = c[0]; stilt.y2 = 0; stilt.z2 = c[1];
				plan.ops.add(stilt);
			}
		}

		// Floor
		BuildPlan.BuildOp floor = new BuildPlan.BuildOp();
		floor.type = "box"; floor.block = "F";
		floor.x1 = -2; floor.y1 = 0; floor.z1 = -2;
		floor.x2 = 2; floor.y2 = 0; floor.z2 = 2;
		plan.ops.add(floor);

		// Hollow walls
		BuildPlan.BuildOp walls = new BuildPlan.BuildOp();
		walls.type = "hollow_box"; walls.block = "W";
		walls.x1 = -2; walls.y1 = 1; walls.z1 = -2;
		walls.x2 = 2; walls.y2 = 3; walls.z2 = 2;
		plan.ops.add(walls);

		// Corner pillars
		for (int[] c : corners) {
			BuildPlan.BuildOp pillar = new BuildPlan.BuildOp();
			pillar.type = "line"; pillar.block = "P";
			pillar.x1 = c[0]; pillar.y1 = 1; pillar.z1 = c[1];
			pillar.x2 = c[0]; pillar.y2 = 3; pillar.z2 = c[1];
			plan.ops.add(pillar);
		}

		// Roof
		BuildPlan.BuildOp roof = new BuildPlan.BuildOp();
		roof.type = "box"; roof.block = "F";
		roof.x1 = -2; roof.y1 = 4; roof.z1 = -2;
		roof.x2 = 2; roof.y2 = 4; roof.z2 = 2;
		plan.ops.add(roof);

		// Doorway facing south (+Z)
		BuildPlan.BuildOp door = new BuildPlan.BuildOp();
		door.type = "box"; door.block = "A";
		door.x1 = 0; door.y1 = 1; door.z1 = 2;
		door.x2 = 0; door.y2 = 2; door.z2 = 2;
		plan.ops.add(door);

		return plan;
	}

	private static String shortName(String id) {
		int idx = id.indexOf(':');
		return idx >= 0 ? id.substring(idx + 1) : id;
	}
}
