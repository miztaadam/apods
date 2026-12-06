# Keep Apods classes, Room entities/DAOs, Glance widgets, Services, and Receivers
-keep class com.fenix.apods.** { *; }

# Keep Protobuf generated messages used by :protocol, DataStore, and Glance
-keep class * extends com.google.protobuf.GeneratedMessageLite { *; }
-keep class * extends com.google.protobuf.GeneratedMessageLite$Builder { *; }

# Keep Glance ActionCallback subclasses instantiated reflectively
-keep class * implements androidx.glance.appwidget.action.ActionCallback {
    public <init>();
}

# Keep HiddenApiBypass & Android Bluetooth / Shizuku reflection targets
-keep class org.lsposed.hiddenapibypass.** { *; }
-keepclassmembers class android.bluetooth.BluetoothSocket { *; }
-keepclassmembers class android.bluetooth.BluetoothA2dp { *; }
-keepclassmembers class android.bluetooth.BluetoothHeadset { *; }
-keepclassmembers class android.bluetooth.BluetoothDevice { *; }
-keepclassmembers class com.android.modules.utils.SynchronousResultReceiver { *; }
-dontwarn android.bluetooth.**
-dontwarn com.android.modules.utils.**

# Keep Shizuku binder & provider interfaces
-keep class rikka.shizuku.** { *; }
-keep class moe.shizuku.** { *; }
-dontwarn rikka.shizuku.**
-dontwarn moe.shizuku.**

# Keep Room & Health Connect
-keep class * extends androidx.room.RoomDatabase { *; }
-keep @androidx.room.Entity class * { *; }
-keep @androidx.room.Dao interface * { *; }
-keep class * extends androidx.health.connect.client.records.Record { *; }
-keep class androidx.health.platform.client.** { *; }
-dontwarn androidx.room.**
-dontwarn androidx.health.platform.client.**

# Keep ML Kit Translate & Google Play Services bridges
-keep class com.google.mlkit.** { *; }
-keep class com.google.android.gms.** { *; }
-dontwarn com.google.mlkit.**
-dontwarn com.google.android.gms.**

# OkHttp / Okio optional TLS provider suppressions
-dontwarn okhttp3.**
-dontwarn okio.**
-dontwarn org.conscrypt.**
-dontwarn org.bouncycastle.**
-dontwarn org.openjsse.**
-dontwarn javax.annotation.**

# WorkManager instantiates input mergers and workers by reflection. Without these rules R8 strips
# OverwritingInputMerger's no-arg constructor, every Glance widget session job fails at once, and
# home-screen widgets show "An error occurred when loading widget".
-keep class * extends androidx.work.InputMerger { public <init>(); }
-keep class * extends androidx.work.ListenableWorker {
    public <init>(android.content.Context, androidx.work.WorkerParameters);
}
