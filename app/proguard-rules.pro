# R8 shrinks and optimizes; names stay readable so the diagnostic report's stack traces
# (CrashReportFormatter) need no mapping file. Hilt, Room, Compose and AndroidX bring their own
# consumer rules; manifest components (service, receivers, widgets, activities) are kept by AAPT.
-dontobfuscate
-keepattributes SourceFile,LineNumberTable,*Annotation*,Signature,InnerClasses,EnclosingMethod

# HeadUnitSignalReader reads android.os.SystemProperties by reflection (a framework class, not ours).

# Enum values are persisted and imported by name (settings, alert state): keep the constants.
-keepclassmembers enum com.tpms.app.** {
    <fields>;
    public static **[] values();
    public static ** valueOf(java.lang.String);
}
