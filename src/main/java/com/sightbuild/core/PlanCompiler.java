package com.sightbuild.core;

import com.sightbuild.core.BlockSpec.MixEntry;
import com.sightbuild.core.BuildPlan.BuildOp;
import com.sightbuild.core.BuildPlan.CompiledPlan;
import com.sightbuild.core.BuildPlan.RelPos;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Consumer;
import java.util.function.IntBinaryOperator;

import static com.sightbuild.core.BlockSpec.baseBlockId;
import static com.sightbuild.core.BlockSpec.defaultGableBlock;
import static com.sightbuild.core.BlockSpec.formatMix;
import static com.sightbuild.core.BlockSpec.isMix;
import static com.sightbuild.core.BlockSpec.mapIds;
import static com.sightbuild.core.BlockSpec.parseMix;
import static com.sightbuild.core.BlockSpec.pick;
import static com.sightbuild.core.BlockSpec.withNamespace;
import static com.sightbuild.core.BlockSpec.withProps;

/**
 * Expands a plan's ops into the cells they set, in order, so a later op replaces an earlier one. Each cell holds a
 * block state, or null for a cell that must end up empty; only blocks count toward the limit, since emptying a
 * cell costs no material.
 */
final class PlanCompiler {
	private final Map<String, String> palette;
	private final Map<RelPos, String> cells = new LinkedHashMap<>();
	private final int maxBlocks;
	private final int maxRadius;
	private final IntBinaryOperator ground;
	private int blocks;

	private PlanCompiler(Map<String, String> palette, int maxBlocks, int maxRadius, IntBinaryOperator ground) {
		this.palette = palette;
		this.maxBlocks = maxBlocks;
		this.maxRadius = maxRadius;
		this.ground = ground;
	}

	/** @param ground the existing ground's top y in each column, which {@code ground} ops raise or dig down to */
	static CompiledPlan compile(BuildPlan plan, int maxBlocks, int maxRadius, IntBinaryOperator ground) {
		PlanCompiler compiler = new PlanCompiler(plan.palette, maxBlocks, maxRadius, ground);
		for (BuildOp op : plan.ops) compiler.draw(op);

		Map<RelPos, String> blocks = new LinkedHashMap<>();
		Set<RelPos> removals = new LinkedHashSet<>();
		Map<String, Integer> required = new LinkedHashMap<>();
		compiler.cells.forEach((pos, state) -> {
			if (state == null) {
				removals.add(pos);
				return;
			}
			blocks.put(pos, state);
			required.merge(baseBlockId(state), 1, Integer::sum);
		});
		return new CompiledPlan(plan.name, plan.summary, blocks, removals, required);
	}

	private boolean inside(int x, int y, int z) {
		return Math.abs(x) <= maxRadius && Math.abs(z) <= maxRadius && y >= -maxRadius && y <= maxRadius * 2;
	}

	private boolean hasBlock(int x, int y, int z) {
		return cells.get(new RelPos(x, y, z)) != null;
	}

	private void set(RelPos pos, String state) {
		boolean wasBlock = cells.get(pos) != null;
		if (state != null && !wasBlock && blocks >= maxBlocks) return;
		cells.put(pos, state);
		blocks += (state != null ? 1 : 0) - (wasBlock ? 1 : 0);
	}

