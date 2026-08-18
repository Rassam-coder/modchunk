package com.primmato.chunkmirror;

/**
 * Pure coordinate math for the chunk-mirroring logic.
 *
 * <p>This class deliberately has ZERO Minecraft imports so it can be unit-tested
 * with plain JUnit and no game environment (see {@code src/test/java}).
 *
 * <p>Definitions used throughout the mod:
 * <ul>
 *   <li><b>World position</b>: absolute block coordinates {@code (x, y, z)}.</li>
 *   <li><b>Chunk position</b>: {@code (chunkX, chunkZ) = (floor(x / 16), floor(z / 16))}.</li>
 *   <li><b>Chunk-local position</b>: {@code (localX, y, localZ)} where localX/localZ
 *       are in {@code [0, 15]} and {@code y} is the absolute world Y. Y is mirrored
 *       1:1 across dimensions (no Nether 8:1 scaling -- the chunk grid maps directly,
 *       matching the spec's example of Overworld (0,0) -> Nether (3,-2)).</li>
 * </ul>
 */
public final class MirrorMath {
	private MirrorMath() {
	}

	/**
	 * Chunk-local X for an absolute world X.
	 *
	 * <p>{@code worldX & 15} equals {@code Math.floorMod(worldX, 16)} for ALL ints,
	 * including negatives: e.g. {@code worldX = -1} yields local 15, the easternmost
	 * column of chunk -1. This is the standard trick vanilla itself uses.
	 */
	public static int localX(int worldX) {
		return worldX & 15;
	}

	/** Chunk-local Z for an absolute world Z. Same semantics as {@link #localX(int)}. */
	public static int localZ(int worldZ) {
		return worldZ & 15;
	}

	/**
	 * Absolute world X of local column {@code localX} inside chunk {@code chunkX}.
	 * {@code (chunkX << 4) + localX} is correct for negative chunk coordinates too:
	 * chunk -2, local 5 -> {@code -32 + 5 = -27}.
	 */
	public static int worldX(int chunkX, int localX) {
		return (chunkX << 4) + localX;
	}

	/** Absolute world Z of local column {@code localZ} inside chunk {@code chunkZ}. */
	public static int worldZ(int chunkZ, int localZ) {
		return (chunkZ << 4) + localZ;
	}

	/**
	 * Packs a chunk-local position into a single {@code long} map key.
	 *
	 * <p>Bit layout: {@code [ y : high 56 bits (sign-carrying) | localX : 4 bits | localZ : 4 bits ]}.
	 * Y occupies the top bits of the long, so negative Y values (deep Overworld)
	 * survive the round-trip via arithmetic shift in {@link #unpackY(long)}.
	 */
	public static long packLocal(int localX, int y, int localZ) {
		return ((long) y << 8) | ((long) (localX & 15) << 4) | (localZ & 15);
	}

	/** Inverse of {@link #packLocal}: the absolute Y. Arithmetic {@code >>} preserves the sign. */
	public static int unpackY(long packed) {
		return (int) (packed >> 8);
	}

	/** Inverse of {@link #packLocal}: the chunk-local X in [0, 15]. */
	public static int unpackLocalX(long packed) {
		return (int) ((packed >> 4) & 15);
	}

	/** Inverse of {@link #packLocal}: the chunk-local Z in [0, 15]. */
	public static int unpackLocalZ(long packed) {
		return (int) (packed & 15);
	}
}
