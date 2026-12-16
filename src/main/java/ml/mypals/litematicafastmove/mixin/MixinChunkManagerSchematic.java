package ml.mypals.litematicafastmove.mixin;

import com.llamalad7.mixinextras.injector.ModifyExpressionValue;
import fi.dy.masa.litematica.world.ChunkManagerSchematic;
import fi.dy.masa.litematica.world.ChunkSchematic;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;

@Mixin(value = ChunkManagerSchematic.class, remap = false)
public class MixinChunkManagerSchematic {

    @Shadow @Final private ChunkSchematic blankChunk;

    // The placement thread may unload the chunk right after the containsKey check.
    @ModifyExpressionValue(method = {"getChunkState", "setChunkState"}, at = @At(value = "INVOKE",
            target = "Ljava/util/concurrent/ConcurrentHashMap;get(Ljava/lang/Object;)Ljava/lang/Object;"))
    private Object blankIfUnloaded(Object chunk) {
        return chunk != null ? chunk : this.blankChunk;
    }
}
