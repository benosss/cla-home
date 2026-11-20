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
