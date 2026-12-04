# R8 / ProGuard pravila za Skladišče (Compose + Room + Gson + WorkManager)

-keepattributes Signature,*Annotation*,EnclosingMethod,InnerClasses,SourceFile,LineNumberTable

# Gson & Room podatkovni modeli
-keep class si.skladisce.app.data.** { *; }
-keep class si.skladisce.app.cloud.** { *; }
-keep class si.skladisce.app.scanner.** { *; }
-keep class si.skladisce.app.ble.** { *; }

# WorkManager Worker razredi
-keep class * extends androidx.work.ListenableWorker {
    public <init>(android.content.Context, androidx.work.WorkerParameters);
}
-keepclassmembers class si.skladisce.app.cloud.CloudSyncWorker { *; }
