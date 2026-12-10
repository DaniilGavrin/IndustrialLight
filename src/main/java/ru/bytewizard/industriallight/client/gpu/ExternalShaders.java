package ru.bytewizard.industriallight.client.gpu;

import net.neoforged.fml.ModList;
import java.lang.reflect.Method;

/** Optional Iris v0 API, without a binary dependency. Unknown integrations fail closed. */
final class ExternalShaders {
    private static boolean initialized,present,unknown;
    private static Object api;
    private static Method active;
    private ExternalShaders(){}
    private static void init(){
        initialized=true;
        present=ModList.get().isLoaded("iris")||ModList.get().isLoaded("oculus")||ModList.get().isLoaded("neoculus");
        if(!present)return;
        for(String name:new String[]{"net.irisshaders.iris.api.v0.IrisApi","net.coderbot.iris.api.v0.IrisApi"}){
            try{
                Class<?> type=Class.forName(name);
                api=type.getMethod("getInstance").invoke(null);
                active=type.getMethod("isShaderPackInUse");
                if(api!=null)return;
            }catch(ReflectiveOperationException|RuntimeException|LinkageError failure){
                api=null;active=null;
            }
        }
        unknown=true;
    }
    static boolean blocksSurface(){
        if(!initialized)init();
        if(!present)return false;
        if(unknown||api==null||active==null)return true;
        try{return !Boolean.FALSE.equals(active.invoke(api));}
        catch(ReflectiveOperationException|RuntimeException|LinkageError failure){unknown=true;return true;}
    }
}
