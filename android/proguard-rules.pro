-dontobfuscate

-keep class mindustry.** { *; }
-keep class arc.** { *; }
-keep class net.jpountz.** { *; }
-keep class rhino.** { *; }
-keep class com.android.dex.** { *; }
-keep class com.android.dx.** { *; }
-keepattributes Signature,*Annotation*,InnerClasses,EnclosingMethod

-dontwarn javax.naming.**

#Foo's Client: bouncycastle providers are looked up reflectively
-keep class org.bouncycastle.** { *; }
-dontwarn org.bouncycastle.**
#desktop-only APIs referenced by client code (restart, scripting); never reached on Android
-dontwarn java.lang.management.**
-dontwarn javax.script.**

#-printusage out.txt