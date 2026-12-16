package ml.mypals.litematicafastmove.mesh;

import com.mojang.blaze3d.pipeline.RenderTarget;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.renderpearl.api.buffers.GpuBuffer;
import com.mojang.renderpearl.api.buffers.GpuBufferSlice;
import com.mojang.renderpearl.api.commands.RenderPass;
import com.mojang.blaze3d.pipeline.RenderPipeline;
import com.mojang.renderpearl.api.pipeline.PrimitiveTopology;
import com.mojang.renderpearl.api.textures.FilterMode;
import com.mojang.renderpearl.api.textures.GpuTextureView;
import fi.dy.masa.litematica.config.Configs;
import fi.dy.masa.litematica.config.Hotkeys;
import fi.dy.masa.litematica.render.IWorldSchematicRenderer;
import fi.dy.masa.litematica.render.schematic.ChunkRenderLayers;
import fi.dy.masa.litematica.render.schematic.OverlayRenderType;
import fi.dy.masa.litematica.schematic.placement.SchematicPlacement;
import ml.mypals.litematicafastmove.access.PlacementBlockAccessor;
import ml.mypals.litematicafastmove.sync.MoveInterpolator;
import ml.mypals.litematicafastmove.sync.PendingMoveTracker;
import net.minecraft.client.Camera;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.DynamicGpuData;
import net.minecraft.client.renderer.RenderPassLayouts;
import net.minecraft.client.renderer.chunk.ChunkSectionLayer;
import net.minecraft.client.renderer.chunk.ChunkSectionLayerGroup;
import net.minecraft.client.renderer.culling.Frustum;
import net.minecraft.client.renderer.texture.TextureAtlas;
import net.minecraft.core.BlockPos;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import org.joml.Matrix4f;
import org.joml.Vector3f;
import org.joml.Vector4f;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.EnumMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.Consumer;

public final class PlacementMeshRenderer {
    private interface SectionVisitor {
        void visit(PlacementMesh.GpuSection section, double ox, double oy, double oz);
    }

    private record TranslucentDraw(double distanceSq, PlacementMesh.GpuLayer layer, Vector3f offset) {}

    private record Draw(PlacementMesh.GpuLayer layer, Vector3f offset) {}

    private static final Map<ChunkSectionLayer, List<Draw>> DRAWS = new EnumMap<>(ChunkSectionLayer.class);

    private static volatile Frustum frustum;

    private PlacementMeshRenderer() {}

    public static void captureFrustum(Frustum value) {
        frustum = value;
    }

    public static void prepareDraws(double cameraX, double cameraY, double cameraZ) {
        DRAWS.values().forEach(List::clear);
        MeshUploader.processQueues();
        if (PlacementMeshManager.meshes().isEmpty()) return;
        MoveInterpolator.update();

        TranslucentSorter sorter = TranslucentSorter.forFrame();
        List<TranslucentDraw> translucentDraws = new ArrayList<>();

        forEachVisibleSection(cameraX, cameraY, cameraZ, true, (section, ox, oy, oz) -> {
            Vector3f offset = new Vector3f((float) ox, (float) oy, (float) oz);

            for (PlacementMesh.GpuLayer layer : section.layers()) {
                if (layer.layer() == null || layer.vertexBuffer().isClosed()) continue;

                if (layer.sort() != null) {
                    sorter.maybeResort(layer, -ox, -oy, -oz);
                    translucentDraws.add(new TranslucentDraw((ox + 8) * (ox + 8) + (oy + 8) * (oy + 8) + (oz + 8) * (oz + 8), layer, offset));
                    continue;
                }

                addDraw(layer, offset);
            }
        });

        translucentDraws.sort(Comparator.comparingDouble(TranslucentDraw::distanceSq));//Sort transparent...
        for (TranslucentDraw draw : translucentDraws) {
            addDraw(draw.layer(), draw.offset());
        }
    }

    private static void addDraw(PlacementMesh.GpuLayer layer, Vector3f offset) {
        DRAWS.computeIfAbsent(layer.layer(), l -> new ArrayList<>()).add(new Draw(layer, offset));
    }

