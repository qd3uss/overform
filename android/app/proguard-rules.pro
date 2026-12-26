# The service and the activity are declared in the manifest, R8 keeps those by itself. The release build does not need log lines.
-assumenosideeffects class android.util.Log { public static int i(...); public static int d(...); public static int v(...); }
