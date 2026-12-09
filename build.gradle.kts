plugins {
    java
}

group = "cn.yvmou"
version = "2.0.0"

java {
    toolchain {
        languageVersion.set(JavaLanguageVersion.of(25))
    }
}

repositories {
    mavenLocal()
    mavenCentral()
    maven("https://repo.papermc.io/repository/maven-public/")
    maven("https://repo.extendedclip.com/content/repositories/placeholderapi/")
}

dependencies {
    compileOnly("io.papermc.paper:paper-api:1.21.4-R0.1-SNAPSHOT")
    compileOnly("me.clip:placeholderapi:2.11.6")
    compileOnly("org.jetbrains:annotations:24.1.0")
    compileOnly("com.github.yvmouX:YLib:2.0.0")
    compileOnly(fileTree("../../生存一区/plugins") {
        include("V*Vault-*.jar")
    })

    // 测试依赖：MockBukkit v1.21 + JUnit 5 + Mockito + SQLite 真实数据库
    testImplementation("com.github.yvmouX:YLib:2.0.0")
    testImplementation("org.mockbukkit.mockbukkit:mockbukkit-v1.21:4.29.0")
    testImplementation("org.junit.jupiter:junit-jupiter:5.11.4")
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")
    testImplementation("org.mockito:mockito-core:5.25.0")
    testImplementation("org.xerial:sqlite-jdbc:3.49.1.0")
    testImplementation("me.clip:placeholderapi:2.11.6")
    testImplementation("org.jetbrains:annotations:24.1.0")
    testImplementation(fileTree("../../生存一区/plugins") {
        include("V*Vault-*.jar")
    })
}

tasks.withType<JavaCompile>().configureEach {
    options.encoding = "UTF-8"
    options.release.set(21)
    options.compilerArgs.add("-parameters")
}

tasks.processResources {
    filteringCharset = "UTF-8"
    filesMatching("plugin.yml") {
        expand(
            "version" to project.version
        )
    }
}

tasks.test {
    useJUnitPlatform()
    jvmArgs("-XX:+EnableDynamicAgentLoading")
    testLogging {
        events("passed", "skipped", "failed")
        showStandardStreams = false
    }
}

tasks.jar {
    archiveFileName.set("YEss-${project.version}.jar")
}
