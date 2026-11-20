// AGP 8.7 needs JDK 17+, and Gradle 8.10 cannot run on JDK 22+ class files. Fail early with a clear message
// instead of a cryptic "Unsupported class file major version" (Homebrew's JDK 27 is on PATH on the build host).
val javaMajor = JavaVersion.current().majorVersion.toInt()
require(javaMajor in 17..21) {
    "CLA Home needs JDK 17-21 (found $javaMajor). " +
        "export JAVA_HOME=/Library/Java/JavaVirtualMachines/jdk-20.jdk/Contents/Home"
}

pluginManagement {
    repositories {
        google()
        mavenCentral()
        gradlePluginPortal()
    }
}

dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        google()
        mavenCentral()
    }
}

rootProject.name = "cla-home"
include(":app")
