package ml.mypals.litematicafastmove.mixin;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.llamalad7.mixinextras.sugar.Local;
import com.mojang.blaze3d.pipeline.RenderTarget;
import com.mojang.blaze3d.vertex.PoseStack;
import fi.dy.masa.litematica.render.IWorldSchematicRenderer;
import fi.dy.masa.litematica.render.schematic.ChunkRenderBatchDrawSimple;
import fi.dy.masa.litematica.render.schematic.OverlayRenderType;
import fi.dy.masa.litematica.render.schematic.WorldRendererSchematic;
import ml.mypals.litematicafastmove.mesh.PlacementMeshManager;
import ml.mypals.litematicafastmove.mesh.PlacementMeshRenderer;
import ml.mypals.litematicafastmove.render.SchematicExit;
import ml.mypals.litematicafastmove.sync.PendingMoveTracker;
import net.minecraft.client.Camera;
import net.minecraft.client.renderer.SubmitNodeCollector;
import net.minecraft.client.renderer.blockentity.state.BlockEntityRenderState;
import net.minecraft.client.renderer.culling.Frustum;
import net.minecraft.client.renderer.entity.EntityRenderDispatcher;
import net.minecraft.client.renderer.entity.state.EntityRenderState;
import net.minecraft.client.renderer.state.level.CameraRenderState;
import net.minecraft.client.renderer.state.level.LevelRenderState;
import net.minecraft.core.BlockPos;
import net.minecraft.world.phys.Vec3;
import net.minecraft.client.renderer.chunk.ChunkSectionLayerGroup;
import net.minecraft.util.profiling.ProfilerFiller;
import org.joml.Matrix4fc;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(value = WorldRendererSchematic.class, remap = false)
public class MixinWorldRendererSchematic {


    @Inject(method = "prepareBlockLayers", at = @At("RETURN"))
    private void prepareDetachedPlacements(Matrix4fc modelView, double cameraX, double cameraY, double cameraZ, ProfilerFiller profiler,
                                           CallbackInfoReturnable<Integer> cir) {
        PlacementMeshRenderer.prepareDraws(cameraX, cameraY, cameraZ);
    }

    // 经 EXIT 绘制时光影包不影响投影，不需要 Litematica 的光影警告
    @WrapOperation(method = "drawBlockLayerGroup", at = @At(value = "INVOKE",
            target = "Lfi/dy/masa/litematica/compat/iris/IrisCompat;isShaderActive()Z"))
    private boolean noShaderWarningWhenRouted(Operation<Boolean> original) {
        return original.call() && !SchematicExit.isActive();
    }

    @WrapOperation(method = "drawBlockLayerGroup", at = @At(value = "INVOKE",
            target = "Lfi/dy/masa/litematica/render/schematic/ChunkRenderBatchDrawSimple;drainQueue(Lfi/dy/masa/litematica/render/IWorldSchematicRenderer;Lcom/mojang/blaze3d/pipeline/RenderTarget;Lnet/minecraft/client/renderer/chunk/ChunkSectionLayerGroup;)V"))
    private void drawDetachedPlacements(ChunkRenderBatchDrawSimple batch, IWorldSchematicRenderer renderer, RenderTarget target,
                                        ChunkSectionLayerGroup group, Operation<Void> original) {
        RenderTarget routed = SchematicExit.redirect(target);
        original.call(batch, renderer, routed, group);
        PlacementMeshRenderer.drawLayers(renderer, routed, group);
    }

    @WrapOperation(method = "renderBlockOverlays", at = @At(value = "INVOKE",
            target = "Lfi/dy/masa/litematica/render/schematic/ChunkRenderBatchDrawSimple;drainOverlayQueue(Lfi/dy/masa/litematica/render/IWorldSchematicRenderer;Lcom/mojang/blaze3d/pipeline/RenderTarget;)V"))
    private void drawDetachedPlacementOverlays(ChunkRenderBatchDrawSimple batch, IWorldSchematicRenderer renderer, RenderTarget target,
                                               Operation<Void> original, @Local(argsOnly = true) Camera camera) {
        RenderTarget routed = SchematicExit.redirect(target);
        original.call(batch, renderer, routed);
        PlacementMeshRenderer.drawOverlays(OverlayRenderType.QUAD, camera, routed);
        PlacementMeshRenderer.drawOverlays(OverlayRenderType.FAKE_OUTLINE, camera, routed);
    }

    @WrapOperation(method = "renderEntities", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/client/renderer/entity/EntityRenderDispatcher;submit(Lnet/minecraft/client/renderer/entity/state/EntityRenderState;Lnet/minecraft/client/renderer/state/level/CameraRenderState;DDDLcom/mojang/blaze3d/vertex/PoseStack;Lnet/minecraft/client/renderer/SubmitNodeCollector;)V"))
    private void shiftPendingEntity(EntityRenderDispatcher dispatcher, EntityRenderState state, CameraRenderState cameraState,
                                    double x, double y, double z, PoseStack matrices, SubmitNodeCollector queue, Operation<Void> original) {
        if (PendingMoveTracker.hasAnyObjectShift()) {
            Vec3 shift = PendingMoveTracker.getObjectShift(state.x, state.y, state.z);
            if (shift != null) {
                x += shift.x;
                y += shift.y;
                z += shift.z;
            }
        }
        original.call(dispatcher, state, cameraState, x, y, z, matrices, queue);
    }

    @Inject(method = "renderBlockEntities", at = @At(value = "INVOKE",
            target = "Lcom/mojang/blaze3d/vertex/PoseStack;translate(DDD)V", shift = At.Shift.AFTER))
    private void shiftPendingBlockEntity(Camera camera, Frustum frustum, PoseStack matrices, LevelRenderState renderStates,
                                         SubmitNodeCollector queue, ProfilerFiller profiler, CallbackInfo ci,
                                         @Local BlockEntityRenderState state) {
        if (!PendingMoveTracker.hasAnyObjectShift()) return;

        BlockPos pos = state.blockPos;
        Vec3 shift = PendingMoveTracker.getObjectShift(pos.getX(), pos.getY(), pos.getZ());
        if (shift != null) {
            matrices.translate(shift.x, shift.y, shift.z);
        }
    }

    @Inject(method = "setupTerrain", at = @At("HEAD"))
    private void captureFrustum(Camera camera, Frustum frustum, int frameCount, boolean playerSpectator, ProfilerFiller profiler, CallbackInfo ci) {
        PlacementMeshRenderer.captureFrustum(frustum);
    }

    @Inject(method = "loadRenderers", at = @At("RETURN"))
    private void onLoadRenderers(ProfilerFiller profiler, CallbackInfo ci) {
        PlacementMeshManager.rebuildAll();
    }
}
