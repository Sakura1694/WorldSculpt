package com.worldsculpt.client;

import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.vertex.BufferBuilder;
import com.mojang.blaze3d.vertex.DefaultVertexFormat;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.Tesselator;
import com.mojang.blaze3d.vertex.VertexConsumer;
import com.mojang.blaze3d.vertex.VertexFormat;
import com.worldsculpt.common.BuilderCapabilities;
import com.worldsculpt.common.ConvexHullUtil;
import com.worldsculpt.common.DeformUtil;
import com.worldsculpt.common.GeometryParams;
import com.worldsculpt.common.ShatterUtil;
import com.worldsculpt.common.SplineUtil;
import com.worldsculpt.common.TransformUtil;
import com.worldsculpt.network.S2CDisplayStatePacket;
import com.worldsculpt.network.S2CPreviewDataPacket;
import net.minecraft.client.Camera;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.GameRenderer;
import net.minecraft.client.renderer.LevelRenderer;
import net.minecraft.client.renderer.LightTexture;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.RenderType;
import net.minecraft.client.renderer.Sheets;
import net.minecraft.client.renderer.block.BlockRenderDispatcher;
import net.minecraft.client.renderer.block.model.BakedQuad;
import net.minecraft.client.renderer.culling.Frustum;
import net.minecraft.client.renderer.texture.OverlayTexture;
import net.minecraft.client.resources.model.BakedModel;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.util.RandomSource;
import net.minecraft.world.entity.Display;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.item.BlockItem;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.LightLayer;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.Vec3;
import net.minecraftforge.client.event.RenderLevelStageEvent;
import net.minecraftforge.client.model.data.ModelData;
import org.joml.Matrix4f;
import org.joml.Vector3f;

import java.util.ArrayList;
import java.util.List;

/**
 * High-FPS 3D world renderer for WorldSculpt v2.0.0:
 * - Static GPU VBO (GhostMeshVbo) with 6-way solid-neighbor face culling for ALL 3D previews
 * - 16x16x16 Chunked GPU VBO (ChunkedProjectionVbo) with frustum culling & near-tex/far-shell LOD
 * - No-depth-write translucent overlay pass: world blocks occlude normally, wireframes NEVER self-occlude
 * - Display Entity hover highlight gated strictly to Display Workshop mode (clean immersion in normal play!)
 * - Mob-spawn Light Level Overlay (red = always spawnable, yellow = night spawnable)
 */
public final class WorldPreviewRenderer {
    private static final int[][] BOX_EDGES = {
            {0, 1}, {1, 2}, {2, 3}, {3, 0},
            {4, 5}, {5, 6}, {6, 7}, {7, 4},
            {0, 4}, {1, 5}, {2, 6}, {3, 7}
    };

    private record OverlayBox(float x0, float y0, float z0, float x1, float y1, float z1,
                              float r, float g, float b, float a) {}

    private record OverlayTri(float ax, float ay, float az, float bx, float by, float bz,
                              float cx, float cy, float cz, float r, float g, float b, float a) {}

    private WorldPreviewRenderer() {}

    public static void render(RenderLevelStageEvent event) {
        if (event.getStage() != RenderLevelStageEvent.Stage.AFTER_TRANSLUCENT_BLOCKS) return;

        Minecraft mc = Minecraft.getInstance();
        if (mc.player == null || mc.level == null) return;

        ClientState state = ClientState.get();
        ClientProjection proj = ClientProjection.get();
        boolean displayActive = state.isDisplayWorkshopActive();
        boolean hasAnyVisual = state.hasSelection || state.pos1 != null
                || state.toolMode != ClientState.ToolMode.NORMAL
                || state.caps.symmetryEnabled
                || state.placePreviewEnabled
                || state.caps.fluidInteract
                || state.caps.fullHitbox
                || state.lightOverlayEnabled
                || state.biomeOverlayEnabled
                || state.nearestProjectionTarget != null
                || (displayActive && (!state.collisionBoxes.isEmpty() || state.hasSelectedDisplays() || state.hoveredDisplayEntityId >= 0 || state.displayPreviewActive))
                || (proj.active && proj.visible);
        if (!hasAnyVisual) return;

        Camera camera = event.getCamera();
        Vec3 camPos = camera.getPosition();
        PoseStack poseStack = event.getPoseStack();
        Matrix4f projMat = event.getProjectionMatrix();
        Frustum frustum = event.getFrustum();
        MultiBufferSource.BufferSource buffers = mc.renderBuffers().bufferSource();

        List<OverlayBox> overlayBoxes = new ArrayList<>();
        List<OverlayTri> overlayTris = new ArrayList<>();

        poseStack.pushPose();
        poseStack.translate(-camPos.x, -camPos.y, -camPos.z);

        // 0. Always-on 3D Biome Boundary Overlay (v2.2.0 / fixed WORLD_SURFACE in v2.3.0)
        if (state.biomeOverlayEnabled) {
            renderBiomeBoundaries(poseStack, buffers, mc, overlayBoxes);
        }

        // 1. Multi-shape Selection visualization
        if (state.hasSelection || state.pos1 != null || state.toolMode == ClientState.ToolMode.SELECTION) {
            renderSelection(poseStack, buffers, state, overlayBoxes, overlayTris);
        }

        // 2. Blueprint / Cut-Move preview (GPU VBO!)
        if (state.toolMode == ClientState.ToolMode.BLUEPRINT) {
            if (state.randomStampActive) {
                renderRandomStampTarget(poseStack, buffers);
            } else if (state.clipboardPreview != null && state.clipboardPreview.hasData) {
                renderBlueprintPreview(poseStack, projMat, buffers, state, overlayBoxes);
            }
        }

        // 3. Live Preview (Geometry/Curve/Torus/Spline/Nature, Stack, Rotate Copies, 3D Deform, Extrude - GPU VBO!)
        if (state.toolMode == ClientState.ToolMode.LIVE_PREVIEW) {
            renderLivePreview(poseStack, projMat, buffers, state, overlayBoxes);
        }

        // 4. Terrain Brush & Shatter Tool 3D projection
        if (state.toolMode == ClientState.ToolMode.BRUSH) {
            renderBrushPreview(poseStack, buffers, state, overlayBoxes);
        }

        // 5. Symmetry Building 3D visual plane / arbitrary axis guide + unified live placement / fluid / full-hitbox preview
        if (state.caps.symmetryEnabled) {
            renderSymmetryGuide(poseStack, buffers, mc, state, overlayBoxes);
        }
        if (state.toolMode == ClientState.ToolMode.NORMAL
                && (state.caps.symmetryEnabled || state.placePreviewEnabled || state.caps.fluidInteract || state.caps.fullHitbox)) {
            renderNormalBuildPreviews(poseStack, buffers, mc, state, overlayBoxes);
        }

        // 6. Display Entity hover highlight, multi-select gizmos & 3D Copy/Cut-Move preview (gated to Display Workshop!)
        if (displayActive) {
            var wire = buffers.getBuffer(net.minecraft.client.renderer.RenderType.lines());
            for (var shape : com.worldsculpt.common.DisplayIndex.of(mc.level).append(List.of(), mc.player.getBoundingBox().inflate(96))) {
                var b = shape.bounds();
                if (frustum.isVisible(b)) drawWireBox(poseStack,wire,b.minX,b.minY,b.minZ,b.maxX,b.maxY,b.maxZ,.45f,1f,1f,.65f);
            }
            renderDisplayEntityVisuals(poseStack, buffers, mc, state, overlayBoxes);
        }

        // 7. Persistent Blueprint Projection 2.0 (16x16x16 Chunked GPU VBO + Zone/Phase/Validation!)
        if (proj.active && proj.visible) {
            renderBlueprintProjection(poseStack, projMat, frustum, camPos, buffers, mc, proj, overlayBoxes);
        }

        // 7.5 Nearest Projection Missing/Error Block Beacon Pointer (v2.3.0)
        if (state.nearestProjectionTarget != null) {
            if (System.currentTimeMillis() > state.nearestProjectionTargetUntilMs) {
                state.nearestProjectionTarget = null;
            } else {
                BlockPos tp = state.nearestProjectionTarget;
                VertexConsumer lines = buffers.getBuffer(RenderType.lines());
                float pulse = 0.65f + 0.35f * (float) Math.sin(System.currentTimeMillis() * 0.01);
                drawWireBox(poseStack, lines, tp.getX() - 0.03, tp.getY() - 0.03, tp.getZ() - 0.03,
                        tp.getX() + 1.03, tp.getY() + 1.03, tp.getZ() + 1.03, 1.0f, 0.90f, 0.15f, pulse);
                drawLine(poseStack, lines, tp.getX() + 0.5, tp.getY() + 1.0, tp.getZ() + 0.5,
                        tp.getX() + 0.5, tp.getY() + 28.0, tp.getZ() + 0.5, 1.0f, 0.92f, 0.25f, pulse);
                overlayBoxes.add(new OverlayBox(tp.getX() - 0.01f, tp.getY() - 0.01f, tp.getZ() - 0.01f,
                        tp.getX() + 1.01f, tp.getY() + 1.01f, tp.getZ() + 1.01f, 1.0f, 0.85f, 0.12f, 0.35f * pulse));
            }
        }

        // 8. Mob-Spawn Light Level Overlay
        if (state.lightOverlayEnabled) {
            renderLightLevelOverlay(poseStack, buffers, mc);
        }

        // Flush translucent non-depth-writing overlays FIRST (so they respect world depth, NEVER self-occlude, and lines stay 100% crisp on top!)
        if (!overlayBoxes.isEmpty() || !overlayTris.isEmpty()) {
            flushNoDepthWriteOverlays(poseStack, overlayBoxes, overlayTris);
        }

        poseStack.popPose();
        buffers.endBatch();
    }

    /**
     * Renders translucent fill boxes/triangles with depthTest=ON, depthWrite=OFF, cull=OFF.
     * Real world geometry occludes them properly, while front faces NEVER hide back faces or wireframe edges!
     */
    private static void flushNoDepthWriteOverlays(PoseStack ps, List<OverlayBox> boxes, List<OverlayTri> tris) {
        RenderSystem.enableBlend();
        RenderSystem.defaultBlendFunc();
        RenderSystem.enableDepthTest();
        RenderSystem.depthMask(false);
        RenderSystem.disableCull();
        RenderSystem.setShader(GameRenderer::getPositionColorShader);

        Tesselator tess = Tesselator.getInstance();
        BufferBuilder bb = tess.getBuilder();
        bb.begin(VertexFormat.Mode.QUADS, DefaultVertexFormat.POSITION_COLOR);
        Matrix4f mat = ps.last().pose();

        for (OverlayBox b : boxes) {
            emitShadedCube(mat, bb, b.x0, b.y0, b.z0, b.x1, b.y1, b.z1, b.r, b.g, b.b, b.a);
        }
        for (OverlayTri t : tris) {
            emitTriAsQuad(mat, bb, t.ax, t.ay, t.az, t.bx, t.by, t.bz, t.cx, t.cy, t.cz, t.r, t.g, t.b, t.a);
        }
        tess.end();

        RenderSystem.depthMask(true);
        RenderSystem.enableCull();
        RenderSystem.disableBlend();
    }

