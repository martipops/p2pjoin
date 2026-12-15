// A Fabric node (versions/<mc>-fabric): the shared game side from src/main, the Fabric entry points from
// src/fabric (plain Java), the helpers, notices and unit tests from the p2pjoin.node plugin (buildSrc).
plugins {
    // Picks the Loom variant for the version: remapping (Mojang names) before 26.1, plain from 26.1 on.
    id("dev.kikugie.loom-back-compat")
    id("p2pjoin.node")
}

val modId = sc.properties["mod.id"]
version = "${sc.properties["mod.version"]}+${sc.current.version}-fabric"
group = sc.properties["mod.group"]
base.archivesName = modId

java.toolchain.languageVersion = JavaLanguageVersion.of(25)

// Dev runs: run/<node>/<run>, or under P2PJOIN_RUN_DIR (scripts/join-test.sh); P2PJOIN_PORT moves the dev server.
val runBase = System.getenv("P2PJOIN_RUN_DIR")?.let { file(it) } ?: rootProject.file("run/${project.name}")
val devPort = System.getenv("P2PJOIN_PORT")
// The code to join: -PjoinCode, or P2PJOIN_JOIN_CODE (scripts/join-test.sh, so it isn't on a command line).
val joinCode = findProperty("joinCode")?.toString() ?: System.getenv("P2PJOIN_JOIN_CODE")
// P2PJOIN_JOIN_VIA=screen: the client joins through its Join by code screen instead (it reads P2PJOIN_JOIN_CODE
// itself, dev only), so the code isn't on the command line and the screen's own path is tested.
val quickJoinCode = joinCode.takeIf { System.getenv("P2PJOIN_JOIN_VIA") != "screen" }
// P2PJOIN_HEADLESS=1 (scripts/join-test.sh): the client draws only into the Xvfb in DISPLAY, never the desktop's
// Wayland session; P2PJOIN_RUN_XMX caps each run's heap.
val headless = System.getenv("P2PJOIN_HEADLESS") == "1"
val runXmx = System.getenv("P2PJOIN_RUN_XMX")
val stagedNatives = layout.buildDirectory.dir("natives-staged/natives").get().asFile.absolutePath

dependencies {
    // Only the Fabric API modules used.
    fun fapi(vararg modules: String) {
        for (it in modules) modImplementation(fabricApi.module(it, sc.properties["deps.fabric_api"]))
    }
    minecraft("com.mojang:minecraft:${sc.current.version}")
    loomx.applyMojangMappings()
    modImplementation("net.fabricmc:fabric-loader:${sc.properties["deps.fabric_loader"]}")
    fapi("fabric-api-base", "fabric-lifecycle-events-v1", "fabric-command-api-v2", "fabric-screen-api-v1")
}

loom {
    fabricModJsonPath = rootProject.file("src/fabric/resources/fabric.mod.json")
    runs {
        named("client") {
            runDir = runBase.resolve("client").relativeTo(projectDir).path
            property("p2pjoin.dev.offlineWorld", "true")
            property("p2pjoin.dev.crashHook", "true")
            property("p2pjoin.nativesDir", stagedNatives)
            quickJoinCode?.let { programArgs("--quickPlayMultiplayer", it) }
            findProperty("quickWorld")?.let { programArgs("--quickPlaySingleplayer", it.toString()) }
        }
        register("client2") {
            client()
            runDir = runBase.resolve("client2").relativeTo(projectDir).path
            property("p2pjoin.nativesDir", stagedNatives)
            programArgs("--username", "Dev2")
            quickJoinCode?.let { programArgs("--quickPlayMultiplayer", it) }
        }
        named("server") {
            runDir = runBase.resolve("server").relativeTo(projectDir).path
            property("p2pjoin.nativesDir", stagedNatives)
            devPort?.let { programArgs("--port", it) }
        }
    }
    runs.configureEach {
        if (headless) {
            environmentVariable("DISPLAY", System.getenv("DISPLAY") ?: error("P2PJOIN_HEADLESS needs DISPLAY (an Xvfb)"))
            environmentVariable("XDG_SESSION_TYPE", "x11")
        } else {
            // A Gradle daemon started outside the desktop session has no display: default to the usual desktop ones.
            environmentVariable("WAYLAND_DISPLAY", System.getenv("WAYLAND_DISPLAY") ?: "wayland-1")
            environmentVariable("DISPLAY", System.getenv("DISPLAY") ?: ":0")
        }
        runXmx?.let { vmArg("-Xmx$it") }
    }
}
tasks.matching { it.name in listOf("runClient", "runClient2", "runServer") }.configureEach { dependsOn("stageNatives") }

sourceSets.main.get().java.srcDir(rootProject.file("src/fabric/java"))
sourceSets.main.get().resources.srcDir(rootProject.file("src/fabric/resources"))

tasks.withType<JavaCompile>().configureEach {
    options.encoding = "UTF-8"
}

tasks.named<ProcessResources>("processResources") {
    val props = mapOf(
        "id" to modId,
        "name" to sc.properties["mod.name"],
        "version" to sc.properties["mod.version"],
        "license" to sc.properties["mod.license"],
        "minecraft" to sc.properties["mod.mc_compat"],
        "loader" to sc.properties["deps.fabric_loader"],
    )
    inputs.properties(props)
    filesMatching(listOf("fabric.mod.json")) { expand(props) }
}
