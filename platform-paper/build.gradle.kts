plugins {
    kotlin("jvm")
    kotlin("plugin.serialization")
    id("com.gradleup.shadow")
    id("xyz.jpenilla.run-paper")
    id("org.jetbrains.dokka")
}

val gitCommitHash: String =
    providers
        .exec {
            commandLine("git", "rev-parse", "--short", "HEAD")
        }.standardOutput
        .asText
        .get()
        .trim()

val isNightly: Boolean = providers.gradleProperty("isNightly").orNull?.toBoolean() ?: false

// The nightly marker belongs in the version itself, not only in build-info.properties:
// a JAR named after the bare release version is indistinguishable from that release
// in the server log, /plugins and bug reports.
//
// Read through providers.fileContents rather than File.readText(): only the former is a
// tracked configuration input, so the cache is invalidated when release-please bumps it.
val baseVersion: String =
    providers
        .fileContents(rootProject.layout.projectDirectory.file("version.txt"))
        .asText
        .get()
        .trim()
version = if (isNightly) "$baseVersion-nightly.$gitCommitHash" else baseVersion

repositories {
    maven("https://repo.papermc.io/repository/maven-public/") {
        name = "papermc-repo"
    }
}

// anthy: a WebAssembly build of the kana-kanji converter, vendored under ../anthy.
// The module is consumed through Chicory (a pure-JVM WebAssembly runtime), so the plugin
// stays a plain jar: no JNI, no per-platform native library, no second process.
val anthyAotPackage = "dev/m1sk9/lunaticChat/paper/converter/anthy"
val anthyAotDir = rootProject.layout.projectDirectory.dir("anthy/prebuilt/aot")
val anthyWasmFile = rootProject.layout.projectDirectory.file("anthy/prebuilt/anthy.wasm")

// Resolved only by the regeneration task below, so an ordinary build never needs it.
val chicoryBuildTimeCompiler = configurations.create("chicoryBuildTimeCompiler")

dependencies {
    // Engine module (provides serialization)
    api(project(":engine"))

    // Paper-specific dependencies
    compileOnly("io.papermc.paper:paper-api:26.3.build.273-stable")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-core:1.11.0")
    implementation("io.ktor:ktor-client-core:3.6.2") // Google IME client, update check
    implementation("io.ktor:ktor-client-cio:3.6.2")
    implementation("com.charleskorn.kaml:kaml:0.104.0") // YAML configuration
    implementation("org.jetbrains.kotlin:kotlin-reflect:2.5.0") // Annotation processing

    // anthy via WebAssembly (see ../anthy/README.md). The AOT machine is a class directory
    // rather than a jar: it is produced by ../anthy/README.md's step 2, not published.
    compileOnly(files(anthyAotDir))
    implementation("com.dylibso.chicory:runtime:1.7.5")
    implementation("com.dylibso.chicory:wasm:1.7.5")
    implementation("com.dylibso.chicory:wasi:1.7.5")

    // Test dependencies
    testImplementation("io.papermc.paper:paper-api:26.3.build.273-stable")
    // The anthy engine test instantiates the AOT machine, which is not on the main runtime
    // classpath (it is copied into the jar instead), so give the tests their own copy.
    testRuntimeOnly(files(anthyAotDir))

    chicoryBuildTimeCompiler("com.dylibso.chicory:build-time-compiler-cli-experimental:1.7.5")
    testImplementation("io.mockk:mockk:1.14.13")
    testImplementation("org.jetbrains.kotlinx:kotlinx-coroutines-test:1.11.0")
}

tasks {
    shadowJar {
        archiveClassifier.set("")
        archiveBaseName.set("LunaticChat")
        // The AOT machine is a class directory, not a dependency jar, so Shadow does not pick
        // it up from the classpath on its own.
        from(anthyAotDir) {
            include("**/*.class")
        }
    }

    jar {
        enabled = false
    }

    runServer {
        minecraftVersion("26.2")
    }

    processResources {
        val props =
            mapOf(
                "version" to project.version,
                "gitCommitHash" to gitCommitHash,
                "channel" to if (isNightly) "nightly" else "stable",
            )
        inputs.properties(props)
        filteringCharset = "UTF-8"
        filesMatching("paper-plugin.yml") {
            expand(props)
        }
        filesMatching("build-info.properties") {
            expand(props)
        }
        // The AOT machine loads its module structure from this resource, looked up next to
        // its own class, so it has to land in the same package inside the jar.
        from(anthyAotDir.file("$anthyAotPackage/AnthyAot.meta")) {
            into(anthyAotPackage)
        }
        // The dictionary (22.9 MB) ships with the plugin and is extracted into the data folder
        // the first time the anthy engine starts, so a fresh install needs no manual step.
        // It lives once in the repository, under anthy/, and is copied into the jar from there
        // rather than duplicated into src/main/resources.
        from(rootProject.layout.projectDirectory.file("anthy/prebuilt/anthy.dic")) {
            into("anthy")
        }
    }

    // Regenerates ../anthy/prebuilt/aot from ../anthy/prebuilt/anthy.wasm. Needs network
    // access (the compiler is fetched from Maven Central); see ../anthy/README.md.
    register<JavaExec>("anthyAot") {
        group = "anthy"
        description = "Regenerate the anthy WebAssembly AOT machine (Chicory build-time compiler)"
        classpath = chicoryBuildTimeCompiler
        mainClass.set("com.dylibso.chicory.experimental.compiler.cli.Cli")
        args =
            listOf(
                "--class-dir=${anthyAotDir.asFile}",
                "--wasm-dir=${anthyAotDir.asFile}",
                "--prefix=$anthyAotPackage.AnthyAot",
                anthyWasmFile.asFile.absolutePath,
            )
    }

    // Rebuilds ../anthy/prebuilt/anthy.wasm from anthy's C sources. Needs the wasm toolchain
    // and an anthy-9100 tree; see ../anthy/build-wasm.sh.
    register<Exec>("anthyWasm") {
        group = "anthy"
        description = "Rebuild the anthy WebAssembly module (requires clang with wasm32 + anthy sources)"
        workingDir = rootProject.projectDir
        commandLine("sh", "anthy/build-wasm.sh")
    }

    build {
        dependsOn(shadowJar)
    }
}
