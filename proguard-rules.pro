# ProGuard rules for AntiXag v2026.2.1 (Paper/Purpur 1.21.x + PacketEvents 2.x)

-keepattributes Signature,InnerClasses,EnclosingMethod,Exceptions,RuntimeVisibleAnnotations,RuntimeVisibleParameterAnnotations,SourceFile,LineNumberTable

# Provided server & PacketEvents APIs
-dontwarn org.bukkit.**
-dontwarn io.papermc.**
-dontwarn net.kyori.**
-dontwarn com.github.retrooper.packetevents.**
-dontwarn io.github.retrooper.packetevents.**
-dontwarn io.netty.**

# Plugin entrypoint
-keep public class vn.madoez.antixag.AntiXagPlugin extends org.bukkit.plugin.java.JavaPlugin {
    public <init>();
    public void onLoad();
    public void onEnable();
    public void onDisable();
}

# PacketEvents 2.x listeners & lifecycle bridge
-keep class * extends com.github.retrooper.packetevents.event.PacketListenerAbstract {
    public <init>(...);
    public void onPacketSend(...);
    public void onPacketReceive(...);
    public void onUserConnect(...);
    public void onUserLogin(...);
    public void onUserDisconnect(...);
}
-keep class * implements com.github.retrooper.packetevents.event.PacketListener {
    *;
}
-keep class vn.madoez.antixag.protocol.PacketEventsLifecycle {
    *;
}
-keep class vn.madoez.antixag.protocol.PacketEventsLifecycle$* {
    *;
}

# Bukkit event listeners & command handlers
-keep class * implements org.bukkit.event.Listener {
    @org.bukkit.event.EventHandler <methods>;
}
-keep class * implements org.bukkit.command.CommandExecutor {
    public boolean onCommand(...);
}
-keep class * implements org.bukkit.command.TabCompleter {
    public java.util.List onTabComplete(...);
}

# Configuration classes and enums
-keep class vn.madoez.antixag.config.** {
    *;
}
-keepclassmembers enum vn.madoez.antixag.** {
    public static **[] values();
    public static ** valueOf(java.lang.String);
}