	private void draw(BuildOp op) {
		Primitive primitive = op == null ? null : Primitive.named(op.type);
		if (primitive == null) return;
		switch (primitive) {
			case SET -> withBlock(op, state -> putBlock(op.x, op.y, op.z, state));
			case BOX -> withBlock(op, state -> fillBox(op.x1, op.y1, op.z1, op.x2, op.y2, op.z2, false, state));
			case HOLLOW_BOX -> withBlock(op, state -> fillBox(op.x1, op.y1, op.z1, op.x2, op.y2, op.z2, true, state));
			case WALLS -> withBlock(op, state -> fillWalls(op.x1, op.y1, op.z1, op.x2, op.y2, op.z2, state));
			case PILLARS -> withBlock(op, state -> fillPillars(op.x1, op.y1, op.z1, op.x2, op.y2, op.z2, state));
			case LINE -> withBlock(op, state -> drawLine(op.x1, op.y1, op.z1, op.x2, op.y2, op.z2, state));
			case CYLINDER -> withBlock(op, state -> drawCylinder(op.x, op.y, op.z, op.radius, op.height, op.hollow, state));
			case GABLE_ROOF -> drawGableRoof(op);
			case LEAN_TO_ROOF -> drawLeanToRoof(op);
			case GROUND -> drawGround(op);
		}
	}

	/** draws with the op's block, and skips the op when that names nothing usable. */
	private void withBlock(BuildOp op, Consumer<String> draw) {
		String state = resolveBlock(op.block);
		if (state != null && !state.isBlank()) draw.accept(state);
	}

	/**
	 * resolves a palette key or direct id into a block spec: either a concrete state or a normalised
	 * mix(...) spec whose entries are resolved per position by {@link BlockSpec#pick}. returns null when nothing usable is left.
	 */
	private String resolveBlock(String key) {
		if (key == null || key.isBlank()) return null;
		String mapped = palette.get(key.trim());
		String raw = (mapped != null ? mapped : key).trim();
		if (isMix(raw)) return normaliseMix(raw);
		return withNamespace(raw);
	}

	/** resolves palette keys and namespaces inside a mix; a mix with no usable entry resolves to null. */
	private String normaliseMix(String spec) {
		List<MixEntry> entries = parseMix(spec);
		List<MixEntry> resolved = new ArrayList<>();
		for (MixEntry e : entries) {
			String mapped = palette.get(e.state());
			String state = mapped != null && !isMix(mapped) ? mapped.trim() : e.state();
			resolved.add(new MixEntry(withNamespace(state), e.weight()));
		}
		return resolved.isEmpty() ? null : formatMix(resolved);
	}

	/** sets one cell to a block, or empties it when the spec picks air: earlier blocks, existing blocks and terrain alike. */
	private void putBlock(int x, int y, int z, String spec) {
		if (!inside(x, y, z)) return;
		String state = pick(spec, x, y, z);
		if (state == null || state.isBlank()) return;
		String base = baseBlockId(state);
		// placed leaves must not decay once the blueprint is built
		if (base.endsWith("_leaves") && !state.contains("persistent=")) state = withProps(state, "persistent=true");
		boolean air = base.equals("minecraft:air") || base.equals("minecraft:cave_air");
		set(new RelPos(x, y, z), air ? null : state);
	}

	/**
	 * terraforms: inside the area each column's ground top becomes {@code y}, filled with the block up from the
	 * existing ground or dug down to it, with {@code top} as the surface. {@code blend} columns around the area
	 * slope back to the existing ground, rounded at the corners and roughened by a deterministic jitter so the
	 * edge never reads as a straight terrace.
	 */
	private void drawGround(BuildOp op) {
		String fill = resolveBlock(op.block);
		if (fill == null) return;
		String top = op.top == null || op.top.isBlank() ? fill : resolveBlock(op.top);
		if (top == null) top = fill;
		int minX = Math.min(op.x1, op.x2), maxX = Math.max(op.x1, op.x2);
		int minZ = Math.min(op.z1, op.z2), maxZ = Math.max(op.z1, op.z2);
		int blend = Math.max(0, Math.min(op.blend, 8));
		for (int x = minX - blend; x <= maxX + blend; x++) {
			for (int z = minZ - blend; z <= maxZ + blend; z++) {
				int dx = Math.max(0, Math.max(minX - x, x - maxX));
				int dz = Math.max(0, Math.max(minZ - z, z - maxZ));
				int existing = ground.applyAsInt(x, z);
				int height = op.y;
				if (dx > 0 || dz > 0) {
					double distance = Math.sqrt(dx * dx + dz * dz);
					if (distance > blend) continue;
					double slope = op.y + (existing - op.y) * (distance / (blend + 1));
					height = (int) Math.round(slope + (noise(x, z) - 0.5) * 0.9);
					if (height == existing) continue;
				}
				for (int y = height + 1; y <= existing; y++) putBlock(x, y, z, "minecraft:air");
				for (int y = existing + 1; y < height; y++) putBlock(x, y, z, fill);
				putBlock(x, height, z, top);
			}
		}
	}