    // ==================== 1. MULTI-SHAPE SELECTION WIREFRAMES ====================

    private static void renderSelection(PoseStack poseStack, MultiBufferSource.BufferSource buffers, ClientState state,
                                        List<OverlayBox> overlayBoxes, List<OverlayTri> overlayTris) {
        VertexConsumer lines = buffers.getBuffer(RenderType.lines());

        // Magic Select (shape == 5): render EXACT exposed selected voxels, NEVER a giant cuboid AABB!
        if (state.selectionShape == 5) {
            if (state.magicSurfaceOrigin != null && !state.magicSurfaceRelBlocks.isEmpty()) {
                int ox = state.magicSurfaceOrigin.getX();
                int oy = state.magicSurfaceOrigin.getY();
                int oz = state.magicSurfaceOrigin.getZ();
                boolean drawEdges = state.magicSurfaceRelBlocks.size() <= 2_500;
                for (BlockPos rel : state.magicSurfaceRelBlocks) {
                    float x0 = ox + rel.getX() - 0.004f;
                    float y0 = oy + rel.getY() - 0.004f;
                    float z0 = oz + rel.getZ() - 0.004f;
                    float x1 = ox + rel.getX() + 1.004f;
                    float y1 = oy + rel.getY() + 1.004f;
                    float z1 = oz + rel.getZ() + 1.004f;
                    overlayBoxes.add(new OverlayBox(x0, y0, z0, x1, y1, z1, 0.92f, 0.36f, 1.0f, 0.22f));
                    if (drawEdges) {
                        drawWireBox(poseStack, lines, x0, y0, z0, x1, y1, z1, 0.98f, 0.52f, 1.0f, 0.72f);
                    }
                }
            }
            return;
        }

        // Real 3D Convex Hull (shape == 2)
        if (state.selectionShape == 2) {
            if (!state.selExtraPoints.isEmpty()) {
                for (int i = 0; i < state.selExtraPoints.size(); i++) {
                    BlockPos v = state.selExtraPoints.get(i);
                    float r = (i == 0) ? 0.25f : 1.0f;
                    float g = (i == 0) ? 1.0f : 0.85f;
                    float b = (i == 0) ? 0.35f : 0.22f;
                    drawWireBox(poseStack, lines, v.getX() - 0.01, v.getY() - 0.01, v.getZ() - 0.01,
                            v.getX() + 1.01, v.getY() + 1.01, v.getZ() + 1.01, r, g, b, 0.95f);
                }
                ConvexHullUtil.HullData hull = ConvexHullUtil.compute(state.selExtraPoints);
                for (ConvexHullUtil.HullEdge e : hull.edges) {
                    drawLine(poseStack, lines,
                            e.a().getX() + 0.5, e.a().getY() + 0.5, e.a().getZ() + 0.5,
                            e.b().getX() + 0.5, e.b().getY() + 0.5, e.b().getZ() + 0.5,
                            0.30f, 0.96f, 1.0f, 0.95f);
                }
                for (ConvexHullUtil.HullFace f : hull.faces) {
                    overlayTris.add(new OverlayTri(
                            f.a().getX() + 0.5f, f.a().getY() + 0.5f, f.a().getZ() + 0.5f,
                            f.b().getX() + 0.5f, f.b().getY() + 0.5f, f.b().getZ() + 0.5f,
                            f.c().getX() + 0.5f, f.c().getY() + 0.5f, f.c().getZ() + 0.5f,
                            0.25f, 0.90f, 1.0f, 0.12f));
                }
            }
            return;
        }

        if (state.pos1 != null) {
            drawWireBox(poseStack, lines,
                    state.pos1.getX() - 0.005, state.pos1.getY() - 0.005, state.pos1.getZ() - 0.005,
                    state.pos1.getX() + 1.005, state.pos1.getY() + 1.005, state.pos1.getZ() + 1.005,
                    0.2f, 1.0f, 0.35f, 0.95f);
        }
        if (state.pos2 != null) {
            drawWireBox(poseStack, lines,
                    state.pos2.getX() - 0.005, state.pos2.getY() - 0.005, state.pos2.getZ() - 0.005,
                    state.pos2.getX() + 1.005, state.pos2.getY() + 1.005, state.pos2.getZ() + 1.005,
                    1.0f, 0.55f, 0.15f, 0.95f);
        }

        // Poly2D vertices & prism edges
        if (state.selectionShape == 1 && !state.selExtraPoints.isEmpty()) {
            double yMin = state.selMin != null ? state.selMin.getY() : state.selExtraPoints.get(0).getY();
            double yMax = state.selMax != null ? state.selMax.getY() + 1.0 : yMin + 1.0;
            int n = state.selExtraPoints.size();
            for (int i = 0; i < n; i++) {
                BlockPos a = state.selExtraPoints.get(i);
                BlockPos b = state.selExtraPoints.get((i + 1) % n);
                double ax = a.getX() + 0.5, az = a.getZ() + 0.5;
                double bx = b.getX() + 0.5, bz = b.getZ() + 0.5;
                drawLine(poseStack, lines, ax, yMin, az, ax, yMax, az, 0.3f, 0.95f, 1.0f, 0.95f);
                if (n > 1) {
                    drawLine(poseStack, lines, ax, yMin, az, bx, yMin, bz, 0.3f, 0.95f, 1.0f, 0.95f);
                    drawLine(poseStack, lines, ax, yMax, az, bx, yMax, bz, 0.3f, 0.95f, 1.0f, 0.95f);
                }
            }
            return;
        }

        if (!state.hasSelection || state.selMin == null || state.selMax == null) return;

        double minX = state.selMin.getX() - 0.002;
        double minY = state.selMin.getY() - 0.002;
        double minZ = state.selMin.getZ() - 0.002;
        double maxX = state.selMax.getX() + 1.002;
        double maxY = state.selMax.getY() + 1.002;
        double maxZ = state.selMax.getZ() + 1.002;

        // Ellipsoid selection rings
        if (state.selectionShape == 3) {
            double cx = (minX + maxX) * 0.5, cy = (minY + maxY) * 0.5, cz = (minZ + maxZ) * 0.5;
            double rx = (maxX - minX) * 0.5, ry = (maxY - minY) * 0.5, rz = (maxZ - minZ) * 0.5;
            drawHorizontalEllipse(poseStack, lines, cx, cy, cz, rx, rz, 36, 0.25f, 0.95f, 1.0f, 0.95f);
            drawVerticalEllipseXY(poseStack, lines, cx, cy, cz, rx, ry, 36, 0.25f, 0.95f, 1.0f, 0.85f);
            drawVerticalEllipseZY(poseStack, lines, cx, cy, cz, rz, ry, 36, 0.25f, 0.95f, 1.0f, 0.85f);
            return;
        }

        // Cylinder selection rings
        if (state.selectionShape == 4) {
            double cx = (minX + maxX) * 0.5, cz = (minZ + maxZ) * 0.5;
            double rx = (maxX - minX) * 0.5, rz = (maxZ - minZ) * 0.5;
            drawHorizontalEllipse(poseStack, lines, cx, minY, cz, rx, rz, 36, 0.25f, 0.95f, 1.0f, 0.95f);
            drawHorizontalEllipse(poseStack, lines, cx, maxY, cz, rx, rz, 36, 0.25f, 0.95f, 1.0f, 0.95f);
            for (int i = 0; i < 8; i++) {
                double ang = Math.PI * 2.0 * i / 8.0;
                double px = cx + Math.cos(ang) * rx, pz = cz + Math.sin(ang) * rz;
                drawLine(poseStack, lines, px, minY, pz, px, maxY, pz, 0.25f, 0.9f, 1.0f, 0.78f);
            }
            return;
        }

        // Cuboid bounding box + adaptive LOD grid (all 6 faces always visible, never self-occluded!)
        drawWireBox(poseStack, lines, minX, minY, minZ, maxX, maxY, maxZ, 0.28f, 0.95f, 1.0f, 0.98f);

        int sizeX = state.selMax.getX() - state.selMin.getX() + 1;
        int sizeY = state.selMax.getY() - state.selMin.getY() + 1;
        int sizeZ = state.selMax.getZ() - state.selMin.getZ() + 1;
        int maxDim = Math.max(sizeX, Math.max(sizeY, sizeZ));
        int gridStep = maxDim <= 32 ? 1 : (maxDim <= 128 ? 8 : 0);

        if (gridStep > 0) {
            float gr = 0.25f, gg = 0.88f, gb = 1.0f, ga = 0.34f;
            for (int x = gridStep; x < sizeX; x += gridStep) {
                double wx = state.selMin.getX() + x;
                drawLine(poseStack, lines, wx, minY, minZ, wx, maxY, minZ, gr, gg, gb, ga);
                drawLine(poseStack, lines, wx, minY, maxZ, wx, maxY, maxZ, gr, gg, gb, ga);
                drawLine(poseStack, lines, wx, minY, minZ, wx, minY, maxZ, gr, gg, gb, ga);
                drawLine(poseStack, lines, wx, maxY, minZ, wx, maxY, maxZ, gr, gg, gb, ga);
            }
            for (int z = gridStep; z < sizeZ; z += gridStep) {
                double wz = state.selMin.getZ() + z;
                drawLine(poseStack, lines, minX, minY, wz, minX, maxY, wz, gr, gg, gb, ga);
                drawLine(poseStack, lines, maxX, minY, wz, maxX, maxY, wz, gr, gg, gb, ga);
                drawLine(poseStack, lines, minX, minY, wz, maxX, minY, wz, gr, gg, gb, ga);
                drawLine(poseStack, lines, minX, maxY, wz, maxX, maxY, wz, gr, gg, gb, ga);
            }
            for (int y = gridStep; y < sizeY; y += gridStep) {
                double wy = state.selMin.getY() + y;
                drawLine(poseStack, lines, minX, wy, minZ, maxX, wy, minZ, gr, gg, gb, ga);
                drawLine(poseStack, lines, minX, wy, maxZ, maxX, wy, maxZ, gr, gg, gb, ga);
                drawLine(poseStack, lines, minX, wy, minZ, minX, wy, maxZ, gr, gg, gb, ga);
                drawLine(poseStack, lines, maxX, wy, minZ, maxX, wy, maxZ, gr, gg, gb, ga);
            }
        }

        // Subtle translucent tint WITHOUT depth write -> zero self-occlusion!
        overlayBoxes.add(new OverlayBox((float) minX, (float) minY, (float) minZ,
                (float) maxX, (float) maxY, (float) maxZ, 0.25f, 0.92f, 1.0f, 0.055f));
    }

    // ==================== 2. BLUEPRINT PASTE & CUT-MOVE PREVIEW ====================

