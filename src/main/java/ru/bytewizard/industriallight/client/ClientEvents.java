package ru.bytewizard.industriallight.client;
import net.minecraft.client.Minecraft;
import net.minecraft.commands.Commands;
import net.minecraft.core.SectionPos;
import net.minecraft.network.chat.Component;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.client.event.ClientTickEvent;
import net.neoforged.neoforge.client.event.RegisterClientCommandsEvent;
import net.neoforged.neoforge.client.event.RenderLevelStageEvent;
import ru.bytewizard.industriallight.IndustrialLight;
import ru.bytewizard.industriallight.network.ClientField;
import ru.bytewizard.industriallight.client.gpu.GpuDiagnostics;

@EventBusSubscriber(modid=IndustrialLight.MODID,value=Dist.CLIENT)
public final class ClientEvents {
    @SubscribeEvent public static void tick(ClientTickEvent.Post event){
        var mc=Minecraft.getInstance();ClientField.use(mc.level);
        if(mc.level!=null)for(long k:ClientField.takeDirty(16))
            mc.levelRenderer.setSectionDirtyWithNeighbors(SectionPos.x(k),SectionPos.y(k),SectionPos.z(k));
    }
    @SubscribeEvent public static void render(RenderLevelStageEvent event){
        if(event.getStage()==RenderLevelStageEvent.Stage.AFTER_LEVEL)GpuDiagnostics.runIfRequested();
    }
    @SubscribeEvent public static void commands(RegisterClientCommandsEvent event){
        event.getDispatcher().register(Commands.literal("industriallightclient")
            .then(Commands.literal("status").executes(c->{
                c.getSource().sendSuccess(()->Component.literal("Client sections="+ClientField.size()+"; "+GpuDiagnostics.status()),false);return 1;
            }))
            .then(Commands.literal("gpu").executes(c->{
                GpuDiagnostics.request();
                c.getSource().sendSuccess(()->Component.literal("GPU self-test requested; see latest.log or /industriallightclient status"),false);return 1;
            })));
    }
}
