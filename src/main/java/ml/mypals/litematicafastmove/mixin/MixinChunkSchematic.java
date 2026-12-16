package ml.mypals.litematicafastmove.mixin;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import fi.dy.masa.litematica.world.ChunkSchematic;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.Level;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

@Mixin(ChunkSchematic.class)
public class MixinChunkSchematic {

    // Going through the level edits the chunk in use while the placement thread fills its replacement.
    // Newer Litematica versions already call the chunk itself.
    @WrapOperation(method = "setBlockState", require = 0, at = @At(value = "INVOKE",
            target = "Lnet/minecraft/world/level/Level;removeBlockEntity(Lnet/minecraft/core/BlockPos;)V"))
    private void removeOwnBlockEntity(Level level, BlockPos pos, Operation<Void> original) {
        ((ChunkSchematic) (Object) this).removeBlockEntity(pos);
    }
}
