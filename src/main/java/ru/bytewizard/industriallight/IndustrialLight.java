package ru.bytewizard.industriallight;

import net.minecraft.core.registries.Registries;
import net.minecraft.network.chat.Component;
import net.minecraft.world.item.BlockItem;
import net.minecraft.world.item.CreativeModeTab;
import net.minecraft.world.level.block.entity.BlockEntityType;
import net.minecraft.world.level.block.state.BlockBehaviour;
import net.minecraft.world.level.material.MapColor;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.fml.common.Mod;
import net.neoforged.fml.ModContainer;
import net.neoforged.neoforge.common.NeoForge;
import net.neoforged.neoforge.registries.*;
import ru.bytewizard.industriallight.light.WorldLights;

@Mod(IndustrialLight.MODID)
public final class IndustrialLight {
    public static final String MODID="industriallight";
    public static final DeferredRegister.Blocks BLOCKS=DeferredRegister.createBlocks(MODID);
    public static final DeferredRegister.Items ITEMS=DeferredRegister.createItems(MODID);
    public static final DeferredRegister<BlockEntityType<?>> ENTITIES=DeferredRegister.create(Registries.BLOCK_ENTITY_TYPE,MODID);
    public static final DeferredRegister<CreativeModeTab> TABS=DeferredRegister.create(Registries.CREATIVE_MODE_TAB,MODID);
    public static final DeferredBlock<ProbeLamp> PROBE=BLOCKS.register("probe_lamp",()->new ProbeLamp(
        BlockBehaviour.Properties.of().mapColor(MapColor.METAL).strength(2).pushReaction(net.minecraft.world.level.material.PushReaction.BLOCK).noOcclusion().lightLevel(s->0)));
    public static final DeferredItem<BlockItem> PROBE_ITEM=ITEMS.registerSimpleBlockItem("probe_lamp",PROBE);
    public static final DeferredHolder<BlockEntityType<?>,BlockEntityType<ProbeLampEntity>> PROBE_BE=ENTITIES.register("probe_lamp",
        ()->BlockEntityType.Builder.of(ProbeLampEntity::new,PROBE.get()).build(null));
    public static final DeferredHolder<CreativeModeTab,CreativeModeTab> TAB=TABS.register("main",()->CreativeModeTab.builder()
        .title(Component.translatable("itemGroup.industriallight")).icon(()->PROBE_ITEM.get().getDefaultInstance())
        .displayItems((p,o)->o.accept(PROBE_ITEM.get())).build());

    public IndustrialLight(IEventBus bus,ModContainer container){
        BLOCKS.register(bus);ITEMS.register(bus);ENTITIES.register(bus);TABS.register(bus);
        bus.addListener(ru.bytewizard.industriallight.network.SectionPacket::register);
        NeoForge.EVENT_BUS.addListener(WorldLights::levelLoad);
        NeoForge.EVENT_BUS.addListener(WorldLights::preTick);
        NeoForge.EVENT_BUS.addListener(WorldLights::tick);
        NeoForge.EVENT_BUS.addListener(WorldLights::chunkLoad);
        NeoForge.EVENT_BUS.addListener(WorldLights::chunkUnload);
        NeoForge.EVENT_BUS.addListener(WorldLights::levelUnload);
        NeoForge.EVENT_BUS.addListener(LightCommands::register);
        NeoForge.EVENT_BUS.addListener((net.neoforged.neoforge.event.entity.player.PlayerEvent.PlayerChangedDimensionEvent e)->WorldLights.forgetPlayer(e.getEntity().getUUID()));
        NeoForge.EVENT_BUS.addListener((net.neoforged.neoforge.event.entity.player.PlayerEvent.PlayerLoggedOutEvent e)->WorldLights.forgetPlayer(e.getEntity().getUUID()));
        NeoForge.EVENT_BUS.addListener((net.neoforged.neoforge.event.entity.player.PlayerEvent.PlayerRespawnEvent e)->WorldLights.forgetPlayer(e.getEntity().getUUID()));
    }
}