    private static void renderRandomStampTarget(PoseStack ps, MultiBufferSource.BufferSource buffers) {
        BlockHitResult hit = ClientState.raytraceBlock(48.0);
        if (hit == null) return;
        BlockPos p = hit.getBlockPos().relative(hit.getDirection());
        VertexConsumer lines = buffers.getBuffer(RenderType.lines());
        drawWireBox(ps, lines, p.getX(), p.getY(), p.getZ(), p.getX() + 1, p.getY() + 1, p.getZ() + 1, 0.35f, 1.0f, 0.55f, 0.95f);
        drawHorizontalEllipse(ps, lines, p.getX() + 0.5, p.getY() + 0.05, p.getZ() + 0.5, 2.5, 2.5, 24, 0.35f, 1.0f, 0.55f, 0.7f);
    }

    private static void renderBlueprintPreview(PoseStack ps, Matrix4f projMat, MultiBufferSource.BufferSource buffers, ClientState state,
                                               List<OverlayBox> overlayBoxes) {
        int q = PaletteStorage.get().previewQuality; // 0=纹理+外框, 1=仅真纹理, 2=仅外框, 3=关闭
        if (q == 3) return;
        boolean showWire = (q == 0 || q == 2);
        boolean showTex  = (q == 0 || q == 1);

        S2CPreviewDataPacket cp = state.clipboardPreview;
        BlockPos target = state.getCurrentPasteTarget();
        BlockPos size = TransformUtil.computeTransformedSize(cp.sizeX, cp.sizeY, cp.sizeZ, state.pasteRotY);
        BlockPos minCornerT = TransformUtil.computeMinTransformedCorner(cp.sizeX, cp.sizeY, cp.sizeZ,
                state.pasteRotY, state.pasteFlipX, state.pasteFlipZ);
        BlockPos tAnchor = state.getTransformedAnchor();

        int boxOriginX = target.getX() + (minCornerT.getX() - tAnchor.getX());
        int boxOriginY = target.getY() + (minCornerT.getY() - tAnchor.getY());
        int boxOriginZ = target.getZ() + (minCornerT.getZ() - tAnchor.getZ());

        double minX = boxOriginX - 0.005, minY = boxOriginY - 0.005, minZ = boxOriginZ - 0.005;
        double maxX = boxOriginX + size.getX() + 0.005, maxY = boxOriginY + size.getY() + 0.005, maxZ = boxOriginZ + size.getZ() + 0.005;

        VertexConsumer lines = buffers.getBuffer(RenderType.lines());
        if (state.isMovePreview && cp.sourceMin != null) {
            drawWireBox(ps, lines, cp.sourceMin.getX(), cp.sourceMin.getY(), cp.sourceMin.getZ(),
                    cp.sourceMin.getX() + cp.sizeX, cp.sourceMin.getY() + cp.sizeY, cp.sourceMin.getZ() + cp.sizeZ,
                    1.0f, 0.38f, 0.30f, 0.85f);
        }

        if (showWire) {
            if (state.pasteLocked) {
                drawWireBox(ps, lines, minX, minY, minZ, maxX, maxY, maxZ, 1.0f, 0.85f, 0.2f, 0.92f);
            } else {
                drawWireBox(ps, lines, minX, minY, minZ, maxX, maxY, maxZ, 0.35f, 0.95f, 1.0f, 0.88f);
            }
            if (q == 2 || cp.detailLevel == S2CPreviewDataPacket.DETAIL_BOX_ONLY) {
                overlayBoxes.add(new OverlayBox((float) minX, (float) minY, (float) minZ,
                        (float) maxX, (float) maxY, (float) maxZ, 0.30f, 0.82f, 1.0f, 0.10f));
            }
        }

        drawAnchorCube(ps, lines, target);

        double cx = (minX + maxX) * 0.5, cy = minY + 0.15, cz = (minZ + maxZ) * 0.5;
        BlockPos fwd = TransformUtil.apply(0, 0, -1, state.pasteRotY, state.pasteFlipX, state.pasteFlipZ);
        double arrowLen = Math.max(1.5, Math.min(8.0, Math.min(size.getX(), size.getZ()) * 0.4));
        drawLine(ps, lines, cx, cy, cz, cx + fwd.getX() * arrowLen, cy, cz + fwd.getZ() * arrowLen, 1.0f, 0.95f, 0.3f, 0.9f);

        if (showTex && cp.detailLevel != S2CPreviewDataPacket.DETAIL_BOX_ONLY) {
            GhostMeshVbo.renderBlueprintMesh(ps, projMat, state.getBlueprintGhostMesh(),
                    target.getX(), target.getY(), target.getZ(),
                    state.pasteLocked ? 0.64f : 0.55f);
        }
    }

    // ==================== 3. UNIVERSAL LIVE PREVIEW (GEOMETRY, CURVE, SPLINE, NATURE, DEFORM, ARRAY, STACK, EXTRUDE) ====================

    private static void renderLivePreview(PoseStack ps, Matrix4f projMat, MultiBufferSource.BufferSource buffers, ClientState state,
                                          List<OverlayBox> overlayBoxes) {
        int q = PaletteStorage.get().previewQuality; // 0=纹理+外框, 1=仅真纹理, 2=仅外框, 3=关闭
        if (q == 3) return;
        boolean showWire = (q == 0 || q == 2);
        boolean showTex  = (q == 0 || q == 1);

        VertexConsumer lines = buffers.getBuffer(RenderType.lines());

        if (state.liveSubMode == ClientState.LiveSubMode.ROTATE_COPIES && state.selMin != null && state.selMax != null) {
            BlockPos pivot = state.getEffectiveRotatePivot();
            double px = pivot.getX() + 0.5, py = pivot.getY() + 0.2, pz = pivot.getZ() + 0.5;
            int sx = state.selMax.getX() - state.selMin.getX() + 1;
            int sy = state.selMax.getY() - state.selMin.getY() + 1;
            int sz = state.selMax.getZ() - state.selMin.getZ() + 1;
            double srcCx = state.selMin.getX() + sx * 0.5;
            double srcCz = state.selMin.getZ() + sz * 0.5;
            double radius = Math.hypot(srcCx - px, srcCz - pz);

            drawAnchorCube(ps, lines, pivot);
            if (radius > 0.5) {
                drawHorizontalEllipse(ps, lines, px, py, pz, radius, radius, 64, 0.30f, 1.0f, 0.55f, 0.85f);
                drawLine(ps, lines, px, py, pz, srcCx, py, srcCz, 1.0f, 0.92f, 0.25f, 0.88f);
            }

            if (showWire) {
                overlayBoxes.add(new OverlayBox(state.selMin.getX(), state.selMin.getY(), state.selMin.getZ(),
                        state.selMax.getX() + 1, state.selMax.getY() + 1, state.selMax.getZ() + 1,
                        0.95f, 0.32f, 0.28f, 0.16f));
                drawWireBox(ps, lines, state.selMin.getX(), state.selMin.getY(), state.selMin.getZ(),
                        state.selMax.getX() + 1, state.selMax.getY() + 1, state.selMax.getZ() + 1,
                        1.0f, 0.88f, 0.28f, 0.92f);

                state.deformParams.pivotPos = pivot;
                List<double[][]> obbs = DeformUtil.computeRotateCopyOBBs(state.selMin, sx, sy, sz, state.deformParams);
                for (double[][] corners : obbs) {
                    drawOBBWireframe(ps, lines, corners, 0.45f, 0.96f, 1.0f, 0.92f);
                }
            }
        } else if (state.liveSubMode == ClientState.LiveSubMode.STACK && state.selMin != null && state.selMax != null) {
            if (showWire) {
                int sx = state.selMax.getX() - state.selMin.getX() + 1;
                int sy = state.selMax.getY() - state.selMin.getY() + 1;
                int sz = state.selMax.getZ() - state.selMin.getZ() + 1;
                Direction dir = state.getEffectiveStackDirection();
                int stepX = dir.getStepX() * sx, stepY = dir.getStepY() * sy, stepZ = dir.getStepZ() * sz;
                for (int c = 1; c <= Math.min(32, state.stackCount); c++) {
                    double bx0 = state.selMin.getX() + stepX * c;
                    double by0 = state.selMin.getY() + stepY * c;
                    double bz0 = state.selMin.getZ() + stepZ * c;
                    drawWireBox(ps, lines, bx0, by0, bz0, bx0 + sx, by0 + sy, bz0 + sz, 0.40f, 0.95f, 1.0f, 0.90f);
                }
            }
        } else if (state.liveSubMode == ClientState.LiveSubMode.DEFORM && state.selMin != null && state.selMax != null) {
            if (showWire) {
                int sx = state.selMax.getX() - state.selMin.getX() + 1;
                int sy = state.selMax.getY() - state.selMin.getY() + 1;
                int sz = state.selMax.getZ() - state.selMin.getZ() + 1;
                // Subtle reference tint on original selection box
                overlayBoxes.add(new OverlayBox(state.selMin.getX(), state.selMin.getY(), state.selMin.getZ(),
                        state.selMax.getX() + 1, state.selMax.getY() + 1, state.selMax.getZ() + 1,
                        0.68f, 0.50f, 0.90f, 0.14f));
                drawWireBox(ps, lines, state.selMin.getX(), state.selMin.getY(), state.selMin.getZ(),
                        state.selMax.getX() + 1, state.selMax.getY() + 1, state.selMax.getZ() + 1,
                        1.0f, 0.84f, 0.30f, 0.45f);
                // Crisp curved/twisted 12-edge deformed cyan wireframe!
                List<double[][]> edges = DeformUtil.computeDeformedWireframeEdges(state.selMin, sx, sy, sz, state.deformParams);
                for (double[][] poly : edges) {
                    for (int i = 1; i < poly.length; i++) {
                        drawLine(ps, lines,
                                poly[i - 1][0], poly[i - 1][1], poly[i - 1][2],
                                poly[i][0], poly[i][1], poly[i][2],
                                0.45f, 0.98f, 1.0f, 0.96f);
                    }
                }
            }
        } else if (state.liveSubMode == ClientState.LiveSubMode.GEOMETRY) {
            BlockPos curPos = state.getCurrentGeoOrigin();
            if (state.geoParams.shapeType == GeometryParams.SHAPE_LINE_CURVE) {
                drawWireBox(ps, lines, curPos.getX() - 0.01, curPos.getY() - 0.01, curPos.getZ() - 0.01,
                        curPos.getX() + 1.01, curPos.getY() + 1.01, curPos.getZ() + 1.01,
                        1.0f, 0.60f, 0.18f, 0.96f);
                if (state.geoCurveHasStart) {
                    BlockPos st = state.geoCurveStart;
                    drawWireBox(ps, lines, st.getX() - 0.01, st.getY() - 0.01, st.getZ() - 0.01,
                            st.getX() + 1.01, st.getY() + 1.01, st.getZ() + 1.01,
                            0.25f, 1.0f, 0.42f, 0.98f);
                    drawCurveGuideLine(ps, lines, st, curPos, state.geoParams);
                }
            } else {
                drawAnchorCube(ps, lines, curPos);
                if (showWire && state.geoParams.shapeType == GeometryParams.SHAPE_TORUS) {
                    drawTorusGuideRings(ps, lines, curPos, state.geoParams);
                }
            }
        } else if (state.liveSubMode == ClientState.LiveSubMode.SPLINE) {
            // Draw multi-point Catmull-Rom control anchors & live curve polyline
            List<BlockPos> pts = new ArrayList<>(state.splinePoints);
            BlockPos aim = state.getCurrentGeoOrigin();
            drawWireBox(ps, lines, aim.getX() - 0.01, aim.getY() - 0.01, aim.getZ() - 0.01,
                    aim.getX() + 1.01, aim.getY() + 1.01, aim.getZ() + 1.01, 1.0f, 0.62f, 0.18f, 0.96f);
            for (int i = 0; i < pts.size(); i++) {
                BlockPos cp = pts.get(i);
                float r = (i == 0) ? 0.25f : 0.35f;
                float g = (i == 0) ? 1.0f : 0.92f;
                float b = (i == 0) ? 0.45f : 1.0f;
                drawWireBox(ps, lines, cp.getX() - 0.01, cp.getY() - 0.01, cp.getZ() - 0.01,
                        cp.getX() + 1.01, cp.getY() + 1.01, cp.getZ() + 1.01, r, g, b, 0.98f);
            }
            if (pts.isEmpty() || !pts.get(pts.size() - 1).equals(aim)) pts.add(aim);
            if (pts.size() >= 2) {
                List<SplineUtil.SamplePoint> samples = SplineUtil.sampleSpline(pts, 0.75);
                for (int i = 1; i < samples.size(); i++) {
                    SplineUtil.SamplePoint a = samples.get(i - 1);
                    SplineUtil.SamplePoint b = samples.get(i);
                    drawLine(ps, lines, a.x(), a.y() + 0.5, a.z(), b.x(), b.y() + 0.5, b.z(), 0.32f, 0.96f, 1.0f, 0.95f);
                }
            }
        } else if (state.liveSubMode == ClientState.LiveSubMode.NATURE) {
            drawAnchorCube(ps, lines, state.getCurrentGeoOrigin());
        }

        ClientState.GhostMesh mesh = state.getLiveGhostMesh();

        boolean hasCustomPerCopyWire = (state.liveSubMode == ClientState.LiveSubMode.ROTATE_COPIES
                || state.liveSubMode == ClientState.LiveSubMode.STACK
                || state.liveSubMode == ClientState.LiveSubMode.DEFORM);
        if (showWire && !hasCustomPerCopyWire && mesh.minBound != null && mesh.maxBound != null) {
            boolean isCarveExtrude = (state.liveSubMode == ClientState.LiveSubMode.EXTRUDE && state.extrudeDepth < 0);
            float wr = isCarveExtrude ? 1.0f : 0.40f;
            float wg = isCarveExtrude ? 0.35f : 0.96f;
            float wb = isCarveExtrude ? 0.32f : 1.0f;
            drawWireBox(ps, lines,
                    mesh.minBound.getX() - 0.005, mesh.minBound.getY() - 0.005, mesh.minBound.getZ() - 0.005,
                    mesh.maxBound.getX() + 1.005, mesh.maxBound.getY() + 1.005, mesh.maxBound.getZ() + 1.005,
                    wr, wg, wb, 0.92f);
            if (q == 2 || mesh.detailLevel == S2CPreviewDataPacket.DETAIL_BOX_ONLY || isCarveExtrude) {
                overlayBoxes.add(new OverlayBox(mesh.minBound.getX(), mesh.minBound.getY(), mesh.minBound.getZ(),
                        mesh.maxBound.getX() + 1, mesh.maxBound.getY() + 1, mesh.maxBound.getZ() + 1,
                        wr, wg, wb, isCarveExtrude ? 0.16f : 0.10f));
            }
        }

        if (showTex) {
            GhostMeshVbo.renderLiveMesh(ps, projMat, mesh, 0, 0, 0, 0.58f);
        }
    }

