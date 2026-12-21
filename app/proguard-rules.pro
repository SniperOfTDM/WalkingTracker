# Keep line numbers for readable stack traces
-keepattributes SourceFile,LineNumberTable
-renamesourcefileattribute SourceFile

# Preserve native JNI entry points (MapLibre, SQLite, AndroidX graphics)
-keepclasseswithmembernames,includedescriptorclasses class * {
    native <methods>;
}

# Room database & entities
-keep class * extends androidx.room.RoomDatabase
-keep @androidx.room.Entity class * { *; }
-keep @androidx.room.Dao interface * { *; }

# Keep enums used with Enum.valueOf / name serialization (Room, DataStore, BackupManager)
-keepclassmembers enum com.you.walkingtracker.** {
    public static **[] values();
    public static ** valueOf(java.lang.String);
}

# WorkManager workers instantiated by reflection
-keep class com.you.walkingtracker.worker.** extends androidx.work.ListenableWorker {
    public <init>(android.content.Context, androidx.work.WorkerParameters);
}

# MapLibre Native ships its own consumer ProGuard rules; keep GeoJSON & style callbacks safe
-dontwarn org.maplibre.**
-keep class org.maplibre.geojson.** { *; }
