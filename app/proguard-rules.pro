# Keep Jetpack Compose & Glance runtime hooks
-keep class com.fenix.apods.** { *; }

# Keep Protobuf generated messages used by :protocol
-keep class * extends com.google.protobuf.GeneratedMessageLite { *; }

# Keep HiddenApiBypass & Bluetooth reflection targets
-keep class org.lsposed.hiddenapibypass.** { *; }
-keepclassmembers class android.bluetooth.BluetoothSocket { *; }
-keepclassmembers class android.bluetooth.BluetoothA2dp { *; }
-keepclassmembers class android.bluetooth.BluetoothHeadset { *; }
-keepclassmembers class android.bluetooth.BluetoothDevice { *; }
