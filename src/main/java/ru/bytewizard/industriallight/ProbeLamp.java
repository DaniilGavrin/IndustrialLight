package ru.bytewizard.industriallight;

import com.mojang.serialization.MapCodec;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.*;
import net.minecraft.world.level.block.entity.*;
import net.minecraft.world.level.block.state.*;
import net.minecraft.world.level.block.state.properties.IntegerProperty;
import net.minecraft.world.phys.BlockHitResult;
import ru.bytewizard.industriallight.light.WorldLights;

/** Test fixture only. Its vanilla light emission is deliberately zero. */
public final class ProbeLamp extends BaseEntityBlock {
    public static final IntegerProperty POWER=IntegerProperty.create("power",0,15);
    public static final MapCodec<ProbeLamp> CODEC=simpleCodec(ProbeLamp::new);
    public ProbeLamp(Properties props){super(props);registerDefaultState(stateDefinition.any().setValue(POWER,15));}
    @Override protected MapCodec<? extends BaseEntityBlock> codec(){return CODEC;}
    @Override protected void createBlockStateDefinition(StateDefinition.Builder<Block,BlockState> builder){builder.add(POWER);}
    @Override protected RenderShape getRenderShape(BlockState state){return RenderShape.MODEL;}
    @Override public BlockEntity newBlockEntity(BlockPos pos,BlockState state){return new ProbeLampEntity(pos,state);}
    @Override public <T extends BlockEntity> BlockEntityTicker<T> getTicker(Level level,BlockState state,BlockEntityType<T> type){
        return level.isClientSide?null:createTickerHelper(type,IndustrialLight.PROBE_BE.get(),ProbeLampEntity::tick);
    }
    @Override protected InteractionResult useWithoutItem(BlockState state,Level level,BlockPos pos,Player player,BlockHitResult hit){
        if(level instanceof ServerLevel server){
            int power=(state.getValue(POWER)+1)%16;
            level.setBlockAndUpdate(pos,state.setValue(POWER,power));
            if(level.getBlockEntity(pos) instanceof ProbeLampEntity entity)entity.refresh(server,power);
            player.displayClientMessage(Component.translatable("message.industriallight.power",power),true);
        }
        return InteractionResult.sidedSuccess(level.isClientSide);
    }
    @Override protected void onRemove(BlockState state,Level level,BlockPos pos,BlockState next,boolean moving){
        if(!state.is(next.getBlock())&&level instanceof ServerLevel server)WorldLights.remove(server,pos);
        super.onRemove(state,level,pos,next,moving);
    }
}