    public static void drawLayers(IWorldSchematicRenderer renderer, RenderTarget target, ChunkSectionLayerGroup group) {
        boolean renderAsTranslucent = Configs.Visuals.RENDER_BLOCKS_AS_TRANSLUCENT.getBooleanValue();
        boolean renderColliding = Configs.Visuals.RENDER_COLLIDING_SCHEMATIC_BLOCKS.getBooleanValue();
        float alpha = renderAsTranslucent ? (float) Configs.Visuals.GHOST_BLOCK_ALPHA.getDoubleValue() : 1f;
        Vector4f colorModulator = new Vector4f(1f, 1f, 1f, alpha);

        for (Map.Entry<ChunkSectionLayer, List<Draw>> entry : DRAWS.entrySet()) {
            ChunkSectionLayer layer = entry.getKey();
            List<Draw> draws = entry.getValue();
            if (draws.isEmpty() || layer.translucent() != (group == ChunkSectionLayerGroup.TRANSLUCENT)) continue;

            Minecraft mc = Minecraft.getInstance();
            GpuTextureView atlas = mc.getTextureManager().getTexture(TextureAtlas.LOCATION_BLOCKS).textureView();
            renderer.getLegacyTerrainFixUniform().updateBuffer(atlas.getWidth(0), atlas.getHeight(0), 1f);

            Matrix4f modelView = RenderSystem.getModelViewMatrixCopy();
            Matrix4f textureMatrix = new Matrix4f();
            List<DynamicGpuData.Transform> transforms = new ArrayList<>(draws.size());
            for (Draw draw : draws) {
                transforms.add(new DynamicGpuData.Transform(modelView, colorModulator, draw.offset(), textureMatrix));
            }

            draw("litematicafastmove:placement_" + layer.label(), target, ChunkRenderLayers.getPipeline(layer, renderAsTranslucent, renderColliding),
                    PrimitiveTopology.QUADS, draws, transforms, pass -> {
                        pass.setUniform("LegacyTerrainFix", renderer.getLegacyTerrainFixUniform().getCurrentBufferSlice());
                        pass.setUniform("Sampler0", atlas, renderer.getGpuSampler());
                        pass.setUniform("Sampler2", mc.gameRenderer.lightmap(), RenderSystem.getSamplerCache().getClampToEdge(FilterMode.LINEAR));
                    });
            draws.clear();
        }
    }

    public static void drawOverlays(OverlayRenderType type, Camera camera, RenderTarget target) {
        if (PlacementMeshManager.meshes().isEmpty()) return;

        Vec3 cameraPos = camera.position();
        Matrix4f viewMatrix = RenderSystem.getModelViewMatrixCopy();
        Vector4f colorModulator = new Vector4f(1f, 1f, 1f, 1f);
        Matrix4f textureMatrix = new Matrix4f();
        List<Draw> draws = new ArrayList<>();
        List<DynamicGpuData.Transform> transforms = new ArrayList<>();

        forEachVisibleSection(cameraPos.x, cameraPos.y, cameraPos.z, false, (section, ox, oy, oz) -> {
            for (PlacementMesh.GpuLayer layer : section.layers()) {
                if (layer.overlay() != type || layer.indexCount() <= 0 || layer.vertexBuffer().isClosed()) continue;

                Matrix4f modelView = new Matrix4f(viewMatrix).translate((float) ox, (float) oy, (float) oz);
                Vector3f offset = new Vector3f();
                transforms.add(new DynamicGpuData.Transform(modelView, colorModulator, offset, textureMatrix));
                draws.add(new Draw(layer, offset));
            }
        });

        if (draws.isEmpty()) return;

        boolean renderThrough = Configs.Visuals.SCHEMATIC_OVERLAY_RENDER_THROUGH.getBooleanValue() ||
                                Hotkeys.RENDER_OVERLAY_THROUGH_BLOCKS.getKeybind().isKeybindHeld();
        draw("litematicafastmove:placement_overlay", target, renderThrough ? type.renderThrough() : type.pipeline(),
                type.topology(), draws, transforms, pass -> {});
    }

