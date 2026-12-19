package mindustry.client.mindcode.spi;

import arc.util.*;

import java.util.*;

/** Discovers and caches the {@link MindcodeBackend} implementation via {@link ServiceLoader}. */
public final class MindcodeServiceRegistry{
    private static volatile boolean initialized;
    private static volatile @Nullable MindcodeBackend backend;

    private MindcodeServiceRegistry(){
    }

    public static @Nullable MindcodeBackend get(){
        if(!initialized){
            synchronized(MindcodeServiceRegistry.class){
                if(!initialized){
                    try{
                        ServiceLoader<MindcodeBackend> loader = ServiceLoader.load(MindcodeBackend.class, MindcodeServiceRegistry.class.getClassLoader());
                        for(MindcodeBackend candidate : loader){
                            if(candidate.isAvailable()){
                                backend = candidate;
                                break;
                            }
                        }
                    }catch(Throwable t){
                        Log.err("Failed to initialize Mindcode backend", t);
                    }finally{
                        initialized = true;
                    }
                }
            }
        }
        return backend;
    }

    public static boolean isAvailable(){
        return get() != null;
    }
}
