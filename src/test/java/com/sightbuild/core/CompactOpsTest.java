package com.sightbuild.core;

import org.junit.jupiter.api.Test;

import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class CompactOpsTest {
	private static Map<BuildPlan.RelPos, String> blocks(String json) {
		return BuildPlan.fromJson(json).compile(4096, 12).blocks();
	}

	@Test
	void arrayOpsCompileExactlyLikeNamedOps() {
		String named = """
				{"palette":{"S":"minecraft:stone_bricks","R":"minecraft:spruce_stairs"},"ops":[
				{"type":"box","block":"S","x1":-2,"y1":0,"z1":-2,"x2":2,"y2":0,"z2":2},
				{"type":"walls","block":"oak_planks","x1":-2,"y1":1,"z1":-2,"x2":2,"y2":3,"z2":2},
				{"type":"cylinder","block":"S","x":5,"y":0,"z":5,"radius":2,"height":4,"hollow":true},
				{"type":"gable_roof","x1":-3,"z1":-3,"x2":3,"z2":3,"y":4,"axis":"x","stairBlock":"R","trimStairBlock":"minecraft:dark_oak_stairs","gableBlock":"oak_planks"},
				{"type":"lean_to_roof","x1":3,"z1":-2,"x2":5,"z2":2,"y":3,"facing":"east","stairBlock":"R","eaveTrim":false},
				{"type":"set","block":"air","x":0,"y":1,"z":2}]}""";
		String compact = """
				{"palette":{"S":"stone_bricks","R":"spruce_stairs"},"ops":[
				["box","S",-2,0,-2,2,0,2],
				["walls","oak_planks",-2,1,-2,2,3,2],
				["cylinder","S",5,0,5,2,4,true],
				["gable_roof","R",-3,-3,3,3,4,"x",{"trim":"dark_oak_stairs","gable":"oak_planks"}],
				["lean_to_roof","R",3,-2,5,2,3,"east",{"eaveTrim":false}],
				["set","air",0,1,2]]}""";
		assertEquals(blocks(named), blocks(compact));
		assertFalse(blocks(compact).isEmpty());
	}

	@Test
	void malformedOpsAreDroppedAndTheRestOfThePlanSurvives() {
		BuildPlan plan = BuildPlan.fromJson("""
				{"ops":[["box"],["tower","stone",0,0,0],[1,2,3],"set",["set","stone",0,0,0],]}""");
		assertEquals(1, plan.ops.size());
		assertEquals(Map.of(new BuildPlan.RelPos(0, 0, 0), "minecraft:stone"), plan.compile(16, 10).blocks());
	}

	@Test
	void everyPrimitiveArgumentNamesABuildOpField() throws NoSuchFieldException {
		for (Primitive p : Primitive.values()) {
			for (String arg : p.args) BuildPlan.BuildOp.class.getField(arg);
		}
	}

	@Test
	void liveProgressCountsOpsInBothForms() {
		assertEquals(3, ProviderSupport.countOps("""
				{"ops":[["box","S",0,0,0,1,1,1],[ "set","S",0,0,0],{"type":"line","block":"S"},["air"]"""));
		ProviderSupport.PlanText text = new ProviderSupport.PlanText();
		text.append("{\"name\":\"Tower\",\"ops\":[[\"bo", ProviderSupport.SILENT);
		text.append("x\",\"S\",0,0,0,1,1,1],[\"set\"", ProviderSupport.SILENT);
		assertEquals("Tower", text.name());
		assertEquals(2, text.ops());
	}

	@Test
	void survivalPromptOffersOnlyFullBlockPrimitives() {
		String survival = Primitive.table(true);
		assertTrue(survival.contains("[\"walls\",BLOCK,x1,y1,z1,x2,y2,z2]"));
		assertFalse(survival.contains("gable_roof"));
		assertFalse(survival.contains("cylinder"));
		assertFalse(Primitive.table(false).contains("hollow_box"));
	}
}
