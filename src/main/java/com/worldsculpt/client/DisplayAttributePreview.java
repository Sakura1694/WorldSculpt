package com.worldsculpt.client;

import com.mojang.blaze3d.vertex.PoseStack;
import com.worldsculpt.common.DisplayTransform;
import com.worldsculpt.common.DoorLayout;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.texture.OverlayTexture;
import net.minecraft.world.entity.Display.BlockDisplay;
import net.minecraft.world.level.block.DoorBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.DoubleBlockHalf;
import net.minecraft.world.phys.Vec3;

import java.util.UUID;

/** Render-only draft. Never load NBT into a tracked entity, even for one frame. */
public final class DisplayAttributePreview {
    private final BlockDisplay anchor;
    private final BlockState original;
    private final Vec3 vertical;
    private final Vec3 lateral;

    public DisplayAttributePreview(BlockDisplay anchor, BlockState original) {
        this.anchor = anchor;
        this.original = original;
        boolean door = original.getBlock() instanceof DoorBlock;
        vertical = door ? DisplayTransform.vector(anchor, new Vec3(0, 1, 0)) : Vec3.ZERO;
        lateral = door ? DisplayTransform.vector(anchor, Vec3.atLowerCornerOf(DoorLayout.beside(original).getNormal())) : Vec3.ZERO;
    }

    public UUID anchorId() { return anchor.getUUID(); }

    public boolean isCurrent() {
        var level = Minecraft.getInstance().level;
        return level != null && level == anchor.level() && level.getEntity(anchor.getId()) == anchor;
    }

    // A selection group may include multiple doors. Suppress only the actual old halves we redraw.
    private boolean isSibling(BlockDisplay d, BlockState live, boolean existingDouble) {
        if (!(original.getBlock() instanceof DoorBlock) || !live.is(original.getBlock())) return false;
        var groups = ClientState.get().groups;
        UUID group = groups.get(anchor.getId());
        if (group == null || !group.equals(groups.get(d.getId()))) return false;
        boolean other = live.getValue(DoorBlock.HINGE) != original.getValue(DoorBlock.HINGE);
        boolean upper = live.getValue(DoorBlock.HALF) == DoubleBlockHalf.UPPER;
        boolean sameHalf = original.getValue(DoorBlock.HALF) == live.getValue(DoorBlock.HALF);
        if (other ? !existingDouble : sameHalf) return false;
        Vec3 expected = anchor.position();
        if (!sameHalf) expected = upper ? expected.add(vertical) : expected.subtract(vertical);
        if (other) expected = expected.add(lateral);
        return d.position().distanceToSqr(expected) < 1e-5;
    }

    public boolean render(BlockDisplay d, BlockState live, BlockState draft, boolean paired,
                          boolean existingDouble, PoseStack pose, MultiBufferSource buffers, int light) {
        if (!isCurrent() || anchor.blockRenderState() == null
                || !original.equals(anchor.blockRenderState().blockState())) return false;
        if (d != anchor) return isSibling(d, live, existingDouble);
        if (!(draft.getBlock() instanceof DoorBlock)) {
            draw(draft, Vec3.ZERO, pose, buffers, light);
            return true;
        }
        // Vanilla has already applied translation, yaw/pitch, both quaternions and signed scale.
        // Keep fractional origins and use offsets relative to the clicked half in local space.
        for (var half : DoubleBlockHalf.values()) {
            BlockState leaf = draft.setValue(DoorBlock.HALF, half);
            draw(leaf, DoorLayout.offset(draft, half, false), pose, buffers, light);
            if (paired) draw(DoorLayout.opposite(leaf), DoorLayout.offset(draft, half, true), pose, buffers, light);
        }
        return true;
    }

    private static void draw(BlockState block, Vec3 offset, PoseStack pose, MultiBufferSource buffers, int light) {
        pose.pushPose();
        try {
            pose.translate(offset.x, offset.y, offset.z);
            Minecraft.getInstance().getBlockRenderer().renderSingleBlock(block, pose, buffers, light, OverlayTexture.NO_OVERLAY);
        } finally {
            pose.popPose();
        }
    }
}
