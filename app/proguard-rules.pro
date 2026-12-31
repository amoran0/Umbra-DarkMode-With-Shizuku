# Shizuku starts this class by name in its own process, and the framework calls its overrides by name
-keep class com.home.umbra.DarkService { *; }
-keep class com.home.umbra.DarkService$* { *; }
-keep class com.home.umbra.IDarkService** { *; }
-dontwarn android.app.IActivityController**
-dontwarn android.app.TaskStackListener
