package ru.bytewizard.industriallight.network;

import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.ResourceLocation;
import net.neoforged.neoforge.network.event.RegisterPayloadHandlersEvent;
import ru.bytewizard.industriallight.IndustrialLight;

/** One immutable section, or removal. Fixed-size bounded payload; no arbitrary allocation. */
public record SectionPacket(ResourceLocation dimension,long section,int[] cells,boolean reset) implements CustomPacketPayload {
    public static final Type<SectionPacket> TYPE=new Type<>(ResourceLocation.fromNamespaceAndPath(IndustrialLight.MODID,"section"));
    public static final StreamCodec<RegistryFriendlyByteBuf,SectionPacket> CODEC=new StreamCodec<>(){
        public SectionPacket decode(RegistryFriendlyByteBuf b){
            var dim=b.readResourceLocation();long key=b.readLong();
            boolean reset=b.readBoolean();int[] data=null;
            if(b.readBoolean()){
                data=new int[4096];
                for(int i=0;i<4096;i++){int v=b.readInt();if((v>>>24)>15)throw new IllegalArgumentException("Invalid light level");data[i]=v;}
            }
            return new SectionPacket(dim,key,data,reset);
        }
        public void encode(RegistryFriendlyByteBuf b,SectionPacket p){
            b.writeResourceLocation(p.dimension);b.writeLong(p.section);b.writeBoolean(p.reset);
            b.writeBoolean(p.cells!=null);
            if(p.cells!=null){if(p.cells.length!=4096)throw new IllegalArgumentException("Invalid section");for(int v:p.cells)b.writeInt(v);}
        }
    };
    public Type<SectionPacket> type(){return TYPE;}
    public static void register(RegisterPayloadHandlersEvent event){
        event.registrar("1").playToClient(TYPE,CODEC,(p,ctx)->ctx.enqueueWork(()->ClientField.accept(ctx.player(),p)));
    }
}