    private static void drawCurveGuideLine(PoseStack ps, VertexConsumer lines, BlockPos start, BlockPos end, GeometryParams gp) {
        double x0 = start.getX() + 0.5, y0 = start.getY() + 0.5, z0 = start.getZ() + 0.5;
        double x1 = end.getX() + 0.5, y1 = end.getY() + 0.5, z1 = end.getZ() + 0.5;
        double cx = (x0 + x1) * 0.5, cy = (y0 + y1) * 0.5 + gp.curveArchHeight * 2.0, cz = (z0 + z1) * 0.5;
        int segs = 32;
        double px = x0, py = y0, pz = z0;
        for (int i = 1; i <= segs; i++) {
            double t = (double) i / segs;
            double nx, ny, nz;
            if (gp.curveType == GeometryParams.CURVE_LINE) {
                nx = x0 + (x1 - x0) * t;
                ny = y0 + (y1 - y0) * t;
                nz = z0 + (z1 - z0) * t;
            } else if (gp.curveType == GeometryParams.CURVE_CATENARY) {
                nx = x0 + (x1 - x0) * t;
                nz = z0 + (z1 - z0) * t;
                ny = y0 + (y1 - y0) * t - Math.abs(gp.curveArchHeight) * (4.0 * t * (1.0 - t));
            } else {
                double inv = 1.0 - t;
                nx = inv * inv * x0 + 2 * inv * t * cx + t * t * x1;
                ny = inv * inv * y0 + 2 * inv * t * cy + t * t * y1;
                nz = inv * inv * z0 + 2 * inv * t * cz + t * t * z1;
            }
            drawLine(ps, lines, px, py, pz, nx, ny, nz, 0.35f, 0.98f, 1.0f, 0.95f);
            px = nx; py = ny; pz = nz;
        }
    }

    private static void drawTorusGuideRings(PoseStack ps, VertexConsumer lines, BlockPos origin, GeometryParams gp) {
        double cx = origin.getX() + 0.5, cy = origin.getY() + 0.5, cz = origin.getZ() + 0.5;
        double rOuter = gp.torusMajorRadius + gp.torusMinorRadius + 0.5;
        double rInner = Math.max(0.5, gp.torusMajorRadius - gp.torusMinorRadius - 0.5);
        if (gp.axis == 1) {
            drawVerticalEllipseZY(ps, lines, cx, cy, cz, rOuter, rOuter, 48, 0.40f, 0.95f, 1.0f, 0.85f);
            drawVerticalEllipseZY(ps, lines, cx, cy, cz, rInner, rInner, 36, 0.40f, 0.95f, 1.0f, 0.60f);
        } else if (gp.axis == 2) {
            drawVerticalEllipseXY(ps, lines, cx, cy, cz, rOuter, rOuter, 48, 0.40f, 0.95f, 1.0f, 0.85f);
            drawVerticalEllipseXY(ps, lines, cx, cy, cz, rInner, rInner, 36, 0.40f, 0.95f, 1.0f, 0.60f);
        } else {
            drawHorizontalEllipse(ps, lines, cx, cy, cz, rOuter, rOuter, 48, 0.40f, 0.95f, 1.0f, 0.85f);
            drawHorizontalEllipse(ps, lines, cx, cy, cz, rInner, rInner, 36, 0.40f, 0.95f, 1.0f, 0.60f);
        }
    }

    // ==================== 4. TERRAIN BRUSH & SHATTER PROJECTION ====================

