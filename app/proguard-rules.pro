# ─────────────────────────────────────────────────────────────────────────────
# ReBand — R8 / ProGuard Rules
# ─────────────────────────────────────────────────────────────────────────────

# Preserve line numbers and source file names for crash stack traces
-keepattributes SourceFile,LineNumberTable
-renamesourcefileattribute SourceFile

# Kotlin metadata & coroutines
-keepattributes *Annotation*,Signature,InnerClasses,EnclosingMethod,RuntimeVisibleAnnotations
-keep class kotlin.Metadata { *; }

# Keep Android components registered in AndroidManifest.xml
-keep public class com.shiro.reband.MainActivity { *; }
-keep public class com.shiro.reband.BandBleService { *; }
-keep public class com.shiro.reband.BandNotificationListenerService { *; }
-keep public class com.shiro.reband.BandHubService { *; }
-keep public class com.shiro.reband.BandAlarmReceiver { *; }
-keep public class com.shiro.reband.HealthConnectPrivacyPolicyActivity { *; }

# Keep AIDL Binder interfaces & stubs for BandHubService
-keep interface com.shiro.reband.IBandHubService { *; }
-keep class com.shiro.reband.IBandHubService$** { *; }
-keep class * implements android.os.IInterface { *; }

# Room database entities, DAOs, and generated implementations
-keep class * extends androidx.room.RoomDatabase
-keep @androidx.room.Entity class * { *; }
-keep @androidx.room.Dao interface * { *; }
-keep class com.shiro.reband.AppDatabase_Impl { *; }
-keep class com.shiro.reband.*Dao_Impl { *; }

# AndroidX Health Connect Client
-keep class androidx.health.connect.client.** { *; }
-dontwarn androidx.health.connect.client.**

# ZXing Android Embedded (Barcode Scanner)
-keep class com.journeyapps.barcodescanner.** { *; }
-keep class com.google.zxing.** { *; }
-dontwarn com.google.zxing.**

# osmdroid & OpenStreetMap
-keep class org.osmdroid.** { *; }
-dontwarn org.osmdroid.**

# Vico Charts & Haze
-keep class com.patrykandpatrick.vico.** { *; }
-dontwarn com.patrykandpatrick.vico.**
-dontwarn dev.chrisbanes.haze.**

# Suppress benign JDK/SLF4J warnings from transitive libs
-dontwarn org.slf4j.**
-dontwarn javax.annotation.**
