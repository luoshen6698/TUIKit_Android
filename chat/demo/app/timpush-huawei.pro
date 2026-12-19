# com.tencent.timpush:huawei:9.0.7652 consumer rules without its global warning suppression.
# Recheck against the AAR when updating TIMPush.
-keepattributes *Annotation*
-keepattributes Exceptions
-keepattributes InnerClasses
-keepattributes Signature
-keepattributes SourceFile,LineNumberTable
-keep class com.huawei.hianalytics.** { *; }
-keep class com.huawei.updatesdk.** { *; }
-keep class com.huawei.hms.** { *; }
