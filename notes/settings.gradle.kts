pluginManagement {
    repositories {
        google()
        mavenCentral()
        gradlePluginPortal()
    }
}

dependencyResolutionManagement {
    repositories {
        google()
        mavenCentral()
        // Artifex publishes MuPDF's Android library here, not on Maven Central.
        maven("https://maven.ghostscript.com")
        // Only the SDK and its two legacy dependencies may resolve here. Its metadata and binaries are pinned in gradle/.
        exclusiveContent {
            forRepository { maven("https://repo.boox.com/repository/maven-public/") }
            filter {
                includeGroup("com.onyx.android.sdk")
                // These two dependencies of onyxsdk-base are absent from Maven Central.
                includeVersion("pub.devrel", "easypermissions", "0.2.1")
                includeVersion("com.tencent", "mmkv", "1.0.19")
            }
        }
    }
}

rootProject.name = "epaper-notes"
include(":app")