    private static void renderBrushPreview(PoseStack ps, MultiBufferSource.BufferSource buffers, ClientState state,
                                           List<OverlayBox> overlayBoxes) {
        if (PaletteStorage.get().previewQuality == 3) return;
        BlockHitResult hit = ClientState.raytraceBlock(72.0);
        if (hit == null) return;
        BlockPos center = hit.getBlockPos();
        double cx = center.getX() + 0.5, cy = center.getY() + 0.5, cz = center.getZ() + 0.5;
        double r = state.brushRadius + 0.5;

        VertexConsumer lines = buffers.getBuffer(RenderType.lines());

        if (state.brushType == ClientState.BRUSH_BIOME && PaletteStorage.get().shape==0) {
            drawWireBox(ps, lines, center.getX() - 0.01, center.getY() - 0.01, center.getZ() - 0.01,
                    center.getX() + 1.01, center.getY() + 1.01, center.getZ() + 1.01, 0.35f, 1.0f, 0.78f, 0.95f);
            if (state.biomeBrush3D) {
                drawHorizontalEllipse(ps, lines, cx, cy, cz, r, r, 36, 0.25f, 0.96f, 0.72f, 0.95f);
                drawVerticalEllipseXY(ps, lines, cx, cy, cz, r, r, 36, 0.25f, 0.96f, 0.72f, 0.78f);
                drawVerticalEllipseZY(ps, lines, cx, cy, cz, r, r, 36, 0.25f, 0.96f, 0.72f, 0.78f);
            } else {
                drawHorizontalEllipse(ps, lines, cx, cy, cz, r, r, 40, 0.25f, 0.96f, 0.72f, 0.95f);
                drawHorizontalEllipse(ps, lines, cx, cy + 8.0, cz, r, r, 32, 0.25f, 0.96f, 0.72f, 0.55f);
                drawHorizontalEllipse(ps, lines, cx, cy - 4.0, cz, r, r, 32, 0.25f, 0.96f, 0.72f, 0.45f);
                for (int k = 0; k < 4; k++) {
                    double ang = k * Math.PI * 0.5;
                    double px = cx + Math.cos(ang) * r;
                    double pz = cz + Math.sin(ang) * r;
                    drawLine(ps, lines, px, cy - 6.0, pz, px, cy + 12.0, pz, 0.25f, 0.96f, 0.72f, 0.65f);
                }
            }
            return;
        }

        if (state.brushType == ClientState.BRUSH_SHATTER) {
            if (state.shatterParams.shape == ShatterUtil.SHAPE_CUBE) {
                double x0 = center.getX() - state.brushRadius, y0 = center.getY() - state.brushRadius, z0 = center.getZ() - state.brushRadius;
                double x1 = center.getX() + state.brushRadius + 1, y1 = center.getY() + state.brushRadius + 1, z1 = center.getZ() + state.brushRadius + 1;
                drawWireBox(ps, lines, x0, y0, z0, x1, y1, z1, 1.0f, 0.35f, 0.35f, 0.95f);
                overlayBoxes.add(new OverlayBox((float) x0, (float) y0, (float) z0, (float) x1, (float) y1, (float) z1,
                        0.95f, 0.28f, 0.28f, 0.20f));
            } else {
                drawHorizontalEllipse(ps, lines, cx, cy, cz, r, r, 36, 1.0f, 0.35f, 0.35f, 0.95f);
                drawVerticalEllipseXY(ps, lines, cx, cy, cz, r, r, 36, 1.0f, 0.35f, 0.35f, 0.85f);
                drawVerticalEllipseZY(ps, lines, cx, cy, cz, r, r, 36, 1.0f, 0.35f, 0.35f, 0.85f);
                int rad = Math.min(12, state.brushRadius);
                double rSq = (rad + 0.35) * (rad + 0.35);
                for (int dy = -rad; dy <= rad; dy++) {
                    double sliceR = Math.sqrt(Math.max(0.0, rSq - dy * dy));
                    int ir = (int) Math.floor(sliceR);
                    if (ir <= 0) continue;
                    float y0 = center.getY() + dy, y1 = y0 + 1.0f;
                    float x0 = center.getX() - ir, x1 = center.getX() + ir + 1.0f;
                    float z0 = center.getZ() - ir, z1 = center.getZ() + ir + 1.0f;
                    overlayBoxes.add(new OverlayBox(x0, y0, z0, x1, y1, z1, 0.95f, 0.28f, 0.28f, 0.11f));
                }
            }
            return;
        }

        float cr = 0.25f, cg = 0.95f, cb = 0.55f;
        switch (state.brushType) {
            case 1 -> { cr = 0.30f; cg = 0.78f; cb = 1.0f; }
            case 2 -> { cr = 1.0f; cg = 0.78f; cb = 0.20f; }
            case 3 -> { cr = 0.35f; cg = 1.0f; cb = 0.35f; }
            case 4 -> { cr = 1.0f; cg = 0.42f; cb = 0.35f; }
            case 5 -> { cr = 0.85f; cg = 0.68f; cb = 0.40f; }
            case 6 -> { cr = 0.45f; cg = 0.88f; cb = 1.0f; }
            case 7, 8 -> { cr = 0.85f; cg = 0.45f; cb = 1.0f; }
            case 9 -> { cr = 0.72f; cg = 0.76f; cb = 0.82f; }
            case 10 -> { cr = 0.20f; cg = 0.62f; cb = 1.0f; }
            case 11 -> { cr = 0.55f; cg = 1.0f; cb = 0.45f; }
        }

        drawWireBox(ps, lines, center.getX() - 0.01, center.getY() - 0.01, center.getZ() - 0.01,
                center.getX() + 1.01, center.getY() + 1.01, center.getZ() + 1.01, 1f, 1f, 1f, 0.9f);

        var prefs=PaletteStorage.get();
        if (state.brushType==10) {
            var start=center.relative(hit.getDirection());
            drawHorizontalEllipse(ps,lines,start.getX()+.5,start.getY()+1,start.getZ()+.5,r,r,48,cr,cg,cb,.9f);
            drawHorizontalEllipse(ps,lines,start.getX()+.5,start.getY()+1-prefs.floodDepth,start.getZ()+.5,r,r,48,cr,cg,cb,.4f);
            return;
        }
        if (prefs.shape!=0) {
            int size=state.brushRadius;
            var brush=new com.worldsculpt.common.BrushShape(prefs.shape,center.getX(),center.getZ(),size);
            for(int i=-size;i<=size;i++) for(int j=-size;j<=size;j++) {
                if (!brush.contains(i,0,j)) continue;
                double x=cx+i-.5,z=cz+j-.5;
                if (!brush.contains(i-1,0,j)) drawLine(ps,lines,x,cy,z,x,cy,z+1,cr,cg,cb,.95f);
                if (!brush.contains(i+1,0,j)) drawLine(ps,lines,x+1,cy,z,x+1,cy,z+1,cr,cg,cb,.95f);
                if (!brush.contains(i,0,j-1)) drawLine(ps,lines,x,cy,z,x+1,cy,z,cr,cg,cb,.95f);
                if (!brush.contains(i,0,j+1)) drawLine(ps,lines,x,cy,z+1,x+1,cy,z+1,cr,cg,cb,.95f);
            }
            return;
        }
        if (state.brushType == 1 || state.brushType == 3 || state.brushType == 4 || state.brushType == 6 || state.brushType == 11) {
            drawHorizontalEllipse(ps, lines, cx, cy, cz, r, r, 36, cr, cg, cb, 0.92f);
            drawHorizontalEllipse(ps, lines, cx, cy + 1.0, cz, r * 0.5, r * 0.5, 24, cr, cg, cb, 0.45f);
        } else {
            drawHorizontalEllipse(ps, lines, cx, cy, cz, r, r, 36, cr, cg, cb, 0.92f);
            drawVerticalEllipseXY(ps, lines, cx, cy, cz, r, r, 36, cr, cg, cb, 0.72f);
            drawVerticalEllipseZY(ps, lines, cx, cy, cz, r, r, 36, cr, cg, cb, 0.72f);
        }
    }

    private record Seam(int x,int y,int z,int dx,int dy,int dz) {}
    private static final List<Seam> seams=new ArrayList<>();
    private static final java.util.Map<BlockPos,net.minecraft.world.level.biome.Biome> samples=new java.util.HashMap<>();
    private static BlockPos lastQuart;
    private static int lastRadius;
    private static long refreshAt;

    public static void invalidateBiomes() {
        samples.clear();
        seams.clear();
        lastQuart=null;
    }

    private static void renderBiomeBoundaries(PoseStack ps, MultiBufferSource.BufferSource buffers,
                                              Minecraft mc, List<OverlayBox> overlayBoxes) {
        var level=mc.level;
        var center=mc.player.blockPosition();
        var q=new BlockPos(center.getX()>>2,center.getY()>>2,center.getZ()>>2);
        int r=Math.max(8,Math.min(24,PaletteStorage.get().biomeRadius/4));
        long now=level.getGameTime();
        if (now>=refreshAt) { invalidateBiomes(); refreshAt=now+40; }
        if (!q.equals(lastQuart) || r!=lastRadius) {
            lastQuart=q;
            lastRadius=r;
            samples.keySet().removeIf(p -> Math.abs(p.getX()-q.getX())>r+1 ||
                    Math.abs(p.getZ()-q.getZ())>r+1 || Math.abs(p.getY()-q.getY())>5);
            seams.clear();
            for (int x=-r;x<=r;x++) for(int z=-r;z<=r;z++) {
                if (!level.hasChunk((q.getX()+x)>>2,(q.getZ()+z)>>2)) continue;
                for (int y=-4;y<=4;y++) {
                    var p=q.offset(x,y,z);
                    if (level.isOutsideBuildHeight(p.getY()*4)) continue;
                    samples.computeIfAbsent(p,k->level.getNoiseBiome(k.getX(),k.getY(),k.getZ()).value());
                }
            }
            for(int x=-r;x<r;x++) for(int z=-r;z<r;z++) {
                int runX=0,runZ=0;
                for(int y=-4;y<=4;y++) {
                    var p=q.offset(x,y,z);
                    var here=samples.get(p);
                    int a=p.getX()*4,b=p.getY()*4,c=p.getZ()*4;
                    boolean east=y<4 && here!=null && samples.getOrDefault(p.east(),here)!=here;
                    boolean south=y<4 && here!=null && samples.getOrDefault(p.south(),here)!=here;
                    if (east) runX+=4;
                    else if (runX>0) { seams.add(new Seam(a+4,b-runX,c,0,runX,4)); runX=0; }
                    if (south) runZ+=4;
                    else if (runZ>0) { seams.add(new Seam(a,b-runZ,c+4,4,runZ,0)); runZ=0; }
                    if (y<4 && here!=null && samples.getOrDefault(p.above(),here)!=here)
                        seams.add(new Seam(a,b+4,c,4,0,4));
                }
            }
        }
        var lines=buffers.getBuffer(RenderType.lines());
        for (var f:seams) {
            boolean flat=f.dy==0;
            float red=flat?1f:.16f, green=flat?.74f:1f, blue=flat?.23f:.84f;
            drawWireBox(ps,lines,f.x,f.y,f.z,f.x+f.dx,f.y+f.dy,f.z+f.dz,red,green,blue,.65f);
            overlayBoxes.add(new OverlayBox(f.x-.008f,f.y-.008f,f.z-.008f,
                    f.x+f.dx+.008f,f.y+f.dy+.008f,f.z+f.dz+.008f,red,green,blue,.085f));
        }
    }

    // ==================== 5. SYMMETRY 3D GUIDE + REAL-TIME BLOCK PREVIEW ====================

    private static void renderSymmetryGuide(PoseStack ps, MultiBufferSource.BufferSource buffers,
                                            Minecraft mc, ClientState state, List<OverlayBox> overlayBoxes) {
        BlockPos o = state.caps.symmetryOrigin;
        double halfShift = state.caps.symmetryHalfOffset ? 0.0 : 0.5;
        double ox = o.getX() + halfShift, oy = o.getY() + halfShift, oz = o.getZ() + halfShift;
        VertexConsumer lines = buffers.getBuffer(RenderType.lines());
        float span = 12.0f;

        if (state.caps.symmetryHalfOffset) {
            drawWireBox(ps, lines, ox - 0.18, oy - 0.18, oz - 0.18, ox + 0.18, oy + 0.18, oz + 0.18, 1.0f, 0.88f, 0.22f, 0.95f);
        } else {
            drawAnchorCube(ps, lines, o);
        }
        int mode = state.caps.symmetryMode;

        if (mode == 0 || mode == 2) {
            overlayBoxes.add(new OverlayBox((float) ox - 0.02f, (float) oy - 4f, (float) oz - span,
                    (float) ox + 0.02f, (float) oy + span, (float) oz + span, 0.25f, 0.92f, 1.0f, 0.14f));
            drawWireBox(ps, lines, ox - 0.02, oy - 4, oz - span, ox + 0.02, oy + span, oz + span, 0.25f, 0.92f, 1.0f, 0.55f);
        }
        if (mode == 1 || mode == 2) {
            overlayBoxes.add(new OverlayBox((float) ox - span, (float) oy - 4f, (float) oz - 0.02f,
                    (float) ox + span, (float) oy + span, (float) oz + 0.02f, 1.0f, 0.45f, 0.85f, 0.14f));
            drawWireBox(ps, lines, ox - span, oy - 4, oz - 0.02, ox + span, oy + span, oz + 0.02, 1.0f, 0.45f, 0.85f, 0.55f);
        }
        if (mode == 3) {
            // Horizontal Y-mirror plane
            overlayBoxes.add(new OverlayBox((float) ox - span, (float) oy - 0.02f, (float) oz - span,
                    (float) ox + span, (float) oy + 0.02f, (float) oz + span, 1.0f, 0.85f, 0.25f, 0.15f));
            drawWireBox(ps, lines, ox - span, oy - 0.02, oz - span, ox + span, oy + 0.02, oz + span, 1.0f, 0.85f, 0.25f, 0.65f);
        }
        if (mode == 4) {
            // 3D Arbitrary-Axis N-fold rotation guide!
            Vector3f axis = state.caps.getRotationAxisVector();
            double len = 14.0;
            drawLine(ps, lines,
                    ox - axis.x * len, oy - axis.y * len, oz - axis.z * len,
                    ox + axis.x * len, oy + axis.y * len, oz + axis.z * len,
                    1.0f, 0.88f, 0.22f, 0.98f);
            // Draw perpendicular circle + spoke lines showing N-fold sectors!
            Vector3f ref = Math.abs(axis.y) < 0.9f ? new Vector3f(0, 1, 0) : new Vector3f(1, 0, 0);
            Vector3f u = new Vector3f(axis).cross(ref).normalize();
            Vector3f v = new Vector3f(axis).cross(u).normalize();
            double ringR = 4.5;
            int segs = 40;
            for (int i = 0; i < segs; i++) {
                double a0 = Math.PI * 2.0 * i / segs;
                double a1 = Math.PI * 2.0 * (i + 1) / segs;
                double p0x = ox + (u.x * Math.cos(a0) + v.x * Math.sin(a0)) * ringR;
                double p0y = oy + (u.y * Math.cos(a0) + v.y * Math.sin(a0)) * ringR;
                double p0z = oz + (u.z * Math.cos(a0) + v.z * Math.sin(a0)) * ringR;
                double p1x = ox + (u.x * Math.cos(a1) + v.x * Math.sin(a1)) * ringR;
                double p1y = oy + (u.y * Math.cos(a1) + v.y * Math.sin(a1)) * ringR;
                double p1z = oz + (u.z * Math.cos(a1) + v.z * Math.sin(a1)) * ringR;
                drawLine(ps, lines, p0x, p0y, p0z, p1x, p1y, p1z, 1.0f, 0.85f, 0.25f, 0.82f);
            }
            int folds = Math.max(2, Math.min(16, state.caps.rotSymCount));
            for (int k = 0; k < folds; k++) {
                double ang = Math.PI * 2.0 * k / folds;
                double sx = ox + (u.x * Math.cos(ang) + v.x * Math.sin(ang)) * ringR;
                double sy = oy + (u.y * Math.cos(ang) + v.y * Math.sin(ang)) * ringR;
                double sz = oz + (u.z * Math.cos(ang) + v.z * Math.sin(ang)) * ringR;
                drawLine(ps, lines, ox, oy, oz, sx, sy, sz, 0.35f, 0.95f, 1.0f, 0.70f);
            }
        }
        if (mode == 5) {
            for (int i = 1; i < state.caps.arrayCount; i++) {
                double tx = ox + state.caps.arrayStepX * i;
                double ty = oy + state.caps.arrayStepY * i;
                double tz = oz + state.caps.arrayStepZ * i;
                drawLine(ps, lines, ox, oy, oz, tx, ty, tz, 0.4f, 1.0f, 0.6f, 0.85f);
                drawWireBox(ps, lines, tx - 0.5, ty - 0.5, tz - 0.5, tx + 0.5, ty + 0.5, tz + 0.5, 0.4f, 1.0f, 0.6f, 0.85f);
            }
        }
    }

