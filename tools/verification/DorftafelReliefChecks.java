package de.villagerplus.client;

import de.villagerplus.block.DorftafelNameBlockEntity;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;

/** Standalone geometry parity check; no game, display, or graphics context is needed. */
public final class DorftafelReliefChecks {
	private static final int W = DorftafelNameBlockEntity.MAP_W, H = DorftafelNameBlockEntity.MAP_H;
	private static final float PX = 1.0F / 16.0F;
	private static final float BASE_Z = 8.0F * PX - 0.003F;
	private static final float STEP = 0.8F * PX;
	// terrain code -> RGB: meadow, forest, path, water, field, building, sand, stone, snow, clay, plaza, unknown
	private static final int[] COLORS = {0x7FA650, 0x3F7A3A, 0xB89A64, 0x4F86B8, 0xC9B450, 0xA2452F, 0xE2D08A, 0x8D8D8D, 0xF2F5F7, 0xB86F50, 0xD6C79A, 0xE0C995};

	private DorftafelReliefChecks() { }

	public static void main(String[] args) throws ReflectiveOperationException {
		int[] flat = new int[W * H];
		int[] changed = flat.clone();
		changed[2 * W + 2] = 4 | (5 << 4) | (1 << 8);
		var flatMesh = compare(flat);
		var newMesh = compare(changed);
		check(flatMesh != newMesh && !flatMesh.equals(newMesh), "one updated sample invalidates exact old geometry");
		check(flatMesh.size() == (W - 2) * (H - 2), "630 flat quads");
		check(newMesh.size() == flatMesh.size() + 4, "raised bell emits four ordered sides");
		for (int i = 0; i < 10_000; i++) {
			check(DorftafelRelief.mesh(flat) == flatMesh && DorftafelRelief.mesh(changed) == newMesh,
				"alternating live boards retain their separate cold meshes");
		}
		check(flatMesh.equals(legacy(flat)), "a captured old mesh stays immutable after frame swaps");
		int[] equalPublication = changed.clone();
		check(compare(equalPublication) != newMesh, "same contents in a new publication get their own weak key");
		check(DorftafelRelief.mesh(new int[W * H - 1]).isEmpty(), "wrong data size submits no mesh");
		Random random = new Random(184016);
		List<int[]> retained = new ArrayList<>();
		for (int i = 0; i < 40; i++) {
			int[] relief = new int[W * H];
			for (int j = 0; j < relief.length; j++) relief[j] = random.nextInt(16)
				| (random.nextInt(8) << 4) | (random.nextInt(32) << 8);
			retained.add(relief);
			compare(relief);
		}
		// All sources remain strongly live: maintenance cannot rely on garbage collection to stay bounded.
		var cacheField = DorftafelRelief.class.getDeclaredField("MESHES");
		cacheField.setAccessible(true);
		var cache = (java.util.Map<?, ?>) cacheField.get(null);
		check(cache.size() <= 16, "40 live inputs cannot exceed the 16-entry cap");
		int[] evicted = retained.stream().filter(input -> !cache.containsKey(input)).findFirst().orElseThrow();
		compare(evicted);
		System.out.println("PASS: ordered relief quads, one-pixel invalidation, 20,000 alternating identity hits, 40 mixed fixtures.");
	}

	private static List<DorftafelRelief.Quad> compare(int[] relief) {
		var baked = DorftafelRelief.mesh(relief);
		check(baked.equals(legacy(relief)), "ordered position, color and normal tuple parity");
		return baked;
	}

	private static void check(boolean ok, String label) {
		if (!ok) throw new AssertionError(label);
	}

	private static List<DorftafelRelief.Quad> legacy(int[] relief) {
		List<DorftafelRelief.Quad> out = new ArrayList<>();
		for (int j = 1; j < H - 1; j++) {
			for (int i = 1; i < W - 1; i++) column(out, relief, i, j);
		}
		return out;
	}

	// Independent reference: old render-time quad emission, captured as an ordered tuple stream.
	private static int level(int[] relief, int i, int j) {
		return (relief[j * W + i] >> 4) & 7;
	}

	private static void column(List<DorftafelRelief.Quad> quads, int[] relief, int i, int j) {
		int sample = relief[j * W + i];
		int terrain = Math.min(COLORS.length - 1, sample & 15);
		int mark = (sample >> 8) & 31;
		int h = level(relief, i, j);
		// model space: the viewer's left is +x; sample i = 0 is the leftmost pixel
		float x1 = (16 - i) * PX, x0 = x1 - PX;
		float y1 = (10 - j) * PX, y0 = y1 - PX;
		float z = BASE_Z - h * STEP;
		int top = shade(COLORS[terrain], 0.78F + 0.07F * h);
		if (mark == 1 || mark == 3) {
			top = 0xD84030; // bell and board stand out
			z -= STEP;
		} else if (mark == 9) {
			top = 0xFFF2C0; // villagers
		}
		quad(quads, x0, y0, z, x1, y0, z, x1, y1, z, x0, y1, z, top, 0.0F, 0.0F, -1.0F);
		int side = shade(COLORS[terrain], 0.55F);
		int hl = level(relief, i + 1, j); // neighbour at -x side (right of the viewer)
		int hr = level(relief, i - 1, j);
		int hu = level(relief, i, j - 1);
		int hd = level(relief, i, j + 1);
		float zb = BASE_Z;
		if (hl < h) quad(quads, x0, y0, z, x0, y1, z, x0, y1, zb - hl * STEP, x0, y0, zb - hl * STEP, side, -1.0F, 0.0F, 0.0F);
		if (hr < h) quad(quads, x1, y0, z, x1, y1, z, x1, y1, zb - hr * STEP, x1, y0, zb - hr * STEP, side, 1.0F, 0.0F, 0.0F);
		if (hu < h) quad(quads, x0, y1, z, x1, y1, z, x1, y1, zb - hu * STEP, x0, y1, zb - hu * STEP, side, 0.0F, 1.0F, 0.0F);
		if (hd < h) quad(quads, x0, y0, z, x1, y0, z, x1, y0, zb - hd * STEP, x0, y0, zb - hd * STEP, side, 0.0F, -1.0F, 0.0F);
	}

	private static int shade(int rgb, float f) {
		int r = Math.min(255, (int) (((rgb >> 16) & 255) * f));
		int g = Math.min(255, (int) (((rgb >> 8) & 255) * f));
		int b = Math.min(255, (int) ((rgb & 255) * f));
		return (r << 16) | (g << 8) | b;
	}


	private static void quad(List<DorftafelRelief.Quad> quads, float ax, float ay, float az, float bx, float by, float bz,
			float cx, float cy, float cz, float dx, float dy, float dz, int rgb, float nx, float ny, float nz) {
		quads.add(new DorftafelRelief.Quad(ax, ay, az, bx, by, bz, cx, cy, cz, dx, dy, dz, 0xFF000000 | rgb, nx, ny, nz));
	}
}
