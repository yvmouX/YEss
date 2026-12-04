plugins {
    java
    id("com.gradleup.shadow") version "9.3.0"
}

group = "cn.yvmou"
version = "2.0.0"

val ylibRepoDir = layout.projectDirectory.dir("../../wiki/YLib").asFile
val ylibPatchDir = layout.projectDirectory.dir("../../ylib补丁").asFile

fun resolveYLibVersion(): String {
    val fallback = "1.0.0-beta10"
    val props = File(ylibRepoDir, "gradle.properties")
    if (!props.isFile) return fallback
    return try {
        props.readLines(Charsets.UTF_8)
            .map { it.trim() }
            .firstOrNull { it.startsWith("version=") }
            ?.substringAfter("=")
            ?.trim()
            ?.takeIf { it.isNotEmpty() }
            ?: fallback
    } catch (_: Throwable) {
        fallback
    }
}

fun runGit(dir: File, vararg args: String): String? {
    if (!dir.isDirectory) return null
    return try {
        val proc = ProcessBuilder("git", "-C", dir.absolutePath, *args)
            .redirectErrorStream(true)
            .start()
        val output = proc.inputStream.bufferedReader(Charsets.UTF_8).readText().trim()
        if (proc.waitFor() == 0 && output.isNotEmpty()) output else null
    } catch (_: Throwable) {
        null
    }
}

fun resolveYLibCommit(): String {
    val raw = runGit(ylibRepoDir, "rev-parse", "HEAD") ?: return "unknown"
    return raw.lineSequence()
        .map { it.trim() }
        .lastOrNull { it.matches(Regex("^[0-9a-f]{40}$")) }
        ?: "unknown"
}

fun resolveYLibBranch(): String {
    return runGit(ylibRepoDir, "rev-parse", "--abbrev-ref", "HEAD") ?: "unknown"
}

fun resolveYLibPatches(): String {
    if (!ylibPatchDir.isDirectory) return "none"
    val patches = ylibPatchDir.listFiles { f -> f.isFile && f.name.endsWith(".patch") }
        ?.map { it.name }
        ?.sorted()
        .orEmpty()
    return if (patches.isEmpty()) "none" else patches.joinToString(",")
}

val ylibVersion = resolveYLibVersion()
val ylibBranch = resolveYLibBranch()
val ylibCommit = resolveYLibCommit()
val ylibCommitShort = if (ylibCommit == "unknown") "unknown" else ylibCommit.take(7)
val ylibPatches = resolveYLibPatches()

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
    compileOnly(fileTree("../../生存一区/plugins") {
        include("V*Vault-*.jar")
    })

    // YLib 框架（通过 shadowJar 重定位至 cn.yvmou.yess.lib.ylib，避免与其它插件冲突）
    implementation("com.github.yvmouX:YLib:$ylibVersion")

    // 测试依赖：MockBukkit v1.21 + JUnit 5 + Mockito + SQLite 真实数据库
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

val generateYLibProvenance = tasks.register("generateYLibProvenance") {
    val outFile = layout.buildDirectory.file("generated/ylib-meta/META-INF/ylib-version.properties")
    inputs.property("ylibVersion", ylibVersion)
    inputs.property("ylibBranch", ylibBranch)
    inputs.property("ylibCommit", ylibCommit)
    inputs.property("ylibPatches", ylibPatches)
    outputs.file(outFile)
    doLast {
        val target = outFile.get().asFile
        target.parentFile.mkdirs()
        target.writeText(
            listOf(
                "ylib.repository=https://github.com/yvmouX/YLib",
                "ylib.version=$ylibVersion",
                "ylib.branch=$ylibBranch",
                "ylib.commit=$ylibCommit",
                "ylib.commit.short=$ylibCommitShort",
                "ylib.patches=$ylibPatches"
            ).joinToString("\n") + "\n",
            Charsets.UTF_8
        )
    }
}

tasks.processResources {
    dependsOn(generateYLibProvenance)
    from(layout.buildDirectory.dir("generated/ylib-meta"))
    filteringCharset = "UTF-8"
    filesMatching("plugin.yml") {
        expand(
            "version" to project.version,
            "ylibVersion" to ylibVersion,
            "ylibCommit" to ylibCommitShort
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
    enabled = false
}

tasks.shadowJar {
    archiveClassifier.set("")
    archiveFileName.set("YEss-${project.version}.jar")
    mergeServiceFiles()
    relocate("cn.yvmou.ylib", "cn.yvmou.yess.lib.ylib")
    exclude("net/kyori/**")
    exclude("META-INF/MANIFEST.MF", "META-INF/*.SF", "META-INF/*.DSA", "META-INF/*.RSA", "module-info.class")
    manifest {
        attributes(
            "YLib-Repository" to "https://github.com/yvmouX/YLib",
            "YLib-Version" to ylibVersion,
            "YLib-Branch" to ylibBranch,
            "YLib-Commit" to ylibCommit,
            "YLib-Commit-Short" to ylibCommitShort,
            "YLib-Patches" to ylibPatches
        )
    }
}

tasks.build {
    dependsOn(tasks.shadowJar)
}