	private void fillBox(
			int x1, int y1, int z1, int x2, int y2, int z2,
			boolean hollow, String state
	) {
		int minX = Math.min(x1, x2), maxX = Math.max(x1, x2);
		int minY = Math.min(y1, y2), maxY = Math.max(y1, y2);
		int minZ = Math.min(z1, z2), maxZ = Math.max(z1, z2);
		for (int y = minY; y <= maxY; y++) {
			for (int x = minX; x <= maxX; x++) {
				for (int z = minZ; z <= maxZ; z++) {
					if (hollow && x > minX && x < maxX && y > minY && y < maxY && z > minZ && z < maxZ) {
						continue;
					}
					putBlock(x, y, z, state);
				}
			}
		}
	}

	private void fillWalls(
			int x1, int y1, int z1, int x2, int y2, int z2,
			String state
	) {
		int minX = Math.min(x1, x2), maxX = Math.max(x1, x2);
		int minY = Math.min(y1, y2), maxY = Math.max(y1, y2);
		int minZ = Math.min(z1, z2), maxZ = Math.max(z1, z2);
		for (int y = minY; y <= maxY; y++) {
			for (int x = minX; x <= maxX; x++) {
				for (int z = minZ; z <= maxZ; z++) {
					if (x == minX || x == maxX || z == minZ || z == maxZ) {
						putBlock(x, y, z, state);
					}
				}
			}
		}
	}

	private void fillPillars(
			int x1, int y1, int z1, int x2, int y2, int z2,
			String state
	) {
		int minY = Math.min(y1, y2), maxY = Math.max(y1, y2);
		int[][] corners = {{x1, z1}, {x2, z1}, {x1, z2}, {x2, z2}};
		for (int[] c : corners) {
			for (int y = minY; y <= maxY; y++) {
				putBlock(c[0], y, c[1], state);
			}
		}
	}

