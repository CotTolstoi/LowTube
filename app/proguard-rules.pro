# Keep JNI entrypoints and native methods (LameMp3Encoder, QuickJS).
-keepclasseswithmembernames,includedescriptorclasses class * {
    native <methods>;
}
-keep class com.lowtube.android.downloads.LameMp3Encoder { *; }

# Keep @Keep annotated members and Parcelable creators.
-keepattributes *Annotation*,Signature,InnerClasses,EnclosingMethod
-keepnames class * implements androidx.navigation3.runtime.NavKey
-keepclassmembers class * implements android.os.Parcelable {
    public static final android.os.Parcelable$Creator CREATOR;
}

# OkHttp / QuickJS / Media3 optional reflection safety.
-dontwarn okhttp3.**
-dontwarn okio.**
-dontwarn org.conscrypt.**
-dontwarn org.bouncycastle.**
-dontwarn org.openjsse.**
