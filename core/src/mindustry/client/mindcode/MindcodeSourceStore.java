package mindustry.client.mindcode;

import arc.*;
import arc.files.*;
import arc.struct.*;
import arc.util.*;

import java.nio.charset.*;
import java.security.*;

/**
 * Local client storage for Mindcode sources:
 * - Caches compiled {@code mlog -> Mindcode source} mappings by SHA-256 hash so re-opening
 *   a processor restores its original Mindcode source seamlessly.
 * - Saves and loads named {@code .mnd} scripts in {@code <dataDir>/mindcode/scripts/}.
 */
public final class MindcodeSourceStore{
    private static final int MAX_CACHE_ENTRIES = 200;

    private MindcodeSourceStore(){
    }

    private static Fi rootDir(){
        Fi dir = Core.settings.getDataDirectory().child("mindcode");
        dir.mkdirs();
        return dir;
    }

    private static Fi cacheDir(){
        Fi dir = rootDir().child("cache");
        dir.mkdirs();
        return dir;
    }

    private static Fi scriptsDir(){
        Fi dir = rootDir().child("scripts");
        dir.mkdirs();
        return dir;
    }

    public static void cacheByMlog(String mlog, String mindcodeSource){
        if(mlog == null || mlog.isBlank() || mindcodeSource == null || mindcodeSource.isBlank()) return;
        try{
            String hash = sha256(normalizeMlog(mlog));
            Fi file = cacheDir().child(hash + ".mnd");
            file.writeString(mindcodeSource, false);
            pruneCache();
        }catch(Throwable t){
            Log.err("Failed to cache Mindcode source", t);
        }
    }

    public static @Nullable String findByMlog(String mlog){
        if(mlog == null || mlog.isBlank()) return null;
        try{
            String hash = sha256(normalizeMlog(mlog));
            Fi file = cacheDir().child(hash + ".mnd");
            if(file.exists()){
                return file.readString();
            }
        }catch(Throwable t){
            Log.err("Failed to read cached Mindcode source", t);
        }
        return null;
    }

    public static Seq<String> listScripts(){
        Seq<String> names = new Seq<>();
        for(Fi file : scriptsDir().list()){
            if(!file.isDirectory() && file.extension().equalsIgnoreCase("mnd")){
                names.add(file.nameWithoutExtension());
            }
        }
        names.sort();
        return names;
    }

    public static void saveScript(String name, String source){
        String safe = sanitizeName(name);
        if(safe.isEmpty()) return;
        scriptsDir().child(safe + ".mnd").writeString(source == null ? "" : source, false);
    }

    public static @Nullable String loadScript(String name){
        String safe = sanitizeName(name);
        if(safe.isEmpty()) return null;
        Fi file = scriptsDir().child(safe + ".mnd");
        return file.exists() ? file.readString() : null;
    }

    public static boolean deleteScript(String name){
        String safe = sanitizeName(name);
        if(safe.isEmpty()) return false;
        Fi file = scriptsDir().child(safe + ".mnd");
        return file.exists() && file.delete();
    }

    private static String sanitizeName(String name){
        if(name == null) return "";
        return name.trim().replaceAll("[^a-zA-Z0-9._-]", "_");
    }

    private static String normalizeMlog(String mlog){
        return mlog.replace("\r\n", "\n").trim();
    }

    private static void pruneCache(){
        Fi[] files = cacheDir().list();
        if(files.length <= MAX_CACHE_ENTRIES) return;
        java.util.Arrays.sort(files, (a, b) -> Long.compare(a.lastModified(), b.lastModified()));
        int toDelete = files.length - MAX_CACHE_ENTRIES;
        for(int i = 0; i < toDelete; i++){
            files[i].delete();
        }
    }

    private static String sha256(String input) throws NoSuchAlgorithmException{
        MessageDigest md = MessageDigest.getInstance("SHA-256");
        byte[] digest = md.digest(input.getBytes(StandardCharsets.UTF_8));
        StringBuilder sb = new StringBuilder(digest.length * 2);
        for(byte b : digest){
            sb.append(Character.forDigit((b >> 4) & 0xF, 16));
            sb.append(Character.forDigit(b & 0xF, 16));
        }
        return sb.toString();
    }
}