	/**
	 * overhanging pitched stair roof with ridge cap and closed gable triangles. the two outer gable edges use
	 * {@code trimStairBlock} when given, and (unless {@code eaveTrim} is false) get upside-down stairs tucked under
	 * each overhanging step so the roof reads with real depth from below. every material may be a mix(...).
	 */
	private void drawGableRoof(BuildOp op) {
		int minX = Math.min(op.x1, op.x2), maxX = Math.max(op.x1, op.x2);
		int minZ = Math.min(op.z1, op.z2), maxZ = Math.max(op.z1, op.z2);
		int baseY = op.y != 0 ? op.y : op.y1;
		boolean ridgeAlongX = "x".equalsIgnoreCase(op.axis);
		RoofMaterials m = roofMaterials(op);
		if (m == null) return;

		int span = ridgeAlongX ? maxZ - minZ : maxX - minX;
		int lenMin = ridgeAlongX ? minX : minZ, lenMax = ridgeAlongX ? maxX : maxZ;
		int sideMin = ridgeAlongX ? minZ : minX, sideMax = ridgeAlongX ? maxZ : maxX;
		// stair facing climbs toward the ridge; the low side of the minimum edge faces +axis
		String upFromMin = ridgeAlongX ? "south" : "east", upFromMax = ridgeAlongX ? "north" : "west";
		int steps = span / 2;
		for (int s = 0; s <= steps; s++) {
			int y = baseY + s;
			int low = sideMin + s, high = sideMax - s;
			for (int l = lenMin; l <= lenMax; l++) {
				boolean edge = l == lenMin || l == lenMax;
				String stairs = edge && m.trim != null ? m.trim : m.stairs;
				if (low == high) {
					String ridge = edge && m.trimRidge != null ? m.trimRidge : m.ridge;
					putRoof(ridgeAlongX, l, y, low, ridge, null);
					continue;
				}
				putRoof(ridgeAlongX, l, y, low, stairs, "facing=" + upFromMin);
				putRoof(ridgeAlongX, l, y, high, stairs, "facing=" + upFromMax);
				// upside-down eave trim under the overhanging gable-edge steps (never over existing blocks)
				if (edge && m.eaveTrim && s >= 1) {
					String under = m.trim != null ? m.trim : m.stairs;
					putRoofIfEmpty(ridgeAlongX, l, y - 1, low, under, "facing=" + upFromMax + ",half=top");
					putRoofIfEmpty(ridgeAlongX, l, y - 1, high, under, "facing=" + upFromMin + ",half=top");
				}
				// fill gable end triangles 1 block inset from the overhang, starting at the eave layer so no
				// slit is left between the wall top and the roof; never overwrite blocks already placed
				if (m.gable != null && (l == lenMin + 1 || l == lenMax - 1)) {
					for (int c = low + 1; c < high; c++) {
						putRoofIfEmpty(ridgeAlongX, l, y, c, m.gable, null);
					}
				}
			}
		}
	}

	/**
	 * single-slope stair roof for porches, mudrooms, awnings and side wings. {@code facing} names the low eave
	 * side: the roof starts at {@code y} on that edge and climbs one block per row away from it. the two side
	 * edges use {@code trimStairBlock}, get eave trim underneath, and the side triangles 1 block in from each edge
	 * are closed with {@code gableBlock} (default: the stair material; "minecraft:air" leaves them open).
	 */
	private void drawLeanToRoof(BuildOp op) {
		int minX = Math.min(op.x1, op.x2), maxX = Math.max(op.x1, op.x2);
		int minZ = Math.min(op.z1, op.z2), maxZ = Math.max(op.z1, op.z2);
		int baseY = op.y != 0 ? op.y : op.y1;
		String low = op.facing == null ? "south" : op.facing.trim().toLowerCase();
		boolean rowsAlongX = low.equals("north") || low.equals("south"); // rows run along x when the slope is n/s
		RoofMaterials m = roofMaterials(op);
		if (m == null) return;
		String up = switch (low) {
			case "north" -> "south";
			case "east" -> "west";
			case "west" -> "east";
			default -> "north";
		};
		int depth = rowsAlongX ? maxZ - minZ + 1 : maxX - minX + 1;
		int wMin = rowsAlongX ? minX : minZ, wMax = rowsAlongX ? maxX : maxZ;
		for (int r = 0; r < depth; r++) {
			int y = baseY + r;
			int row = switch (low) {
				case "north" -> minZ + r;
				case "east" -> maxX - r;
				case "west" -> minX + r;
				default -> maxZ - r;
			};
			for (int wv = wMin; wv <= wMax; wv++) {
				boolean edge = wv == wMin || wv == wMax;
				String stairs = edge && m.trim != null ? m.trim : m.stairs;
				putRoof(rowsAlongX, wv, y, row, stairs, "facing=" + up);
				if (edge && m.eaveTrim && r >= 1) {
					putRoofIfEmpty(rowsAlongX, wv, y - 1, row, m.trim != null ? m.trim : m.stairs, "facing=" + low + ",half=top");
				}
				if (m.gable != null && r >= 1 && (wv == wMin + 1 || wv == wMax - 1)) {
					for (int fy = baseY; fy < y; fy++) {
						putRoofIfEmpty(rowsAlongX, wv, fy, row, m.gable, null);
					}
				}
			}
		}
	}

