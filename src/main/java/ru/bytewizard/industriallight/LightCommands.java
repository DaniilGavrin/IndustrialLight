package ru.bytewizard.industriallight;
import net.minecraft.commands.Commands;
import net.minecraft.commands.arguments.coordinates.BlockPosArgument;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.world.level.LightLayer;
import net.neoforged.neoforge.event.RegisterCommandsEvent;
import ru.bytewizard.industriallight.light.*;

final class LightCommands {
    static void register(RegisterCommandsEvent event){
        event.getDispatcher().register(Commands.literal("industriallight").requires(s->s.hasPermission(2))
            .then(Commands.literal("status").executes(c->{
                c.getSource().sendSuccess(()->Component.literal(WorldLights.stats(c.getSource().getLevel())),false);return 1;
            }))
            .then(Commands.literal("sample").then(Commands.argument("pos",BlockPosArgument.blockPos()).executes(c->{
                BlockPos pos=BlockPosArgument.getLoadedBlockPos(c,"pos");
                var level=c.getSource().getLevel();
                int value=WorldLights.sample(level,pos);
                int block=level.getBrightness(LightLayer.BLOCK,pos),raw=level.getRawBrightness(pos,0);
                c.getSource().sendSuccess(()->Component.literal("Industrial="+LightMath.level(value)+", block="+block+", raw="+raw+", RGB="+String.format("%06X",value&0xffffff)),false);
                return LightMath.level(value);
            }))));
    }
}
