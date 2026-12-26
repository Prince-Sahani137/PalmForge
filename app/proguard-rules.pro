# PalmForge uses no reflection or native JNI entry points; AndroidX/Compose/Kotlin ship their own
# consumer rules. Keep line numbers for readable crash reports without keeping source names.
-keepattributes SourceFile,LineNumberTable
-renamesourcefileattribute SourceFile

# AndroidX/Compose and org.json are consumed via normal static references; keep the manifest
# components (MainActivity and the three non-exported BroadcastReceivers) as R8 already does.