	/** resolved roof materials (each may be a mix spec). */
	private record RoofMaterials(String stairs, String trim, String ridge, String trimRidge, String gable, boolean eaveTrim) {}

	private RoofMaterials roofMaterials(BuildOp op) {
		String stairs = resolveBlock(op.stairBlock != null ? op.stairBlock : op.block);
		if (stairs == null) return null;
		String trim = op.trimStairBlock != null ? resolveBlock(op.trimStairBlock) : null;
		String ridge = op.ridgeBlock != null ? resolveBlock(op.ridgeBlock) : mapIds(stairs, BlockSpec::slabFor);
		String trimRidge = trim != null && op.ridgeBlock == null ? mapIds(trim, BlockSpec::slabFor) : null;
		// gable ends are closed by default with the roof material's full block
		String gable = op.gableBlock != null ? resolveBlock(op.gableBlock) : mapIds(stairs, id -> defaultGableBlock(baseBlockId(id)));
		boolean eave = op.eaveTrim == null || op.eaveTrim;
		return new RoofMaterials(stairs, trim, ridge, trimRidge, gable, eave);
	}

	/** a deterministic value in [0, 1) for a column, so the same plan always terraforms the same way. */
	static double noise(int x, int z) {
		long h = x * 0x9E3779B97F4A7C15L ^ z * 0xC2B2AE3D27D4EB4FL;
		h = (h ^ (h >>> 30)) * 0xBF58476D1CE4E5B9L;
		h = (h ^ (h >>> 27)) * 0x94D049BB133111EBL;
		return ((h ^ (h >>> 31)) >>> 11) * 0x1.0p-53;
	}

	/** places a roof cell addressed as (along, y, across); props are merged into whatever entry the mix picks. */
	private void putRoof(boolean alongX, int along, int y, int across, String spec, String props) {
		int x = alongX ? along : across, z = alongX ? across : along;
		String state = pick(spec, x, y, z);
		if (state == null) return;
		putBlock(x, y, z, props == null ? state : withProps(state, props));
	}

	private void putRoofIfEmpty(boolean alongX, int along, int y, int across, String spec, String props) {
		int x = alongX ? along : across, z = alongX ? across : along;
		if (hasBlock(x, y, z)) return;
		putRoof(alongX, along, y, across, spec, props);
	}

	private void drawLine(
			int x1, int y1, int z1, int x2, int y2, int z2,
			String state
	) {
		int steps = Math.max(Math.abs(x2 - x1), Math.max(Math.abs(y2 - y1), Math.abs(z2 - z1)));
		if (steps == 0) {
			putBlock(x1, y1, z1, state);
			return;
		}
		for (int i = 0; i <= steps; i++) {
			double t = (double) i / steps;
			int x = (int) Math.round(x1 + (x2 - x1) * t);
			int y = (int) Math.round(y1 + (y2 - y1) * t);
			int z = (int) Math.round(z1 + (z2 - z1) * t);
			putBlock(x, y, z, state);
		}
	}

	private void drawCylinder(
			int cx, int cy, int cz, int radius, int height, boolean hollow,
			String state
	) {
		int r = Math.max(1, Math.min(radius, maxRadius));
		int h = Math.max(1, Math.min(height, maxRadius * 2));
		double rSq = (r + 0.35) * (r + 0.35);
		double innerSq = hollow ? Math.max(0, (r - 0.65) * (r - 0.65)) : -1;
		for (int dy = 0; dy < h; dy++) {
			for (int dx = -r; dx <= r; dx++) {
				for (int dz = -r; dz <= r; dz++) {
					double dSq = dx * dx + dz * dz;
					if (dSq <= rSq && dSq >= innerSq) {
						putBlock(cx + dx, cy + dy, cz + dz, state);
					}
				}
			}
		}
	}
}
