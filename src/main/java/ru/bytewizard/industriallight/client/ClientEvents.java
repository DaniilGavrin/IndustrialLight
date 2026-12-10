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
import ru.bytewizard.industriallight.client.gpu.SurfacePass;

@EventBusSubscriber(modid=IndustrialLight.MODID,value=Dist.CLIENT)
public final class ClientEvents {
    @SubscribeEvent public static void tick(ClientTickEvent.Post event){
        var mc=Minecraft.getInstance();ClientField.use(mc.level);SurfacePass.tick();
        if(mc.level!=null)for(long k:ClientField.takeDirty(16))
            mc.levelRenderer.setSectionDirtyWithNeighbors(SectionPos.x(k),SectionPos.y(k),SectionPos.z(k));
    }
    @SubscribeEvent public static void chunkLoad(net.neoforged.neoforge.event.level.ChunkEvent.Load e){
        if(e.getLevel() instanceof net.minecraft.client.multiplayer.ClientLevel)ru.bytewizard.industriallight.client.gpu.SceneChanges.chunk(e.getChunk().getPos().x,e.getChunk().getPos().z);
    }
    @SubscribeEvent public static void chunkUnload(net.neoforged.neoforge.event.level.ChunkEvent.Unload e){
        if(e.getLevel() instanceof net.minecraft.client.multiplayer.ClientLevel)ru.bytewizard.industriallight.client.gpu.SceneChanges.chunk(e.getChunk().getPos().x,e.getChunk().getPos().z);
    }
    @SubscribeEvent public static void render(RenderLevelStageEvent event){
        if(event.getStage()==RenderLevelStageEvent.Stage.AFTER_LEVEL){GpuDiagnostics.runIfRequested();SurfacePass.render(event);}
    }
    @SubscribeEvent public static void commands(RegisterClientCommandsEvent event){
        event.getDispatcher().register(Commands.literal("industriallightclient")
            .then(Commands.literal("status").executes(c->{
                c.getSource().sendSuccess(()->Component.literal("Client sections="+ClientField.size()+"; "+GpuDiagnostics.status()+"; "+SurfacePass.status()),false);return 1;
            }))
            .then(Commands.literal("surface")
                .then(Commands.literal("off").executes(c->{SurfacePass.mode(SurfacePass.Mode.OFF);return 1;}))
                .then(Commands.literal("light").executes(c->{SurfacePass.mode(SurfacePass.Mode.LIGHT);return 1;}))
                .then(Commands.literal("debug").executes(c->{SurfacePass.mode(SurfacePass.Mode.DEBUG);return 1;})))
            .then(Commands.literal("gpu").executes(c->{
                GpuDiagnostics.request();
                c.getSource().sendSuccess(()->Component.literal("GPU self-test requested; see latest.log or /industriallightclient status"),false);return 1;
            })));
    }
}
