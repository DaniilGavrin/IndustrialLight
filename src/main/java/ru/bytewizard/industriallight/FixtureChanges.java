package ru.bytewizard.industriallight;
import net.minecraft.core.BlockPos;
import java.util.*;
/** Client BE update bridge without client-only types in common classes. */
public final class FixtureChanges {
    private static final Set<BlockPos> DIRTY=new HashSet<>();
    private FixtureChanges(){}
    public static synchronized void mark(BlockPos pos){if(DIRTY.size()<512)DIRTY.add(pos.immutable());}
    public static synchronized Set<BlockPos> take(){var result=Set.copyOf(DIRTY);DIRTY.clear();return result;}
}
