package ru.bytewizard.industriallight.network;

import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.ResourceLocation;
import net.neoforged.neoforge.network.event.RegisterPayloadHandlersEvent;
import ru.bytewizard.industriallight.IndustrialLight;

/** Protocol 2: choose dense or run-length encoding per immutable section. */
public record SectionPacket(ResourceLocation dimension,long section,int[] cells,boolean reset) implements CustomPacketPayload {
    public static final Type<SectionPacket> TYPE=new Type<>(ResourceLocation.fromNamespaceAndPath(IndustrialLight.MODID,"section"));
    public static final StreamCodec<RegistryFriendlyByteBuf,SectionPacket> CODEC=new StreamCodec<>(){
        public SectionPacket decode(RegistryFriendlyByteBuf b){
            var dim=b.readResourceLocation();long key=b.readLong();
            boolean reset=b.readBoolean();int[] data=null;
            if(b.readBoolean()){
                if(reset)throw new IllegalArgumentException("Reset cannot contain cells");
                if(b.readBoolean()){
                    int count=b.readVarInt();
                    if(count<=0||count>SectionRuns.SIZE)throw new IllegalArgumentException("Invalid light run count");
                    int[] pairs=new int[count*2];
                    for(int i=0;i<pairs.length;i+=2){pairs[i]=b.readVarInt();pairs[i+1]=b.readInt();}
                    data=SectionRuns.decode(pairs);
                }else{
                    data=new int[SectionRuns.SIZE];
                    for(int i=0;i<data.length;i++){int v=b.readInt();if((v>>>24)>15)throw new IllegalArgumentException("Invalid light level");data[i]=v;}
                }
            }
            return new SectionPacket(dim,key,data,reset);
        }
        public void encode(RegistryFriendlyByteBuf b,SectionPacket p){
            b.writeResourceLocation(p.dimension);b.writeLong(p.section);b.writeBoolean(p.reset);
            b.writeBoolean(p.cells!=null);
            if(p.cells!=null){
                int runs=SectionRuns.runs(p.cells);boolean rle=SectionRuns.useRle(runs);
                b.writeBoolean(rle);
                if(rle){
                    b.writeVarInt(runs);int[] pairs=SectionRuns.encode(p.cells);
                    for(int i=0;i<pairs.length;i+=2){b.writeVarInt(pairs[i]);b.writeInt(pairs[i+1]);}
                }else for(int v:p.cells)b.writeInt(v);
            }
        }
    };
    public Type<SectionPacket> type(){return TYPE;}
    public static void register(RegisterPayloadHandlersEvent event){
        event.registrar("2").playToClient(TYPE,CODEC,(p,ctx)->ctx.enqueueWork(()->ClientField.accept(ctx.player(),p)));
    }
}
