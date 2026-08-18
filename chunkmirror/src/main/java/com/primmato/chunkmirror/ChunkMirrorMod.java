package com.primmato.chunkmirror;

import net.fabricmc.api.ModInitializer;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerChunkEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents;
import net.fabricmc.fabric.api.event.player.PlayerBlockBreakEvents;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;

/**
 * Entrypoint: wires Fabric API events into {@link MirrorEngine}.
 *
 * <p>Event sources (all server-main-thread):
 * <ul>
 *   <li><b>Place</b>: {@code BlockItemPlaceMixin} (Fabric API has no dedicated
 *       block-place event, so a small mixin on {@code BlockItem#place} is the
 *       canonical approach). Player-caused only.</li>
 *   <li><b>Break</b>: {@code PlayerBlockBreakEvents.AFTER} -- fires exclusively
 *       for player-caused breaks. Explosions, pistons, world generation, and
 *       other mods' programmatic changes never fire it, which is exactly the
 *       scoping the mirroring spec requires.</li>
 * </ul>
 */
public final class ChunkMirrorMod implements ModInitializer {
	@Override
	public void onInitialize() {
		// Lifecycle: capture the server handle on start; wipe ALL engine state on
		// stop so nothing leaks between singleplayer world sessions.
		ServerLifecycleEvents.SERVER_STARTED.register(MirrorEngine::onServerStarted);
		ServerLifecycleEvents.SERVER_STOPPED.register(MirrorEngine::onServerStopped);

		// Chunk tracking: maintain the per-dimension loaded-chunk sets and stamp
		// the mirrored layout onto chunks as they load (deferred application --
		// unloaded chunks are never force-loaded, they catch up on load instead).
		ServerChunkEvents.CHUNK_LOAD.register(MirrorEngine::onChunkLoad);
		ServerChunkEvents.CHUNK_UNLOAD.register(MirrorEngine::onChunkUnload);

		// Player-caused block BREAK. Guards: server side only, real player only,
		// and never while the engine itself is writing (loop prevention).
		PlayerBlockBreakEvents.AFTER.register((level, player, pos, state, blockEntity) -> {
			if (MirrorEngine.isApplyingMirror()) {
				return;
			}
			if (!(level instanceof ServerLevel serverLevel)) {
				return;
			}
			if (!(player instanceof ServerPlayer)) {
				return;
			}
			MirrorEngine.onPlayerBreak(serverLevel, pos);
		});

		// Batched, main-thread application of queued mirrored writes.
		ServerTickEvents.END_SERVER_TICK.register(MirrorEngine::onEndServerTick);

		MirrorEngine.LOGGER.info("Chunk Mirror initialized: player block changes now replicate across all loaded chunks and dimensions.");
	}
}