    private static void draw(String label, RenderTarget target, RenderPipeline pipeline, PrimitiveTopology topology,
                             List<Draw> draws, List<DynamicGpuData.Transform> transforms, Consumer<RenderPass> uniforms) {
        int maxIndexCount = 0;
        for (Draw draw : draws) {
            if (draw.layer().indexBuffer() == null) maxIndexCount = Math.max(maxIndexCount, draw.layer().indexCount());
        }
        RenderSystem.AutoStorageIndexBuffer sequential = RenderSystem.getSequentialBuffer(topology);
        GpuBuffer sequentialBuffer = maxIndexCount > 0 ? sequential.getBuffer(maxIndexCount) : null;
        GpuBufferSlice[] slices = RenderSystem.getDynamicUniforms().writeTransforms(transforms.toArray(new DynamicGpuData.Transform[0]));

        try (RenderPass pass = RenderSystem.getDevice().createCommandEncoder().createRenderPass(
                () -> label, RenderPassLayouts.COLOR_DEPTH, target.getColorTextureView(), target.getDepthTextureView())) {
            pass.setPipeline(RenderSystem.getCompiledPipeline(pipeline, pass.activeSubpass()));
            RenderSystem.bindDefaultUniforms(pass);
            uniforms.accept(pass);
            for (int i = 0; i < slices.length; i++) {
                PlacementMesh.GpuLayer layer = draws.get(i).layer();
                pass.setUniform("DynamicTransforms", slices[i]);
                pass.setVertexBuffer(0, layer.vertexBuffer().slice());
                if (layer.indexBuffer() != null) {
                    pass.setIndexBuffer(layer.indexBuffer(), layer.indexType());
                } else {
                    pass.setIndexBuffer(sequentialBuffer, sequential.type());
                }
                pass.drawIndexed(layer.indexCount(), 1, 0, 0, 0);
            }
        }
    }

    private static void forEachVisibleSection(double cameraX, double cameraY, double cameraZ, boolean requestClipRebuilds, SectionVisitor visitor) {
        LayerRangeClip.Range range = LayerRangeClip.snapshot();
        Frustum fr = frustum;
        int renderDistance = (Minecraft.getInstance().options.getEffectiveRenderDistance() + 2) * 16;
        double maxDistanceSq = (double) renderDistance * renderDistance;

        for (Map.Entry<SchematicPlacement, PlacementMesh> entry : PlacementMeshManager.meshes().entrySet()) {
            SchematicPlacement placement = entry.getKey();
            PlacementMesh mesh = entry.getValue();
            if (mesh.active.isEmpty() || !placement.isEnabled() || !placement.isRenderingEnabled()) continue;

            BlockPos delta = placement.getOrigin().subtract(mesh.activeBuildOrigin);
            Vec3 lag = MoveInterpolator.getLag(placement);
            PlacementBlockAccessor accessor = mesh.targetAccessor;
            boolean sameBuild = accessor != null && mesh.activeBuildOrigin.equals(mesh.targetBuildOrigin);

            if (fr != null && sameBuild) {
                AABB box = new AABB(
                        accessor.minPos.getX() + delta.getX() + lag.x, accessor.minPos.getY() + delta.getY() + lag.y, accessor.minPos.getZ() + delta.getZ() + lag.z,
                        accessor.maxPos.getX() + delta.getX() + lag.x + 1, accessor.maxPos.getY() + delta.getY() + lag.y + 1, accessor.maxPos.getZ() + delta.getZ() + lag.z + 1);
                if (!fr.isVisible(box)) continue;
            }

            boolean canRebuild = requestClipRebuilds && sameBuild && mesh.uploadingFull == null && PendingMoveTracker.get(placement) == null;
            Set<Long> clipKeys = null;

            for (PlacementMesh.GpuSection section : mesh.active.values()) {
                if (sameBuild) {
                    PlacementMesh.Clip required = LayerRangeClip.compute(range, accessor.minPos, accessor.maxPos, section.origin(), delta);
                    if (required != null && required.isEmpty()) continue;
                    if (canRebuild && (section.hasBlocks() || !section.layers().isEmpty()) && !Objects.equals(required, section.clip()) &&
                        !mesh.clipRebuildPending.contains(section.key())) {
                        if (clipKeys == null) clipKeys = new HashSet<>();
                        clipKeys.add(section.key());
                    }
                }
                if (section.layers().isEmpty()) continue;

                double wx = section.origin().getX() + delta.getX() + lag.x;
                double wy = section.origin().getY() + delta.getY() + lag.y;
                double wz = section.origin().getZ() + delta.getZ() + lag.z;
                double cx = wx + 8.0 - cameraX;
                double cz = wz + 8.0 - cameraZ;
                if (cx * cx + cz * cz > maxDistanceSq) continue;
                if (fr != null && !fr.isVisible(new AABB(wx, wy, wz, wx + 16, wy + 16, wz + 16))) continue;

                visitor.visit(section, wx - cameraX, wy - cameraY, wz - cameraZ);
            }

            if (clipKeys != null) {
                mesh.clipRebuildPending.addAll(clipKeys);
                PlacementMeshManager.requestPartialBuild(placement, mesh, clipKeys);
            }
        }
    }
}
