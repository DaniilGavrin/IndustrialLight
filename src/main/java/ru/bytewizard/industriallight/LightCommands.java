package ru.bytewizard.industriallight;
import com.mojang.brigadier.arguments.IntegerArgumentType;
import com.mojang.brigadier.builder.LiteralArgumentBuilder;
import com.mojang.brigadier.arguments.StringArgumentType;
import com.mojang.brigadier.context.CommandContext;
import com.mojang.brigadier.exceptions.CommandSyntaxException;
import com.mojang.brigadier.exceptions.SimpleCommandExceptionType;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.commands.arguments.coordinates.BlockPosArgument;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.world.level.LightLayer;
import net.neoforged.neoforge.event.RegisterCommandsEvent;
import ru.bytewizard.industriallight.light.*;

final class LightCommands {
    private static final SimpleCommandExceptionType NO_LAMP=new SimpleCommandExceptionType(Component.literal("No Industrial Light fixture at this position"));
    private static final SimpleCommandExceptionType BAD_COLOR=new SimpleCommandExceptionType(Component.literal("Use six hexadecimal RGB digits, e.g. FF4400"));
    private static ProbeLampEntity lamp(CommandContext<CommandSourceStack> c)throws CommandSyntaxException{
        var pos=BlockPosArgument.getLoadedBlockPos(c,"pos");
        var level=c.getSource().getLevel();var state=level.getBlockState(pos);
        if(state.is(IndustrialLight.PROBE.get())){
            BlockPos head=ProbeLamp.head(pos,state);
            if(level.hasChunkAt(head)&&level.getBlockEntity(head) instanceof ProbeLampEntity entity)return entity;
        }
        throw NO_LAMP.create();
    }
    private static int info(CommandContext<CommandSourceStack> c,ProbeLampEntity entity){
        LampSpec s=entity.spec(),effective=GlobalLights.get(c.getSource().getLevel()).apply(s);
        c.getSource().sendSuccess(()->Component.literal(String.format(java.util.Locale.ROOT,"Industrial lamp: power=%d, color=#%06X, range=%d, beam=%d deg",s.power(),s.color(),s.range(),s.beam())+(effective.equals(s)?"":"; effective="+effective)),false);
        return 1;
    }
    private static int globalInfo(CommandContext<CommandSourceStack> c){
        c.getSource().sendSuccess(()->Component.literal(GlobalLights.get(c.getSource().getLevel()).status()),false);return 1;
    }
    private static int setGlobal(CommandContext<CommandSourceStack> c,String key,int v){
        GlobalLights.get(c.getSource().getLevel()).set(key,v);return globalInfo(c);
    }
    private static LiteralArgumentBuilder<CommandSourceStack> setting(String key,int min,int max,boolean local){
        var cmd=Commands.literal(key).then(Commands.argument("value",IntegerArgumentType.integer(min,max))
            .executes(c->setGlobal(c,key,IntegerArgumentType.getInteger(c,"value"))));
        if(local)cmd.then(Commands.literal("local").executes(c->setGlobal(c,key,-1)));
        return cmd;
    }
    private static LiteralArgumentBuilder<CommandSourceStack> global(){
        return Commands.literal("global").executes(LightCommands::globalInfo)
            .then(Commands.literal("status").executes(LightCommands::globalInfo))
            .then(Commands.literal("reset").executes(c->{GlobalLights.get(c.getSource().getLevel()).reset();return globalInfo(c);}))
            .then(setting("power",0,15,true)).then(setting("range",4,16,true)).then(setting("beam",30,170,true))
            .then(setting("bounces",0,4,false))
            .then(Commands.literal("shadows")
                .then(Commands.literal("hard").executes(c->setGlobal(c,"shadows",1)))
                .then(Commands.literal("soft").executes(c->setGlobal(c,"shadows",5))))
            .then(Commands.literal("color")
                .then(Commands.literal("local").executes(c->setGlobal(c,"color",-1)))
                .then(Commands.argument("value",StringArgumentType.string()).executes(c->{
                    String hex=StringArgumentType.getString(c,"value").replaceFirst("^#","");
                    if(!hex.matches("[0-9a-fA-F]{6}"))throw BAD_COLOR.create();
                    return setGlobal(c,"color",Integer.parseInt(hex,16));
                })));
    }
    static void register(RegisterCommandsEvent event){
        event.getDispatcher().register(Commands.literal("industriallight").requires(s->s.hasPermission(2))
            .then(global())
            .then(Commands.literal("gi").executes(c->{var source=c.getSource();source.sendSuccess(()->Component.literal(WorldLights.giReport(source.getLevel(),BlockPos.containing(source.getPosition()))),false);return 1;}))
            .then(Commands.literal("status").executes(c->{
                c.getSource().sendSuccess(()->Component.literal(WorldLights.stats(c.getSource().getLevel())),false);return 1;
            }))
            .then(Commands.literal("sample").then(Commands.argument("pos",BlockPosArgument.blockPos()).executes(c->{
                BlockPos pos=BlockPosArgument.getLoadedBlockPos(c,"pos");
                var level=c.getSource().getLevel();
                int value=WorldLights.sample(level,pos),direct=WorldLights.sampleDirect(level,pos);
                int block=level.getBrightness(LightLayer.BLOCK,pos),raw=level.getRawBrightness(pos,0);
                c.getSource().sendSuccess(()->Component.literal("Industrial="+LightMath.level(value)+", block="+block+", raw="+raw+", RGB="+String.format("%06X",value&0xffffff)+", direct="+LightMath.level(direct)+", direct RGB="+String.format("%06X",direct&0xffffff)+", bounce delta="+(LightMath.level(value)-LightMath.level(direct))),false);
                return LightMath.level(value);
            })))
            .then(Commands.literal("lamp").then(Commands.argument("pos",BlockPosArgument.blockPos())
                .executes(c->info(c,lamp(c)))
                .then(Commands.literal("power").then(Commands.argument("value",IntegerArgumentType.integer(0,15)).executes(c->{
                    var entity=lamp(c);var pos=entity.getBlockPos();var level=c.getSource().getLevel();
                    int power=IntegerArgumentType.getInteger(c,"value");
                    level.setBlockAndUpdate(pos,entity.getBlockState().setValue(ProbeLamp.POWER,power));
                    if(level.getBlockEntity(pos) instanceof ProbeLampEntity updated){updated.refresh(level,power);return info(c,updated);}
                    throw NO_LAMP.create();
                })))
                .then(Commands.literal("color").then(Commands.argument("value",StringArgumentType.string()).executes(c->{
                    String hex=StringArgumentType.getString(c,"value").replaceFirst("^#","");
                    if(!hex.matches("[0-9a-fA-F]{6}"))throw BAD_COLOR.create();
                    var entity=lamp(c);var s=entity.spec();entity.configure(Integer.parseInt(hex,16),s.range(),s.beam());return info(c,entity);
                })))
                .then(Commands.literal("range").then(Commands.argument("value",IntegerArgumentType.integer(4,16)).executes(c->{
                    var entity=lamp(c);var s=entity.spec();entity.configure(s.color(),IntegerArgumentType.getInteger(c,"value"),s.beam());return info(c,entity);
                })))
                .then(Commands.literal("beam").then(Commands.argument("value",IntegerArgumentType.integer(30,170)).executes(c->{
                    var entity=lamp(c);var s=entity.spec();entity.configure(s.color(),s.range(),IntegerArgumentType.getInteger(c,"value"));return info(c,entity);
                })))
            )));
    }
}
