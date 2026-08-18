package com.primmato.chunkmirror.mixin;

import com.primmato.chunkmirror.MirrorEngine;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.item.BlockItem;
import net.minecraft.world.item.context.BlockPlaceContext;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * Detects successful, player-caused block placements.
 *
 * <p>Fabric API deliberately ships no "block placed" event, so the canonical
 * approach is a thin mixin on {@link BlockItem#place(BlockPlaceContext)} -- the
 * single funnel through which every survival/creative hand-placement of a block
 * item passes. Injecting at {@code RETURN} means:
 * <ul>
 *   <li>we only observe placements that actually SUCCEEDED (result consumed), and</li>
 *   <li>the final {@code BlockState} (orientation, slab half, waterlogged, ...)
 *       is already in the world, so the engine can read it verbatim.</li>
 * </ul>
 *
 * <p>Scoping guarantees required by the spec:
 * <ul>
 *   <li>World generation, explosions, pistons, and other mods' programmatic
 *       {@code setBlock} calls never pass through {@code BlockItem#place},
 *       so none of them can trigger mirroring.</li>
 *   <li>The engine's own mirrored writes use {@code ServerLevel#setBlock}
 *       directly and thus never re-enter this hook (loop-prevention layer 1);
 *       the {@code isApplyingMirror()} check is the belt-and-suspenders
 *       second layer.</li>
 *   <li>{@code getPlayer() instanceof ServerPlayer} restricts mirroring to
 *       real player actions on the logical server (dispensers, endermen, and
 *       fake contexts with a null player are excluded).</li>
 * </ul>
 */
@Mixin(BlockItem.class)
public abstract class BlockItemPlaceMixin {

	// Bare method name: BlockItem has exactly one place(BlockPlaceContext)
	// overload, so this stays robust even if parameter types get moved between
	// packages in future updates.
	@Inject(method = "place", at = @At("RETURN"))
	private void chunkmirror$afterPlace(BlockPlaceContext context, CallbackInfoReturnable<InteractionResult> cir) {
		if (MirrorEngine.isApplyingMirror()) {
			return; // loop prevention: ignore anything occurring during mirrored writes
		}
		if (!cir.getReturnValue().consumesAction()) {
			return; // placement failed or was cancelled -> nothing to mirror
		}
		if (!(context.getLevel() instanceof ServerLevel serverLevel)) {
			return; // logical server only; the client-side call is ignored
		}
		if (!(context.getPlayer() instanceof ServerPlayer)) {
			return; // player-caused placements only
		}
		// getClickedPos() is the FINAL placement position: BlockPlaceContext
		// already shifts it when the clicked block was replaceable (grass, water).
		MirrorEngine.onPlayerPlace(serverLevel, context.getClickedPos());
	}
}
