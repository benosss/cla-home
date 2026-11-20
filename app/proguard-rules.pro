# CLA Home release (R8) keep rules.
#
# Manifest components (activities, services, receivers, the Application) are kept automatically.
# Reflection into hidden framework classes (android.app.ActivityView, ActivityOptions, ...) needs no rules:
# framework classes are not part of the APK. Add rules here only for OUR classes reached by reflection or
# by name (file a request in docs/requests/ if you are a builder).

# kotlinx.serialization: the library ships its own rules; these keep our @Serializable models' serializers.
-keepclassmembers @kotlinx.serialization.Serializable class app.clahome.** {
    *** Companion;
    *** INSTANCE;
    kotlinx.serialization.KSerializer serializer(...);
}
-if @kotlinx.serialization.Serializable class app.clahome.**
-keepclassmembers class <1>$Companion {
    kotlinx.serialization.KSerializer serializer(...);
}

# Keep source file and line numbers for readable crash logs (no secrets are in stack traces).
-keepattributes SourceFile,LineNumberTable
-renamesourcefileattribute SourceFile

# I4: no debug/verbose logging in release builds (nothing PII-bearing may reach logcat from a release APK).
# Info/warn/error lines stay; they carry fixed strings and enum names only.
-assumenosideeffects class android.util.Log {
    public static int v(...);
    public static int d(...);
}

# Reflection audit (J4): app.clahome.system.waze.Hidden reflects only into framework classes
# (android.app.ActivityView, android.app.ActivityOptions), which are not in the APK, so they need no keep rules.
# None of our own classes are looked up by name; the ntfy and Open-Meteo JSON models use kotlinx.serialization
# (generated serializers, kept by the rules above), not reflection.
