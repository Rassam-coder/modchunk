package com.primmato.chunkmirror;

import java.util.ArrayDeque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;

import net.minecraft.core.BlockPos;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LevelChunk;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Core mirroring engine.
 *
 * <h2>Model</h2>
 * A single canonical <b>layout</b> maps each chunk-local position
 * {@code (localX, y, localZ)} to the {@link BlockState} every chunk should hold
 * there. Player placements write their state into the layout; player breaks
 * write {@code AIR} ("reset"). The world is then made to converge on the layout
 * through two paths:
 * <ol>
 *   <li><b>Fan-out</b>: at place/break time, a write is queued for every
 *       currently loaded chunk in every dimension.</li>
 *   <li><b>Stamping</b>: when any chunk loads later, the full layout is queued
 *       onto it. This is the "queue changes for unloaded chunks" mechanism --
 *       chunks are NEVER force-loaded; they simply catch up when they load.</li>
 * </ol>
 * Both paths feed one FIFO queue drained in bounded batches at the end of each
 * server tick, so heavy bursts are spread across ticks instead of spiking one.
 *
 * <h2>Threading</h2>
 * ALL state in this class is confined to the server main thread. Every entry
 * point (Fabric lifecycle/tick/chunk events, {@code PlayerBlockBreakEvents},
 * and the {@code BlockItem#place} mixin) already fires on the server thread,
 * so no synchronization is needed and no off-thread world access ever occurs.
 * This is the Fabric-idiomatic equivalent of funneling work through
 * {@code server.execute()} -- but without ever paying cross-thread handoff.
 *
 * <h2>Loop prevention (three layers)</h2>
 * <ol>
 *   <li>Mirrored writes go through {@link ServerLevel#setBlock} directly. That
 *       call never re-enters {@code BlockItem#place} or the player block-break
 *       path, so our own writes cannot re-trigger the player hooks.</li>
 *   <li>{@link #applyingMirror} is set while writes are applied; every player
 *       hook checks it and bails. This defends against exotic third-party hooks
 *       that might chain player-like actions off block updates.</li>
 *   <li>The idempotence check in {@link #applyWrite} skips writes whose target
 *       state is already present, so any hypothetical cycle terminates.</li>
 * </ol>
 */
public final class MirrorEngine {
	private MirrorEngine() {
	}

	public static final Logger LOGGER = LoggerFactory.getLogger("chunkmirror");

	/** Max mirrored block writes applied per server tick. Batching keeps a large
	 *  fan-out (hundreds of loaded chunks x several dimensions) from spiking a tick. */
	private static final int MAX_WRITES_PER_TICK = 4096;

	/** Hard cap on the pending queue so pathological bursts cannot exhaust memory.
	 *  Dropped writes self-heal: any chunk is re-stamped from the layout when it
	 *  next loads, so convergence is only delayed, never lost. */
	private static final int MAX_QUEUE_SIZE = 1_000_000;

	// ------------------------------------------------------------------
	// Server-main-thread-confined state (see class javadoc, "Threading").
	// ------------------------------------------------------------------

	/** Canonical mirrored layout: packed chunk-local pos -> target state.
	 *  An AIR entry means "a player broke here: reset this local position everywhere". */
	private static final Map<Long, BlockState> LAYOUT = new HashMap<>();

	/** Currently loaded chunks per dimension, tracked via ServerChunkEvents.
	 *  Values are {@link ChunkPos#toLong()} keys. Tracking these ourselves avoids
	 *  reaching into chunk-manager internals and stays stable across MC versions. */
	private static final Map<ResourceKey<Level>, Set<Long>> LOADED_CHUNKS = new HashMap<>();

	/** FIFO queue of pending mirrored writes, drained at the end of each tick.
	 *  FIFO order guarantees that for any given position the LATEST player action
	 *  is applied last and therefore wins. */
	private static final ArrayDeque<PendingWrite> WRITE_QUEUE = new ArrayDeque<>();

	/** Re-entrancy guard; true only while {@link #onEndServerTick} applies writes. */
	private static boolean applyingMirror = false;

	private static MinecraftServer server;
	private static boolean queueFullWarned = false;

	/** One queued mirrored write. Dimension is stored as a key (not a ServerLevel
	 *  reference) so a dimension that unloads between queue and apply is handled
	 *  gracefully by {@code server.getLevel} returning null. */
	private record PendingWrite(ResourceKey<Level> dimension, BlockPos pos, BlockState state) {
	}

	// ------------------------------------------------------------------
	// Lifecycle
	// ------------------------------------------------------------------

	public static void onServerStarted(MinecraftServer startedServer) {
		server = startedServer;
	}

	/** Clears everything so no state leaks across singleplayer world switches. */
	public static void onServerStopped(MinecraftServer stoppedServer) {
		server = null;
		LAYOUT.clear();
		LOADED_CHUNKS.clear();
		WRITE_QUEUE.clear();
		applyingMirror = false;
		queueFullWarned = false;
	}

	public static boolean isApplyingMirror() {
		return applyingMirror;
	}

	// ------------------------------------------------------------------
	// Chunk tracking + deferred stamping
	// ------------------------------------------------------------------

	public static void onChunkLoad(ServerLevel level, LevelChunk chunk) {
		ChunkPos cp = chunk.getPos();
		LOADED_CHUNKS.computeIfAbsent(level.dimension(), key -> new HashSet<>()).add(cp.toLong());

		if (LAYOUT.isEmpty()) {
			return;
		}

		// Deferred application: stamp the whole mirrored layout onto the chunk
		// that just loaded. This covers chunks that were unloaded -- or did not
		// even exist -- when the original player action happened. Note that this
		// is NOT a world-gen hook: layout entries are only ever created by player
		// place/break events; loading merely applies them.
		for (Map.Entry<Long, BlockState> entry : LAYOUT.entrySet()) {
			long key = entry.getKey();
			int y = MirrorMath.unpackY(key);
			if (level.isOutsideBuildHeight(y)) {
				continue; // dimension height ranges differ (Nether 0..255 vs Overworld -64..319)
			}
			BlockPos target = new BlockPos(
					MirrorMath.worldX(cp.x, MirrorMath.unpackLocalX(key)),
					y,
					MirrorMath.worldZ(cp.z, MirrorMath.unpackLocalZ(key)));
			enqueue(new PendingWrite(level.dimension(), target, entry.getValue()));
		}
	}

	public static void onChunkUnload(ServerLevel level, LevelChunk chunk) {
		Set<Long> chunks = LOADED_CHUNKS.get(level.dimension());
		if (chunks != null) {
			chunks.remove(chunk.getPos().toLong());
		}
		// Queued writes aimed at this chunk are skipped at apply time (loaded-set
		// check in applyWrite) and the chunk is re-stamped from LAYOUT on its next
		// load -- nothing is lost and nothing force-loads.
	}

	// ------------------------------------------------------------------
	// Player-caused changes (the ONLY writers of the layout)
	// ------------------------------------------------------------------

	/**
	 * Called from the {@code BlockItem#place} mixin after a successful placement.
	 * Reads the state actually present in the world so the mirrored state carries
	 * the final orientation / half / waterlogged / etc. properties.
	 */
	public static void onPlayerPlace(ServerLevel level, BlockPos pos) {
		recordPlayerChange(level, pos, level.getBlockState(pos));
	}

	/** Called from {@code PlayerBlockBreakEvents.AFTER}: breaking mirrors as "reset to air". */
	public static void onPlayerBreak(ServerLevel level, BlockPos pos) {
		recordPlayerChange(level, pos, Blocks.AIR.defaultBlockState());
	}

	private static void recordPlayerChange(ServerLevel sourceLevel, BlockPos sourcePos, BlockState state) {
		// Loop-prevention layer 2 (see class javadoc): never let our own mirrored
		// writes -- or anything they somehow trigger -- create new layout entries.
		if (applyingMirror || server == null) {
			return;
		}

		long key = MirrorMath.packLocal(
				MirrorMath.localX(sourcePos.getX()),
				sourcePos.getY(),
				MirrorMath.localZ(sourcePos.getZ()));
		LAYOUT.put(key, state);

		int localX = MirrorMath.unpackLocalX(key);
		int localZ = MirrorMath.unpackLocalZ(key);
		int y = sourcePos.getY();

		// Fan out to every currently loaded chunk in every dimension (including
		// modded ones -- getAllLevels covers them all). Chunks that load later are
		// covered by onChunkLoad stamping instead. The source position itself is
		// enqueued too: it is a free no-op thanks to the idempotence check, and it
		// heals a rare ordering edge where a stale earlier write to that exact
		// position is still sitting in the queue.
		for (ServerLevel level : server.getAllLevels()) {
			if (level.isOutsideBuildHeight(y)) {
				continue;
			}
			Set<Long> chunks = LOADED_CHUNKS.get(level.dimension());
			if (chunks == null) {
				continue;
			}
			for (long chunkLong : chunks) {
				ChunkPos cp = new ChunkPos(chunkLong);
				BlockPos target = new BlockPos(
						MirrorMath.worldX(cp.x, localX),
						y,
						MirrorMath.worldZ(cp.z, localZ));
				enqueue(new PendingWrite(level.dimension(), target, state));
			}
		}
	}

	private static void enqueue(PendingWrite write) {
		if (WRITE_QUEUE.size() >= MAX_QUEUE_SIZE) {
			if (!queueFullWarned) {
				queueFullWarned = true;
				LOGGER.warn("Write queue hit its cap of {}; dropping writes from this burst. "
						+ "Affected chunks converge again when they next load.", MAX_QUEUE_SIZE);
			}
			return;
		}
		WRITE_QUEUE.addLast(write);
	}

	// ------------------------------------------------------------------
	// Batched application (end of every server tick)
	// ------------------------------------------------------------------

	public static void onEndServerTick(MinecraftServer tickingServer) {
		if (WRITE_QUEUE.isEmpty()) {
			return;
		}
		int budget = Math.min(MAX_WRITES_PER_TICK, WRITE_QUEUE.size());
		applyingMirror = true; // loop-prevention layer 2 engaged while we mutate the world
		try {
			for (int i = 0; i < budget; i++) {
				PendingWrite write = WRITE_QUEUE.pollFirst();
				if (write == null) {
					break;
				}
				try {
					applyWrite(tickingServer, write);
				} catch (Exception e) {
					// One bad write must never crash the server tick loop.
					LOGGER.error("Failed to apply mirrored write at {} in {}",
							write.pos(), write.dimension().location(), e);
				}
			}
		} finally {
			applyingMirror = false;
			if (WRITE_QUEUE.size() < MAX_QUEUE_SIZE / 2) {
				queueFullWarned = false; // allow a fresh warning for a future burst
			}
		}
	}

	private static void applyWrite(MinecraftServer tickingServer, PendingWrite write) {
		ServerLevel level = tickingServer.getLevel(write.dimension());
		if (level == null) {
			return; // dimension no longer exists (e.g. a modded dimension unloaded)
		}
		Set<Long> chunks = LOADED_CHUNKS.get(write.dimension());
		if (chunks == null || !chunks.contains(ChunkPos.asLong(write.pos()))) {
			return; // chunk unloaded while queued; it will be re-stamped on next load
		}
		if (level.isOutsideBuildHeight(write.pos().getY())) {
			return; // defensive: height limits differ per dimension
		}

		// Idempotence (loop-prevention layer 3 + performance): BlockStates are
		// interned, so identity comparison is the canonical vanilla check. Skipping
		// no-ops avoids relighting, client resends, and hypothetical cycles.
		BlockState current = level.getBlockState(write.pos());
		if (current == write.state()) {
			return;
		}

		// Block.UPDATE_CLIENTS (flag 2): sync the change to clients WITHOUT
		// triggering neighbor updates. Deliberate: neighbor updates on thousands
		// of mirrored positions would cascade physics (sand, fluids, redstone)
		// and cause severe lag spikes. Vanilla uses the same flag for "quiet"
		// programmatic placement.
		level.setBlock(write.pos(), write.state(), Block.UPDATE_CLIENTS);
	}
}
