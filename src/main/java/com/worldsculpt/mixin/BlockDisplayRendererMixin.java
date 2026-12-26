package com.worldsculpt.mixin;

import com.mojang.blaze3d.vertex.PoseStack;
import com.worldsculpt.client.gui.BlockAttributeScreen;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.entity.DisplayRenderer;
import net.minecraft.world.entity.Display.BlockDisplay;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Client only. Target the typed overload, never its synthetic bridge. */
@Mixin(DisplayRenderer.BlockDisplayRenderer.class)
abstract class BlockDisplayRendererMixin {
    private static final String SIGNATURE = "(Lnet/minecraft/world/entity/Display$BlockDisplay;"
            + "Lnet/minecraft/world/entity/Display$BlockDisplay$BlockRenderState;"
            + "Lcom/mojang/blaze3d/vertex/PoseStack;Lnet/minecraft/client/renderer/MultiBufferSource;IF)V";

    @Inject(method = {"renderInner" + SIGNATURE, "m_276924_" + SIGNATURE}, at = @At("HEAD"),
            remap = false, cancellable = true, require = 1, allow = 1)
    private void worldsculpt$preview(BlockDisplay display, BlockDisplay.BlockRenderState state, PoseStack pose,
                                     MultiBufferSource buffers, int light, float progress, CallbackInfo ci) {
        if (Minecraft.getInstance().screen instanceof BlockAttributeScreen editor
                && editor.renderDisplayDraft(display, state.blockState(), pose, buffers, light)) ci.cancel();
    }
}