    /**
     * Unified v2.1.0 Normal-mode preview:
     * 1. Fluid Interact highlight box when aiming at water/lava.
     * 2. Real directional BlockState via getStateForPlacement (stairs/slabs/logs/trapdoors match actual placement!).
     * 3. Supports normal aim, ReplaceMode, Fluid Interact, AND Angel Place in empty air (even on the very first block!).
     * 4. Renders primary block ghost (warm gold wireframe) when placePreviewEnabled is ON + all symmetry copies (cyan wireframe).
     */
    private static void renderNormalBuildPreviews(PoseStack ps, MultiBufferSource.BufferSource buffers,
                                                  Minecraft mc, ClientState state, List<OverlayBox> overlayBoxes) {
        if (mc.player == null || mc.level == null) return;
        VertexConsumer lines = buffers.getBuffer(RenderType.lines());
        double reach = state.caps.infiniteReach ? state.caps.reachDistance : 6.0;

        BlockHitResult fluidHit = state.caps.fluidInteract ? ClientState.raytraceBlockWithFluids(reach) : null;
        boolean aimedFluid = fluidHit != null && !mc.level.getBlockState(fluidHit.getBlockPos()).getFluidState().isEmpty();
        if (aimedFluid) {
            BlockPos fp = fluidHit.getBlockPos();
            drawWireBox(ps, lines, fp.getX() - 0.005, fp.getY() - 0.005, fp.getZ() - 0.005,
                    fp.getX() + 1.005, fp.getY() + 1.005, fp.getZ() + 1.005,
                    0.22f, 0.76f, 1.0f, 0.95f);
            overlayBoxes.add(new OverlayBox(fp.getX(), fp.getY(), fp.getZ(),
                    fp.getX() + 1, fp.getY() + 1, fp.getZ() + 1, 0.15f, 0.65f, 1.0f, 0.18f));
        }

        BlockHitResult solidHit = state.caps.fullHitbox
                ? ClientState.raytraceBlockFullHitbox(reach)
                : ClientState.raytraceBlock(reach);
        boolean aimedFullHitboxDecor = state.caps.fullHitbox && solidHit != null && !aimedFluid
                && ClientState.isFullHitboxDecorativeBlock(mc.level.getBlockState(solidHit.getBlockPos()), mc.level, solidHit.getBlockPos());
        if (aimedFullHitboxDecor) {
            BlockPos hp = solidHit.getBlockPos();
            drawWireBox(ps, lines, hp.getX() - 0.004, hp.getY() - 0.004, hp.getZ() - 0.004,
                    hp.getX() + 1.004, hp.getY() + 1.004, hp.getZ() + 1.004,
                    0.35f, 0.96f, 1.0f, 0.92f);
        }

        if (!state.caps.symmetryEnabled && !state.placePreviewEnabled) return;

        ItemStack held = mc.player.getMainHandItem();
        boolean holdingBlock = !held.isEmpty() && held.getItem() instanceof BlockItem;

        BlockPos basePos = null;
        BlockHitResult placeHit = null;
        if (solidHit != null && !aimedFluid) {
            if (holdingBlock && !state.caps.replaceMode) {
                if (aimedFullHitboxDecor) {
                    basePos = solidHit.getBlockPos().relative(solidHit.getDirection());
                } else {
                    // Use vanilla BlockPlaceContext so 1-layer snow, tall grass, vines, double-slabs, candles preview at exact real pos!
                    net.minecraft.world.item.context.BlockPlaceContext ctx = new net.minecraft.world.item.context.BlockPlaceContext(
                            mc.player, net.minecraft.world.InteractionHand.MAIN_HAND, held, solidHit);
                    basePos = ctx.getClickedPos();
                }
            } else {
                basePos = solidHit.getBlockPos();
            }
            placeHit = solidHit;
        } else if (aimedFluid) {
            basePos = fluidHit.getBlockPos();
            placeHit = fluidHit;
        } else if (state.caps.angelPlacement && holdingBlock) {
            Vec3 air = mc.player.getEyePosition(1.0f).add(mc.player.getViewVector(1.0f).scale(4.0));
            basePos = BlockPos.containing(air);
            Direction face = Direction.orderedByNearest(mc.player)[0].getOpposite();
            placeHit = new BlockHitResult(Vec3.atCenterOf(basePos), face, basePos.relative(face.getOpposite()), false);
        }

        if (basePos == null) return;

        BlockState heldState = (holdingBlock && placeHit != null)
                ? ClientState.resolvePlacementState(mc, held, placeHit) : null;
        BlockRenderDispatcher dispatcher = mc.getBlockRenderer();
        VertexConsumer texVc = heldState != null ? buffers.getBuffer(Sheets.translucentCullBlockSheet()) : null;
        RandomSource rand = RandomSource.create(42L);
        if (heldState != null) RenderSystem.enableBlend();

        // Primary block placement preview (opt-in toggle, warm gold wireframe)
        if (state.placePreviewEnabled && holdingBlock && heldState != null && texVc != null) {
            drawWireBox(ps, lines, basePos.getX() - 0.005, basePos.getY() - 0.005, basePos.getZ() - 0.005,
                    basePos.getX() + 1.005, basePos.getY() + 1.005, basePos.getZ() + 1.005,
                    1.0f, 0.86f, 0.28f, 0.92f);
            renderSingleGhostBlock(ps, texVc, dispatcher, mc, heldState, basePos, rand, 0.55f);
        }

        // Symmetry companion previews (real directional state transformed per symmetry target!)
        if (state.caps.symmetryEnabled) {
            List<BuilderCapabilities.SymmetryTarget> targets = state.caps.computeSymmetryTargets(basePos);
            for (BuilderCapabilities.SymmetryTarget t : targets) {
                BlockPos tp = t.pos();
                drawWireBox(ps, lines, tp.getX() - 0.004, tp.getY() - 0.004, tp.getZ() - 0.004,
                        tp.getX() + 1.004, tp.getY() + 1.004, tp.getZ() + 1.004,
                        holdingBlock ? 0.35f : 1.0f, holdingBlock ? 0.96f : 0.45f, holdingBlock ? 1.0f : 0.35f, 0.90f);
                if (heldState != null && texVc != null) {
                    BlockState symSt = TransformUtil.transformBlockState(heldState, t.rotYSteps(), t.flipX(), t.flipZ(), t.flipY());
                    renderSingleGhostBlock(ps, texVc, dispatcher, mc, symSt, tp, rand, 0.50f);
                } else {
                    overlayBoxes.add(new OverlayBox(tp.getX(), tp.getY(), tp.getZ(),
                            tp.getX() + 1, tp.getY() + 1, tp.getZ() + 1, 1.0f, 0.40f, 0.35f, 0.18f));
                }
            }
        }
    }

    private static void renderSingleGhostBlock(PoseStack ps, VertexConsumer vc, BlockRenderDispatcher dispatcher,
                                               Minecraft mc, BlockState st, BlockPos pos, RandomSource rand, float alpha) {
        BakedModel model = dispatcher.getBlockModel(st);
        ps.pushPose();
        ps.translate(pos.getX(), pos.getY(), pos.getZ());
        PoseStack.Pose pose = ps.last();
        for (Direction dir : Direction.values()) {
            rand.setSeed(42L);
            for (BakedQuad q : model.getQuads(st, dir, rand, ModelData.EMPTY, null)) {
                vc.putBulkData(pose, q, 0.85f, 0.96f, 1.0f, alpha, LightTexture.FULL_BRIGHT, OverlayTexture.NO_OVERLAY, true);
            }
        }
        rand.setSeed(42L);
        for (BakedQuad q : model.getQuads(st, null, rand, ModelData.EMPTY, null)) {
            vc.putBulkData(pose, q, 0.85f, 0.96f, 1.0f, alpha, LightTexture.FULL_BRIGHT, OverlayTexture.NO_OVERLAY, true);
        }
        ps.popPose();
    }

    // ==================== 6. DISPLAY ENTITY HOVER, MULTI-SELECT & 3D PASTE/MOVE PREVIEW ====================

