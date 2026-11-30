# WantNote 0.23.0 — R8 full-mode minification & shrinking rules

# Keep Room entities, DAOs, Database & generated implementations
-keep class * extends androidx.room.RoomDatabase
-keep @androidx.room.Entity class * { *; }
-keep @androidx.room.Dao interface * { *; }
-keep class com.davidzhu.wantnote.data.** { *; }

# Keep WorkManager CoroutineWorker subclasses instantiated by reflection
-keep class * extends androidx.work.ListenableWorker {
    public <init>(android.content.Context, androidx.work.WorkerParameters);
}

# Keep ViewModels instantiated by ViewModelProvider
-keep class * extends androidx.lifecycle.ViewModel {
    <init>(...);
}

# Keep Miuix & Compose Multiplatform internals
-keep class top.yukonga.miuix.** { *; }
-dontwarn top.yukonga.miuix.**

# Keep OkHttp / Okio / Conscrypt optional classes without warnings
-dontwarn okhttp3.**
-dontwarn okio.**
-dontwarn org.conscrypt.**
-dontwarn org.openjsse.**
-dontwarn org.bouncycastle.**
-dontwarn javax.annotation.**
-dontwarn java.lang.invoke.**

# Keep kotlinx.coroutines & Kotlin metadata for reflection/Compose
-keepattributes Signature,InnerClasses,EnclosingMethod,RuntimeVisibleAnnotations,RuntimeVisibleParameterAnnotations
-keep class kotlin.Metadata { *; }

# Preserve line numbers for clean crash stack traces
-keepattributes SourceFile,LineNumberTable
-renamesourcefileattribute SourceFile
