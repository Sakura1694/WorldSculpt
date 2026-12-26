package com.worldsculpt;

import com.mojang.logging.LogUtils;
import com.worldsculpt.client.ClientInit;
import com.worldsculpt.network.SculptNetwork;
import com.worldsculpt.server.ServerEvents;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.common.MinecraftForge;
import net.minecraftforge.eventbus.api.IEventBus;
import net.minecraftforge.fml.DistExecutor;
import net.minecraftforge.fml.common.Mod;
import net.minecraftforge.fml.event.lifecycle.FMLCommonSetupEvent;
import net.minecraftforge.fml.javafmlmod.FMLJavaModLoadingContext;
import org.slf4j.Logger;

@Mod(WorldSculptMod.MODID)
public class WorldSculptMod {
    public static final String MODID = "worldsculpt";
    public static final Logger LOGGER = LogUtils.getLogger();

    public WorldSculptMod() {
        IEventBus modEventBus = FMLJavaModLoadingContext.get().getModEventBus();
        modEventBus.addListener(this::onCommonSetup);

        MinecraftForge.EVENT_BUS.register(new ServerEvents());
        DistExecutor.unsafeRunWhenOn(Dist.CLIENT, () -> () -> ClientInit.init(modEventBus));
    }

    private void onCommonSetup(final FMLCommonSetupEvent event) {
        event.enqueueWork(SculptNetwork::register);
        LOGGER.info("WorldSculpt (塑界工坊) v3.3.2 initialized.");
    }
}