    private static void renderDisplayEntityVisuals(PoseStack ps, MultiBufferSource.BufferSource buffers,
                                                   Minecraft mc, ClientState state, List<OverlayBox> overlayBoxes) {
        VertexConsumer lines = buffers.getBuffer(RenderType.lines());

        // A. Live Crosshair Hover Highlight (bright pulsing lime-white box so player NEVER clicks air by mistake!)
        if (state.hoveredDisplayEntityId >= 0) {
            Entity he = mc.level.getEntity(state.hoveredDisplayEntityId);
            if (he instanceof Display disp && !disp.isRemoved() && !state.selectedDisplayIds.contains(disp.getId()))
            for (AABB box : state.selectionBoxes(disp,0.03)) {
                float pulse = 0.72f + 0.28f * (float) Math.sin(System.currentTimeMillis() * 0.008);
                boolean alreadySelected = state.selectedDisplayIds.contains(disp.getId());
                float r = alreadySelected ? 1.0f : 0.45f;
                float g = 1.0f;
                float b = alreadySelected ? 0.45f : 0.65f;
                drawWireBox(ps, lines, box.minX, box.minY, box.minZ, box.maxX, box.maxY, box.maxZ, r, g, b, pulse);
                overlayBoxes.add(new OverlayBox((float) box.minX, (float) box.minY, (float) box.minZ,
                        (float) box.maxX, (float) box.maxY, (float) box.maxZ, r, g, b, 0.14f * pulse));
            }
        }

        // B. Multi-selected Display Entities (Primary = Gold + XYZ Gizmo, Others = Cyan)
        if (state.hasSelectedDisplays()) {
            boolean first = true;
            for (Integer id : state.selectedDisplayIds) {
                Entity e = mc.level.getEntity(id);
                if (!(e instanceof Display disp) || disp.isRemoved()) continue;
                boolean solid = state.collisionBoxes.containsKey(id);
                float r = solid ? .35f : first ? 1f : .32f;
                float g = solid ? .96f : first ? .90f : .95f;
                float b = solid || !first ? 1f : .22f;
                for (AABB box : state.selectionBoxes(disp,0)) {
                    drawWireBox(ps,lines,box.minX,box.minY,box.minZ,box.maxX,box.maxY,box.maxZ,r,g,b,.98f);
                    overlayBoxes.add(new OverlayBox((float)box.minX,(float)box.minY,(float)box.minZ,
                            (float)box.maxX,(float)box.maxY,(float)box.maxZ,r,g,b,.08f));
                }
                if (first) {
                    double x = disp.getX(), y = disp.getY(), z = disp.getZ();
                    drawLine(ps, lines, x, y, z, x + 1.6, y, z, 1.0f, 0.25f, 0.25f, 1.0f);
                    drawLine(ps, lines, x, y, z, x, y + 1.6, z, 0.25f, 1.0f, 0.35f, 1.0f);
                    drawLine(ps, lines, x, y, z, x, y, z + 1.6, 0.30f, 0.60f, 1.0f, 1.0f);
                    first = false;
                }
            }
        }

        // C. Live 3D Display Copy / Cut-Move Group Preview!
        if (state.displayPreviewActive && !state.displayPreviewBoxes.isEmpty()) {
            Vec3 target = state.getCurrentDisplayPreviewTarget();
            double rad = Math.toRadians(state.displayPreviewRotYDeg);
            double cos = Math.cos(rad), sin = Math.sin(rad);

            float cr = state.displayPreviewLocked ? 1.0f : (state.displayPreviewIsCut ? 1.0f : 0.32f);
            float cg = state.displayPreviewLocked ? 0.86f : (state.displayPreviewIsCut ? 0.56f : 0.96f);
            float cb = state.displayPreviewLocked ? 0.22f : (state.displayPreviewIsCut ? 0.22f : 1.0f);

            // Target center anchor cross + orientation arrow
            drawWireBox(ps, lines, target.x - 0.18, target.y - 0.18, target.z - 0.18,
                    target.x + 0.18, target.y + 0.18, target.z + 0.18, 1.0f, 0.95f, 0.30f, 0.98f);
            drawLine(ps, lines, target.x, target.y + 0.1, target.z,
                    target.x + (-sin) * 2.2, target.y + 0.1, target.z + (-cos) * 2.2, 1.0f, 0.95f, 0.30f, 0.95f);

            for (S2CDisplayStatePacket.PreviewBox pb : state.displayPreviewBoxes) {
                float factor = state.displayPreviewScale;
                double rx = pb.relX()*factor, rz = pb.relZ()*factor;
                if (state.displayPreviewFlipX) rx = -rx;
                if (state.displayPreviewFlipZ) rz = -rz;
                double nx = rx * cos - rz * sin;
                double nz = rx * sin + rz * cos;
                double wx = target.x + nx;
                double wy = target.y + pb.relY()*factor;
                double wz = target.z + nz;

                double x0, y0, z0, x1, y1, z1;
                if (pb.entityKind() == 0) {
                    x0 = wx; y0 = wy; z0 = wz;
                    x1 = wx + Math.max(.1,Math.min(16,pb.sizeX()*factor)); y1 = wy + Math.max(.1,Math.min(16,pb.sizeY()*factor)); z1 = wz + Math.max(.1,Math.min(16,pb.sizeZ()*factor));
                } else {
                    double hx = Math.max(0.35, Math.max(.1,Math.min(16,pb.sizeX()*factor)) * 0.5);
                    double hy = Math.max(0.35, Math.max(.1,Math.min(16,pb.sizeY()*factor)) * 0.5);
                    double hz = Math.max(0.35, Math.max(.1,Math.min(16,pb.sizeZ()*factor)) * 0.5);
                    x0 = wx - hx; y0 = wy - hy; z0 = wz - hz;
                    x1 = wx + hx; y1 = wy + hy; z1 = wz + hz;
                }
                drawWireBox(ps, lines, x0, y0, z0, x1, y1, z1, cr, cg, cb, 0.95f);
                overlayBoxes.add(new OverlayBox((float) x0, (float) y0, (float) z0,
                        (float) x1, (float) y1, (float) z1, cr, cg, cb, 0.14f));
            }
        }
    }

    // ==================== 7. PERSISTENT BLUEPRINT PROJECTION 2.0 (16x16x16 CHUNKED GPU VBO) ====================

    private static void renderBlueprintProjection(PoseStack ps, Matrix4f projMat, Frustum frustum, Vec3 camPos,
                                                  MultiBufferSource.BufferSource buffers,
                                                  Minecraft mc, ClientProjection proj, List<OverlayBox> overlayBoxes) {
        VertexConsumer lines = buffers.getBuffer(RenderType.lines());

        // A. Overall projection bounding box + active layer slice frame + active zone box
        BlockPos wMin = proj.getWorldMinCorner();
        BlockPos wSize = proj.getWorldSize();
        double bx0 = wMin.getX() - 0.015, by0 = wMin.getY() - 0.015, bz0 = wMin.getZ() - 0.015;
        double bx1 = wMin.getX() + wSize.getX() + 0.015;
        double by1 = wMin.getY() + wSize.getY() + 0.015;
        double bz1 = wMin.getZ() + wSize.getZ() + 0.015;

        if (proj.positioningMode) {
            float pulse = 0.72f + 0.28f * (float) Math.sin(System.currentTimeMillis() * 0.008);
            drawWireBox(ps, lines, bx0, by0, bz0, bx1, by1, bz1, 1.0f, 0.88f, 0.25f, pulse);
        } else {
            drawWireBox(ps, lines, bx0, by0, bz0, bx1, by1, bz1, 0.28f, 0.85f, 1.0f, 0.55f);
            if (proj.layerMode == ClientProjection.LAYER_SINGLE || proj.layerMode == ClientProjection.LAYER_BELOW) {
                double ly0 = proj.originY + proj.layerY - 0.01;
                double ly1 = proj.originY + proj.layerY + 1.01;
                drawWireBox(ps, lines, bx0, ly0, bz0, bx1, ly1, bz1, 1.0f, 0.86f, 0.24f, 0.90f);
            }
            if (proj.isZoneClipped()) {
                double zx0 = proj.getActiveZoneMinX() - 0.02, zy0 = proj.getActiveZoneMinY() - 0.02, zz0 = proj.getActiveZoneMinZ() - 0.02;
                double zx1 = proj.getActiveZoneMaxX() + 1.02, zy1 = proj.getActiveZoneMaxY() + 1.02, zz1 = proj.getActiveZoneMaxZ() + 1.02;
                if (zx0 < zx1 && zy0 < zy1 && zz0 < zz1) {
                    drawWireBox(ps, lines, zx0, zy0, zz0, zx1, zy1, zz1, 0.35f, 1.0f, 0.55f, 0.96f);
                }
            }
        }

        // B. Render ALL frustum-visible 16x16x16 Chunked GPU VBOs (Near Real-Tex + Far Shell LOD!)
        proj.chunkedVbo.render(ps, projMat, frustum, camPos, mc, proj);

        // C. Frustum-culled Real-time Validation Highlights (RED = wrong block, ORANGE = wrong state, PURPLE = extra)
        if (proj.validationEnabled && !proj.positioningMode) {
            int maxErrDraw = 2000;
            int drawn = 0;
            for (ChunkedProjectionVbo.ChunkRenderData c : proj.chunkedVbo.getLoadedChunks()) {
                if (drawn >= maxErrDraw) break;
                if (c.wrongBlocks.isEmpty() && c.wrongStates.isEmpty() && c.extraBlocks.isEmpty()) continue;
                if (frustum != null && !frustum.isVisible(c.bounds)) continue;
                double dx = (c.cx * 16.0 + 8.0) - camPos.x;
                double dy = (c.cy * 16.0 + 8.0) - camPos.y;
                double dz = (c.cz * 16.0 + 8.0) - camPos.z;
                if (dx * dx + dy * dy + dz * dz > 96.0 * 96.0) continue;

                for (BlockPos wp : c.wrongBlocks) {
                    if (++drawn > maxErrDraw) break;
                    drawWireBox(ps, lines, wp.getX() - 0.006, wp.getY() - 0.006, wp.getZ() - 0.006,
                            wp.getX() + 1.006, wp.getY() + 1.006, wp.getZ() + 1.006, 1.0f, 0.18f, 0.18f, 0.98f);
                    overlayBoxes.add(new OverlayBox(wp.getX() - 0.004f, wp.getY() - 0.004f, wp.getZ() - 0.004f,
                            wp.getX() + 1.004f, wp.getY() + 1.004f, wp.getZ() + 1.004f, 1.0f, 0.15f, 0.15f, 0.34f));
                }
                for (BlockPos sp : c.wrongStates) {
                    if (++drawn > maxErrDraw) break;
                    drawWireBox(ps, lines, sp.getX() - 0.006, sp.getY() - 0.006, sp.getZ() - 0.006,
                            sp.getX() + 1.006, sp.getY() + 1.006, sp.getZ() + 1.006, 1.0f, 0.62f, 0.10f, 0.98f);
                    overlayBoxes.add(new OverlayBox(sp.getX() - 0.004f, sp.getY() - 0.004f, sp.getZ() - 0.004f,
                            sp.getX() + 1.004f, sp.getY() + 1.004f, sp.getZ() + 1.004f, 1.0f, 0.58f, 0.08f, 0.30f));
                }
                for (BlockPos ep : c.extraBlocks) {
                    if (++drawn > maxErrDraw) break;
                    drawWireBox(ps, lines, ep.getX() - 0.005, ep.getY() - 0.005, ep.getZ() - 0.005,
                            ep.getX() + 1.005, ep.getY() + 1.005, ep.getZ() + 1.005, 0.80f, 0.28f, 1.0f, 0.92f);
                    overlayBoxes.add(new OverlayBox(ep.getX() - 0.003f, ep.getY() - 0.003f, ep.getZ() - 0.003f,
                            ep.getX() + 1.003f, ep.getY() + 1.003f, ep.getZ() + 1.003f, 0.78f, 0.22f, 1.0f, 0.22f));
                }
            }
        }

        // D. Crosshair Hovered Projection Block Outline
        ClientProjection.HoverInfo hov = proj.hoveredBlock;
        if (hov != null && !proj.positioningMode) {
            BlockPos hp = hov.worldPos();
            drawWireBox(ps, lines, hp.getX() - 0.012, hp.getY() - 0.012, hp.getZ() - 0.012,
                    hp.getX() + 1.012, hp.getY() + 1.012, hp.getZ() + 1.012, 1.0f, 1.0f, 1.0f, 0.98f);
        }
    }

