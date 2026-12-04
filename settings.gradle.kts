pluginManagement {
    repositories {
        mavenCentral()
        gradlePluginPortal()
        maven("https://repo.papermc.io/repository/maven-public/")
    }
    resolutionStrategy {
        eachPlugin {
            // shadow 插件从 Maven Central 解析，避免插件门户重定向到 GitHub
            if (requested.id.id == "com.gradleup.shadow") {
                useModule("com.gradleup.shadow:shadow-gradle-plugin:9.3.0")
            }
        }
    }
}

rootProject.name = "YEss"
