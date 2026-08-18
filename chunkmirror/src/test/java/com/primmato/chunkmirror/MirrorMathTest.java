package com.primmato.chunkmirror;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.HashSet;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * Unit tests for the pure coordinate math. These run with plain JUnit --
 * no Minecraft classes, no game environment: {@code ./gradlew test}.
 */
class MirrorMathTest {

	@Test
	@DisplayName("localX/localZ equal Math.floorMod(coord, 16) for all coords, including negatives")
	void localCoordsMatchFloorMod() {
		for (int w = -5000; w <= 5000; w++) {
			assertEquals(Math.floorMod(w, 16), MirrorMath.localX(w), "localX mismatch at " + w);
			assertEquals(Math.floorMod(w, 16), MirrorMath.localZ(w), "localZ mismatch at " + w);
		}
		assertEquals(15, MirrorMath.localX(-1), "world x=-1 must be local column 15 of chunk -1");
	}

	@Test
	@DisplayName("Spec example: Overworld chunk (0,0) local (5,64,5) mirrors to Nether chunk (3,-2) at world (53,64,-27)")
	void specWorkedExample() {
		// Source: block placed at world (5, 64, 5) in the Overworld.
		int sourceX = 5;
		int sourceY = 64;
		int sourceZ = 5;

		// Its chunk is (0, 0) and its chunk-local position is (5, 64, 5).
		assertEquals(0, Math.floorDiv(sourceX, 16));
		assertEquals(0, Math.floorDiv(sourceZ, 16));
		assertEquals(5, MirrorMath.localX(sourceX));
		assertEquals(5, MirrorMath.localZ(sourceZ));

		// Mirroring into Nether chunk (3, -2) at the same local (5, 64, 5)
		// must land at absolute world position (53, 64, -27).
		assertEquals(53, MirrorMath.worldX(3, 5));
		assertEquals(-27, MirrorMath.worldZ(-2, 5));

		// And that target position converts back to the same local coords.
		assertEquals(5, MirrorMath.localX(53));
		assertEquals(5, MirrorMath.localZ(-27));
		assertEquals(3, Math.floorDiv(53, 16));
		assertEquals(-2, Math.floorDiv(-27, 16));
	}

	@Test
	@DisplayName("world <-> local round-trip holds for negative and positive chunks")
	void worldLocalRoundTrip() {
		for (int chunk = -64; chunk <= 64; chunk++) {
			for (int local = 0; local < 16; local++) {
				int worldX = MirrorMath.worldX(chunk, local);
				int worldZ = MirrorMath.worldZ(chunk, local);
				assertEquals(local, MirrorMath.localX(worldX));
				assertEquals(local, MirrorMath.localZ(worldZ));
				assertEquals(chunk, Math.floorDiv(worldX, 16));
				assertEquals(chunk, Math.floorDiv(worldZ, 16));
			}
		}
	}

	@Test
	@DisplayName("packLocal/unpack round-trip preserves negative Y (deep Overworld) and extremes")
	void packUnpackRoundTrip() {
		int[] ys = {-2032, -64, -1, 0, 64, 255, 319, 2031};
		for (int y : ys) {
			for (int lx = 0; lx < 16; lx++) {
				for (int lz = 0; lz < 16; lz++) {
					long packed = MirrorMath.packLocal(lx, y, lz);
					assertEquals(y, MirrorMath.unpackY(packed), "y");
					assertEquals(lx, MirrorMath.unpackLocalX(packed), "localX");
					assertEquals(lz, MirrorMath.unpackLocalZ(packed), "localZ");
				}
			}
		}
	}

	@Test
	@DisplayName("packed keys are unique across distinct local positions")
	void packedKeysAreUnique() {
		Set<Long> seen = new HashSet<>();
		int[] ys = {-64, 0, 64, 319};
		for (int y : ys) {
			for (int lx = 0; lx < 16; lx++) {
				for (int lz = 0; lz < 16; lz++) {
					seen.add(MirrorMath.packLocal(lx, y, lz));
				}
			}
		}
		assertEquals(ys.length * 16 * 16, seen.size(), "every distinct local position must map to a distinct key");
	}
}
