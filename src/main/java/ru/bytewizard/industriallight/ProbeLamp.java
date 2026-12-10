package ru.bytewizard.industriallight;

import com.mojang.serialization.MapCodec;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.context.BlockPlaceContext;
import net.minecraft.world.level.*;
import net.minecraft.world.level.block.*;
import net.minecraft.world.level.block.entity.*;
import net.minecraft.world.level.block.state.*;
import net.minecraft.world.level.block.state.properties.*;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.shapes.*;
import ru.bytewizard.industriallight.light.WorldLights;

/** Thin ceiling fixture: legacy single or a linked head and tail, one logical source. */
public final class ProbeLamp extends BaseEntityBlock {
    public static final IntegerProperty POWER=IntegerProperty.create("power",0,15);
    public static final DirectionProperty FACING=BlockStateProperties.HORIZONTAL_FACING;
    public static final BooleanProperty LINKED=BooleanProperty.create("linked"),TAIL=BooleanProperty.create("tail");
    public static final MapCodec<ProbeLamp> CODEC=simpleCodec(ProbeLamp::new);
    private static final VoxelShape X=Block.box(0,14,5,16,16,11),Z=Block.box(5,14,0,11,16,16);
    public ProbeLamp(Properties props){super(props);registerDefaultState(stateDefinition.any().setValue(POWER,15).setValue(FACING,Direction.EAST).setValue(LINKED,false).setValue(TAIL,false));}
    @Override protected MapCodec<? extends BaseEntityBlock> codec(){return CODEC;}
    @Override protected void createBlockStateDefinition(StateDefinition.Builder<Block,BlockState> builder){builder.add(POWER,FACING,LINKED,TAIL);}
    @Override protected RenderShape getRenderShape(BlockState state){return RenderShape.MODEL;}
    @Override protected VoxelShape getShape(BlockState state,BlockGetter level,BlockPos pos,CollisionContext ctx){return state.getValue(FACING).getAxis()==Direction.Axis.X?X:Z;}
    @Override protected VoxelShape getCollisionShape(BlockState state,BlockGetter level,BlockPos pos,CollisionContext ctx){return getShape(state,level,pos,ctx);}
    public static boolean tail(BlockState state){return state.getValue(LINKED)&&state.getValue(TAIL);}
    public static BlockPos head(BlockPos pos,BlockState state){return tail(state)?pos.relative(state.getValue(FACING).getOpposite()):pos;}
    public static BlockPos partner(BlockPos pos,BlockState state){return pos.relative(tail(state)?state.getValue(FACING).getOpposite():state.getValue(FACING));}
    public static boolean matched(BlockState a,BlockState b){
        return b.is(a.getBlock())&&a.getValue(LINKED)&&b.getValue(LINKED)&&a.getValue(TAIL)!=b.getValue(TAIL)&&a.getValue(FACING)==b.getValue(FACING);
    }
    private static boolean support(LevelReader level,BlockPos pos){return level.getBlockState(pos.above()).isFaceSturdy(level,pos.above(),Direction.DOWN);}
    @Override protected boolean canSurvive(BlockState state,LevelReader level,BlockPos pos){return !state.getValue(LINKED)||support(level,pos);}
    @Override public BlockState getStateForPlacement(BlockPlaceContext ctx){
        Level level=ctx.getLevel();BlockPos pos=ctx.getClickedPos();Direction facing=ctx.getHorizontalDirection();
        BlockPos second=pos.relative(facing);
        if(!level.hasChunkAt(second)||!level.getWorldBorder().isWithinBounds(second)||!level.getBlockState(second).isAir()||!support(level,pos)||!support(level,second))return null;
        return defaultBlockState().setValue(FACING,facing).setValue(LINKED,true);
    }
    @Override public void setPlacedBy(Level level,BlockPos pos,BlockState state,LivingEntity placer,ItemStack stack){
        super.setPlacedBy(level,pos,state,placer,stack);
        if(level.isClientSide||!state.getValue(LINKED)||tail(state))return;
        BlockPos second=partner(pos,state);
        if(!level.hasChunkAt(second)||!level.getBlockState(second).isAir()||!support(level,second)||!level.setBlockAndUpdate(second,state.setValue(TAIL,true))){
            // Do not overwrite an intervening block. Retain the paid-for single fixture.
            level.setBlockAndUpdate(pos,state.setValue(LINKED,false));
        }
    }
    @Override protected BlockState updateShape(BlockState state,Direction dir,BlockState neighbour,LevelAccessor level,BlockPos pos,BlockPos neighbourPos){
        if(dir==Direction.UP&&!canSurvive(state,level,pos))return Blocks.AIR.defaultBlockState();
        return super.updateShape(state,dir,neighbour,level,pos,neighbourPos);
    }
    @Override public BlockState rotate(BlockState state,Rotation rotation){return state.setValue(FACING,rotation.rotate(state.getValue(FACING)));}
    @Override public BlockState mirror(BlockState state,Mirror mirror){return rotate(state,mirror.getRotation(state.getValue(FACING)));}
    @Override public BlockEntity newBlockEntity(BlockPos pos,BlockState state){return new ProbeLampEntity(pos,state);}
    @Override public <T extends BlockEntity> BlockEntityTicker<T> getTicker(Level level,BlockState state,BlockEntityType<T> type){
        return level.isClientSide?null:createTickerHelper(type,IndustrialLight.PROBE_BE.get(),ProbeLampEntity::tick);
    }
    @Override protected InteractionResult useWithoutItem(BlockState state,Level level,BlockPos pos,Player player,BlockHitResult hit){
        if(level instanceof ServerLevel server){
            BlockPos head=head(pos,state);
            if(!level.hasChunkAt(head)||!(level.getBlockEntity(head) instanceof ProbeLampEntity entity))return InteractionResult.FAIL;
            int power=(entity.getBlockState().getValue(POWER)+1)%16;
            level.setBlockAndUpdate(head,entity.getBlockState().setValue(POWER,power));
            entity.refresh(server,power);
            player.displayClientMessage(Component.translatable("message.industriallight.power",power),true);
        }
        return InteractionResult.sidedSuccess(level.isClientSide);
    }
    @Override protected void onRemove(BlockState state,Level level,BlockPos pos,BlockState next,boolean moving){
        if(!state.is(next.getBlock())&&level instanceof ServerLevel server){
            WorldLights.remove(server,head(pos,state));
            if(state.getValue(LINKED)){
                BlockPos other=partner(pos,state);
                if(level.hasChunkAt(other)&&matched(state,level.getBlockState(other)))level.removeBlock(other,false);
            }
        }
        super.onRemove(state,level,pos,next,moving);
    }
}
