package ml.mypals.litematicafastmove.mixin;

import com.mojang.blaze3d.systems.RenderSystem;
import fi.dy.masa.litematica.compat.iris.IrisRenderingFix;
import org.joml.Matrix4f;
import org.joml.Matrix4fc;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.ModifyArg;

@Mixin(value = IrisRenderingFix.class, remap = false)
public class MixinIrisRenderingFix {

    // Iris moves view bobbing from the projection to the model view, which the camera's own matrix lacks.
    @ModifyArg(method = "extractAndCompileSectionsWithShadersOn", at = @At(value = "INVOKE",
            target = "Lfi/dy/masa/litematica/render/LitematicaRenderer;piecewisePrepareBlockLayers(Lorg/joml/Matrix4fc;Lnet/minecraft/util/profiling/ProfilerFiller;)V"))
    private Matrix4fc useBobbedModelView(Matrix4fc modelView) {
        return new Matrix4f(RenderSystem.getModelViewMatrix());
    }
}
