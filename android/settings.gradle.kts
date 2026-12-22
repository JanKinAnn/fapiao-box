import java.util.Properties

pluginManagement {
    repositories {
        google()
        mavenCentral()
        gradlePluginPortal()
    }
}

plugins {
    id("com.android.application") version "9.1.0" apply false
    id("org.jetbrains.kotlin.android") version "2.4.0" apply false
    id("org.jetbrains.kotlin.plugin.compose") version "2.4.0" apply false
}

val localProps = Properties()
val localPropsFile = file("local.properties")
if (localPropsFile.exists()) {
    localPropsFile.inputStream().use { localProps.load(it) }
}
val apiBaseUrl = (providers.gradleProperty("apiBaseUrl").orNull
    ?: localProps.getProperty("api.base.url")
    ?: System.getenv("API_BASE_URL")
    ?: "")
extra["apiBaseUrl"] = apiBaseUrl

include(":app")