    // ==================== 8. MOB-SPAWN LIGHT LEVEL OVERLAY ====================

    private static void renderLightLevelOverlay(PoseStack ps, MultiBufferSource.BufferSource buffers, Minecraft mc) {
        if (mc.player == null || mc.level == null) return;
        VertexConsumer lines = buffers.getBuffer(RenderType.lines());
        BlockPos center = mc.player.blockPosition();
        int radXZ = 16;
        int radY = 8;
        BlockPos.MutableBlockPos floorPos = new BlockPos.MutableBlockPos();
        BlockPos.MutableBlockPos airPos = new BlockPos.MutableBlockPos();

        for (int dy = -radY; dy <= radY; dy++) {
            int y = center.getY() + dy;
            for (int dz = -radXZ; dz <= radXZ; dz++) {
                int z = center.getZ() + dz;
                for (int dx = -radXZ; dx <= radXZ; dx++) {
                    if (dx * dx + dz * dz > radXZ * radXZ) continue;
                    int x = center.getX() + dx;
                    floorPos.set(x, y, z);
                    BlockState floor = mc.level.getBlockState(floorPos);
                    if (!floor.isFaceSturdy(mc.level, floorPos, Direction.UP)) continue;
                    airPos.set(x, y + 1, z);
                    BlockState above = mc.level.getBlockState(airPos);
                    if (!above.isAir() && above.canOcclude()) continue;

                    int blockLight = mc.level.getBrightness(LightLayer.BLOCK, airPos);
                    if (blockLight > 0) continue; // Safe in 1.18+ (hostile mobs require blockLight == 0)
                    int skyLight = mc.level.getBrightness(LightLayer.SKY, airPos);
                    float r = 1.0f;
                    float g = (skyLight > 0) ? 0.85f : 0.15f; // Yellow = night spawn, Red = always spawn!
                    float b = 0.12f;
                    double py = y + 1.02;
                    drawLine(ps, lines, x + 0.15, py, z + 0.15, x + 0.85, py, z + 0.85, r, g, b, 0.92f);
                    drawLine(ps, lines, x + 0.85, py, z + 0.15, x + 0.15, py, z + 0.85, r, g, b, 0.92f);
                }
            }
        }
    }

    // ==================== PRIMITIVES ====================

    private static void drawOBBWireframe(PoseStack ps, VertexConsumer lines, double[][] c,
                                         float r, float g, float b, float a) {
        if (c == null || c.length != 8) return;
        for (int[] e : BOX_EDGES) {
            drawLine(ps, lines, c[e[0]][0], c[e[0]][1], c[e[0]][2], c[e[1]][0], c[e[1]][1], c[e[1]][2], r, g, b, a);
        }
    }

    private static void emitTriAsQuad(Matrix4f mat, VertexConsumer vc,
                                      float ax, float ay, float az,
                                      float bx, float by, float bz,
                                      float cx, float cy, float cz,
                                      float r, float g, float b, float a) {
        vc.vertex(mat, ax, ay, az).color(r, g, b, a).endVertex();
        vc.vertex(mat, bx, by, bz).color(r, g, b, a).endVertex();
        vc.vertex(mat, cx, cy, cz).color(r, g, b, a).endVertex();
        vc.vertex(mat, cx, cy, cz).color(r, g, b, a).endVertex();
    }

    private static void drawAnchorCube(PoseStack ps, VertexConsumer lines, BlockPos pos) {
        double x0 = pos.getX() - 0.006, y0 = pos.getY() - 0.006, z0 = pos.getZ() - 0.006;
        double x1 = pos.getX() + 1.006, y1 = pos.getY() + 1.006, z1 = pos.getZ() + 1.006;
        drawWireBox(ps, lines, x0, y0, z0, x1, y1, z1, 1.0f, 0.92f, 0.22f, 0.95f);
        drawLine(ps, lines, x0, y0, z0, x1, y1, z1, 1.0f, 0.92f, 0.22f, 0.65f);
        drawLine(ps, lines, x1, y0, z0, x0, y1, z1, 1.0f, 0.92f, 0.22f, 0.65f);
    }

    private static void drawHorizontalEllipse(PoseStack ps, VertexConsumer vc, double cx, double cy, double cz,
                                              double rx, double rz, int segs, float r, float g, float b, float a) {
        for (int i = 0; i < segs; i++) {
            double a0 = (Math.PI * 2.0 * i) / segs, a1 = (Math.PI * 2.0 * (i + 1)) / segs;
            drawLine(ps, vc, cx + Math.cos(a0) * rx, cy, cz + Math.sin(a0) * rz,
                    cx + Math.cos(a1) * rx, cy, cz + Math.sin(a1) * rz, r, g, b, a);
        }
    }

    private static void drawVerticalEllipseXY(PoseStack ps, VertexConsumer vc, double cx, double cy, double cz,
                                              double rx, double ry, int segs, float r, float g, float b, float a) {
        for (int i = 0; i < segs; i++) {
            double a0 = (Math.PI * 2.0 * i) / segs, a1 = (Math.PI * 2.0 * (i + 1)) / segs;
            drawLine(ps, vc, cx + Math.cos(a0) * rx, cy + Math.sin(a0) * ry, cz,
                    cx + Math.cos(a1) * rx, cy + Math.sin(a1) * ry, cz, r, g, b, a);
        }
    }

    private static void drawVerticalEllipseZY(PoseStack ps, VertexConsumer vc, double cx, double cy, double cz,
                                              double rz, double ry, int segs, float r, float g, float b, float a) {
        for (int i = 0; i < segs; i++) {
            double a0 = (Math.PI * 2.0 * i) / segs, a1 = (Math.PI * 2.0 * (i + 1)) / segs;
            drawLine(ps, vc, cx, cy + Math.sin(a0) * ry, cz + Math.cos(a0) * rz,
                    cx, cy + Math.sin(a1) * ry, cz + Math.cos(a1) * rz, r, g, b, a);
        }
    }

    private static void drawWireBox(PoseStack ps, VertexConsumer lines,
                                    double x0, double y0, double z0, double x1, double y1, double z1,
                                    float r, float g, float b, float a) {
        LevelRenderer.renderLineBox(ps, lines, x0, y0, z0, x1, y1, z1, r, g, b, a);
    }

    private static void drawLine(PoseStack ps, VertexConsumer lines,
                                 double x1, double y1, double z1, double x2, double y2, double z2,
                                 float r, float g, float b, float a) {
        PoseStack.Pose pose = ps.last();
        float dx = (float) (x2 - x1), dy = (float) (y2 - y1), dz = (float) (z2 - z1);
        float len = (float) Math.sqrt(dx * dx + dy * dy + dz * dz);
        if (len < 1e-5f) len = 1.0f;
        dx /= len; dy /= len; dz /= len;
        lines.vertex(pose.pose(), (float) x1, (float) y1, (float) z1).color(r, g, b, a).normal(pose.normal(), dx, dy, dz).endVertex();
        lines.vertex(pose.pose(), (float) x2, (float) y2, (float) z2).color(r, g, b, a).normal(pose.normal(), dx, dy, dz).endVertex();
    }

    private static void emitShadedCube(Matrix4f mat, VertexConsumer vc,
                                       float x0, float y0, float z0, float x1, float y1, float z1,
                                       float r, float g, float b, float a) {
        vc.vertex(mat, x0, y1, z0).color(r, g, b, a).endVertex();
        vc.vertex(mat, x0, y1, z1).color(r, g, b, a).endVertex();
        vc.vertex(mat, x1, y1, z1).color(r, g, b, a).endVertex();
        vc.vertex(mat, x1, y1, z0).color(r, g, b, a).endVertex();

        float br = r * 0.62f, bg = g * 0.62f, bb = b * 0.62f;
        vc.vertex(mat, x0, y0, z0).color(br, bg, bb, a).endVertex();
        vc.vertex(mat, x1, y0, z0).color(br, bg, bb, a).endVertex();
        vc.vertex(mat, x1, y0, z1).color(br, bg, bb, a).endVertex();
        vc.vertex(mat, x0, y0, z1).color(br, bg, bb, a).endVertex();

        float zr = r * 0.84f, zg = g * 0.84f, zb = b * 0.84f;
        vc.vertex(mat, x0, y0, z0).color(zr, zg, zb, a).endVertex();
        vc.vertex(mat, x0, y1, z0).color(zr, zg, zb, a).endVertex();
        vc.vertex(mat, x1, y1, z0).color(zr, zg, zb, a).endVertex();
        vc.vertex(mat, x1, y0, z0).color(zr, zg, zb, a).endVertex();

        vc.vertex(mat, x0, y0, z1).color(zr, zg, zb, a).endVertex();
        vc.vertex(mat, x1, y0, z1).color(zr, zg, zb, a).endVertex();
        vc.vertex(mat, x1, y1, z1).color(zr, zg, zb, a).endVertex();
        vc.vertex(mat, x0, y1, z1).color(zr, zg, zb, a).endVertex();

        float xr = r * 0.74f, xg = g * 0.74f, xb = b * 0.74f;
        vc.vertex(mat, x0, y0, z0).color(xr, xg, xb, a).endVertex();
        vc.vertex(mat, x0, y0, z1).color(xr, xg, xb, a).endVertex();
        vc.vertex(mat, x0, y1, z1).color(xr, xg, xb, a).endVertex();
        vc.vertex(mat, x0, y1, z0).color(xr, xg, xb, a).endVertex();

        vc.vertex(mat, x1, y0, z0).color(xr, xg, xb, a).endVertex();
        vc.vertex(mat, x1, y1, z0).color(xr, xg, xb, a).endVertex();
        vc.vertex(mat, x1, y1, z1).color(xr, xg, xb, a).endVertex();
        vc.vertex(mat, x1, y0, z1).color(xr, xg, xb, a).endVertex();
    }
}
