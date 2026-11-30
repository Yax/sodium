plugins {
    id("multiloader-platform")

    id("net.fabricmc.fabric-loom") version ("1.18.2")
}

base {
    archivesName = "sodium-fabric"
}

// Test builds (testenv/) pass -Psodium.noFrapi to leave out the Fabric Renderer API implementation.
val supportFrapi: Boolean = BuildConfig.SUPPORT_FRAPI && !providers.gradleProperty("sodium.noFrapi").isPresent

val configurationApiModJava: Configuration = configurations.create("apiJava") {
    isCanBeResolved = true
}

val configurationCommonModJava: Configuration = configurations.create("commonJava") {
    isCanBeResolved = true
}

val configurationFrapiModJava: Configuration = configurations.create("frapiJava") {
    isCanBeResolved = true
}

val configurationApiModSources: Configuration = configurations.create("apiSources") {
    isCanBeResolved = true
}

val configurationCommonModResources: Configuration = configurations.create("commonResources") {
    isCanBeResolved = true
}

val configurationFrapiModResources: Configuration = configurations.create("frapiResources") {
    isCanBeResolved = true
}

dependencies {
    configurationCommonModJava(project(path = ":common", configuration = "commonMainJava"))
    configurationApiModJava(project(path = ":common", configuration = "commonApiJava"))
    configurationCommonModJava(project(path = ":common", configuration = "commonBootJava"))
    if (supportFrapi) configurationFrapiModJava(project(path = ":frapi", configuration = "frapiMainJava"))

    configurationApiModSources(project(path = ":common", configuration = "commonApiSources"))

    configurationCommonModResources(project(path = ":common", configuration = "commonMainResources"))
    configurationCommonModResources(project(path = ":common", configuration = "commonApiResources"))
    configurationCommonModResources(project(path = ":common", configuration = "commonBootResources"))
    if (supportFrapi) configurationFrapiModResources(project(path = ":frapi", configuration = "frapiMainResources"))
}

sourceSets.apply {
    main {
        compileClasspath += configurationCommonModJava
        compileClasspath += configurationApiModJava
        runtimeClasspath += configurationCommonModJava
        runtimeClasspath += configurationApiModJava
        if (supportFrapi) {
            runtimeClasspath += configurationFrapiModJava
        }
    }
}

dependencies {
    minecraft("com.mojang:minecraft:${BuildConfig.MINECRAFT_VERSION}")

    implementation("net.fabricmc:fabric-loader:${BuildConfig.FABRIC_LOADER_VERSION}")

    fun addEmbeddedFabricModule(name: String) {
        val module = fabricApi.module(name, BuildConfig.FABRIC_API_VERSION)
        implementation(module)
        include(module)
    }

    // Fabric API modules
    addEmbeddedFabricModule("fabric-api-base")
    addEmbeddedFabricModule("fabric-block-getter-api-v2")
    addEmbeddedFabricModule("fabric-rendering-v1")

    if (supportFrapi) {
        addEmbeddedFabricModule("fabric-renderer-api-v1")
    }

    addEmbeddedFabricModule("fabric-lifecycle-events-v1")
    addEmbeddedFabricModule("fabric-rendering-fluids-v1")
    addEmbeddedFabricModule("fabric-resource-loader-v0")
    addEmbeddedFabricModule("fabric-resource-loader-v1")
    addEmbeddedFabricModule("fabric-transitive-access-wideners-v1")
}

// Client gametests and benchmarks for the test machine (see testenv/README.md). The "gametest" source set is a
// separate test mod; it is never included in the release jar.
fabricApi {
    configureTests {
        createSourceSet = true
        modId = "sodium-testenv"
        enableGameTests = false
        enableClientGameTests = true
        eula = true
        // testenv/run-tests.sh prepares the run directory itself (options.txt selects the graphics API).
        clearRunDirectory = false
    }
}

dependencies {
    "gametestImplementation"(fabricApi.module("fabric-client-gametest-api-v1", BuildConfig.FABRIC_API_VERSION))
}

// Settings for the clientGameTest run, passed by testenv/run-tests.sh:
//   -Psodium.testenv.graphicsBackend=vulkan|opengl  -> --graphicsBackend (overrides options.txt and the game's
//                                                      fallback to OpenGL after an unexpected shutdown)
//   -Psodium.testenv.vulkanValidation               -> --vulkanValidation
//   any other -Psodium.testenv.<name>=<value>       -> Java system property for the test mod
loom.runs.matching { it.name == "clientGameTest" }.configureEach {
    val testenvProperties = project.properties.filterKeys { it.startsWith("sodium.testenv.") }
    testenvProperties["sodium.testenv.graphicsBackend"]?.let { programArgs("--graphicsBackend", it.toString()) }
    if (testenvProperties.containsKey("sodium.testenv.vulkanValidation")) {
        programArg("--vulkanValidation")
    }
    testenvProperties.forEach { (key, value) -> property(key, value.toString()) }
}

sourceSets.named("gametest") {
    // Tests use Sodium's internals (e.g. SodiumWorldRenderer), which live in the common project.
    compileClasspath += configurationCommonModJava
    compileClasspath += configurationApiModJava
    // The main source set adds these to its own runtime classpath directly, which this source set does not inherit.
    runtimeClasspath += configurationCommonModJava
    runtimeClasspath += configurationApiModJava
    if (supportFrapi) {
        runtimeClasspath += configurationFrapiModJava
    }
}

loom {
    accessWidenerPath.set(file("src/main/resources/sodium-fabric.accesswidener"))

    mixin {
        useLegacyMixinAp = false
    }

    runs {
        named("client") {
            client()
            configName = "Fabric/Client"
            ideConfigGenerated(true)
            runDir("run")
        }
    }
}

tasks {
    jar {
        from(configurationCommonModJava)
        from(configurationApiModJava)
        if (supportFrapi) {
            from(configurationFrapiModJava)
        }
    }

    val apiJar = register<org.gradle.jvm.tasks.Jar>("apiJar") {
        archiveClassifier.set("api")
        from(configurationApiModJava)
        from(sourceSets.main.get().resources)
        destinationDirectory.set(file(rootProject.layout.buildDirectory).resolve("api"))
    }

    val apiSourcesJar = register<org.gradle.jvm.tasks.Jar>("apiSourcesJar") {
        archiveClassifier.set("api-sources")
        from(configurationApiModSources)
        from(sourceSets.main.get().resources)
        destinationDirectory.set(file(rootProject.layout.buildDirectory).resolve("api-sources"))
    }

    jar {
        destinationDirectory.set(file(rootProject.layout.buildDirectory).resolve("mods"))
    }

    processResources {
        inputs.property("supportFrapi", supportFrapi)
        from(configurationCommonModResources)
        if (supportFrapi) {
            from(configurationFrapiModResources)
        } else {
            // Without FRAPI, the mod must not declare its mixin config or claim to provide a renderer.
            filesMatching("fabric.mod.json") {
                filter { line ->
                    if (line.contains("sodium-frapi.mixins.json") || line.contains("contains_renderer")) null else line
                }
            }
        }
    }
}

publishing {
    publications {
        create<MavenPublication>("maven") {
            groupId = project.group as String
            artifactId = rootProject.name + "-" + project.name
            version = version

            from(components["java"])
        }

        create<MavenPublication>("mavenApi") {
            groupId = project.group as String
            artifactId = rootProject.name + "-" + project.name + "-api"
            version = version

            artifact(tasks.named("apiJar")) {
                classifier = null
            }

            artifact(tasks.named("apiSourcesJar")) {
                classifier = "sources"
            }

            pom.packaging = "jar"
        }
    }
}
