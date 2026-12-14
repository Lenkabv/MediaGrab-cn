# MediaGrab — R8 / ProGuard keep rules
-keepattributes *Annotation*, Signature, InnerClasses, EnclosingMethod

# kotlinx.serialization models, enums, and generated serializers
-keepclassmembers class kotlinx.serialization.json.** { *; }
-keep,includedescriptorclasses class media.grab.os.**$$serializer { *; }
-keepclassmembers class media.grab.os.** { *** Companion; }
-keepclasseswithmembers class media.grab.os.** { kotlinx.serialization.KSerializer serializer(...); }
-keep class media.grab.os.data.model.** { *; }
-keep class media.grab.os.data.preferences.AppLanguage { *; }

# youtubedl-android & Jackson mappers (library AAR ships no consumer rules)
-keep class com.yausername.** { *; }
-keepclassmembers class com.yausername.** { *; }
-keep class com.fasterxml.jackson.** { *; }
-keepclassmembers class com.fasterxml.jackson.** { *; }

# Shizuku IPC binder interfaces
-keep class rikka.shizuku.** { *; }

# Apache Commons Compress & Commons IO (youtubedl-android extracts zip.so archives via reflection)
-keep class org.apache.commons.compress.** { *; }
-keepclassmembers class org.apache.commons.compress.** { *; }
-keep class org.apache.commons.io.** { *; }

-dontwarn org.conscrypt.**
-dontwarn org.bouncycastle.**
-dontwarn org.openjsse.**
-dontwarn com.fasterxml.jackson.**
-dontwarn rikka.shizuku.**
-dontwarn org.apache.commons.compress.**
-dontwarn org.apache.commons.io.**
-dontwarn javax.lang.model.**
-dontwarn java.beans.**
