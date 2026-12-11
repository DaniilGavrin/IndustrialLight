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
                .then(Commands.literal("debug").executes(c->{SurfacePass.mode(SurfacePass.Mode.DEBUG);return 1;}))
                .then(Commands.literal("trace").executes(c->{SurfacePass.mode(SurfacePass.Mode.TRACE);return 1;}))
                .then(Commands.literal("path").executes(c->{SurfacePass.mode(SurfacePass.Mode.PATH);return 1;}))
                .then(Commands.literal("geometry").executes(c->{SurfacePass.mode(SurfacePass.Mode.GEOMETRY);return 1;}))
                .then(Commands.literal("normals").executes(c->{SurfacePass.mode(SurfacePass.Mode.NORMALS);return 1;})))
            .then(Commands.literal("quality")
                .then(Commands.literal("low").executes(c->{SurfacePass.quality(SurfacePass.Quality.LOW);return 1;}))
                .then(Commands.literal("medium").executes(c->{SurfacePass.quality(SurfacePass.Quality.MEDIUM);return 1;}))
                .then(Commands.literal("high").executes(c->{SurfacePass.quality(SurfacePass.Quality.HIGH);return 1;}))
                .then(Commands.literal("ultra").executes(c->{SurfacePass.quality(SurfacePass.Quality.ULTRA);return 1;})))
            .then(Commands.literal("fog")
                .then(Commands.literal("on").executes(c->{SurfacePass.fog(true);return 1;}))
                .then(Commands.literal("off").executes(c->{SurfacePass.fog(false);return 1;}))
                .then(Commands.literal("cinematic").executes(c->{SurfacePass.cinematicFog();return 1;}))
                .then(Commands.literal("density").then(Commands.argument("value",com.mojang.brigadier.arguments.FloatArgumentType.floatArg(0,0.08f)).executes(c->{SurfacePass.density(com.mojang.brigadier.arguments.FloatArgumentType.getFloat(c,"value"));return 1;})))
                .then(Commands.literal("strength").then(Commands.argument("value",com.mojang.brigadier.arguments.FloatArgumentType.floatArg(0,4f)).executes(c->{SurfacePass.fogStrength(com.mojang.brigadier.arguments.FloatArgumentType.getFloat(c,"value"));return 1;})))
                .then(Commands.literal("anisotropy").then(Commands.argument("value",com.mojang.brigadier.arguments.FloatArgumentType.floatArg(0,0.8f)).executes(c->{SurfacePass.fogAnisotropy(com.mojang.brigadier.arguments.FloatArgumentType.getFloat(c,"value"));return 1;})))
                .then(Commands.literal("distance").then(Commands.argument("value",com.mojang.brigadier.arguments.FloatArgumentType.floatArg(4,96f)).executes(c->{SurfacePass.fogRange(com.mojang.brigadier.arguments.FloatArgumentType.getFloat(c,"value"));return 1;}))))
            .then(Commands.literal("bloom")
                .then(Commands.literal("on").executes(c->{SurfacePass.bloom(true);return 1;}))
                .then(Commands.literal("off").executes(c->{SurfacePass.bloom(false);return 1;})))
            .then(Commands.literal("temporal")
                .then(Commands.literal("on").executes(c->{SurfacePass.temporal(true);return 1;}))
                .then(Commands.literal("off").executes(c->{SurfacePass.temporal(false);return 1;})))
            .then(Commands.literal("pbr")
                .then(Commands.literal("on").executes(c->{SurfacePass.pbr(true);return 1;}))
                .then(Commands.literal("off").executes(c->{SurfacePass.pbr(false);return 1;}))
                .then(Commands.literal("reload").executes(c->{SurfacePass.reloadMaterials();return 1;})))
            .then(Commands.literal("cache")
                .then(Commands.literal("on").executes(c->{SurfacePass.diffuseCache(true);return 1;}))
                .then(Commands.literal("off").executes(c->{SurfacePass.diffuseCache(false);return 1;})))
            .then(Commands.literal("sampling")
                .then(Commands.literal("adaptive").executes(c->{SurfacePass.sampling(true);return 1;}))
                .then(Commands.literal("full").executes(c->{SurfacePass.sampling(false);return 1;})))
            .then(Commands.literal("benchmark").then(Commands.literal("reset").executes(c->{SurfacePass.resetBenchmark();return 1;})))
            .then(Commands.literal("gpu").executes(c->{
                GpuDiagnostics.request();
                c.getSource().sendSuccess(()->Component.literal("GPU self-test requested; see latest.log or /industriallightclient status"),false);return 1;
            })));
    }
}
