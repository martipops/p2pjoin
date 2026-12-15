// A NeoForge node (versions/<mc>-neoforge): the shared game side from src/main, the NeoForge entry point from
// src/neoforge (plain Java), the helpers, notices and unit tests from the p2pjoin.node plugin (buildSrc).
plugins {
    id("net.neoforged.moddev") version "2.0.149"
    id("p2pjoin.node")
}

val modId = sc.properties["mod.id"]
version = "${sc.properties["mod.version"]}+${sc.current.version}-neoforge"
group = sc.properties["mod.group"]
base.archivesName = modId

java.toolchain.languageVersion = JavaLanguageVersion.of(25)

// Dev runs: run/<node>/<run>, or under P2PJOIN_RUN_DIR (scripts/join-test.sh points it at a scratch folder).
// P2PJOIN_PORT moves the dev server's Minecraft port (default 25565 from server.properties).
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

neoForge {
    version = sc.properties["deps.neo_loader"]
    runs {
        register("client") {
            client()
            gameDirectory = runBase.resolve("client")
            // Dev clients have offline accounts: a world this one opens to P2P goes offline so the
            // second dev client can join (ignored in production; still needs host.allowOpenServer).
            systemProperty("p2pjoin.dev.offlineWorld", "true")
            // touch run/<node>/client/p2pjoin-dev-crash to crash the integrated server's next tick (dev only).
            systemProperty("p2pjoin.dev.crashHook", "true")
            systemProperty("p2pjoin.nativesDir", stagedNatives)
            // -PjoinCode=<code> joins straight away; -PquickWorld=<save folder> opens that world.
            quickJoinCode?.let { programArguments.addAll("--quickPlayMultiplayer", it) }
            findProperty("quickWorld")?.let { programArguments.addAll("--quickPlaySingleplayer", it.toString()) }
        }
        // A second dev client (its own folder and name) to join a world the first one opens to P2P.
        register("client2") {
            client()
            gameDirectory = runBase.resolve("client2")
            systemProperty("p2pjoin.nativesDir", stagedNatives)
            programArguments.addAll("--username", "Dev2")
            quickJoinCode?.let { programArguments.addAll("--quickPlayMultiplayer", it) }
        }
        register("server") {
            server()
            gameDirectory = runBase.resolve("server")
            systemProperty("p2pjoin.nativesDir", stagedNatives)
            programArguments.add("--nogui")
            devPort?.let { programArguments.addAll("--port", it) }
        }
        configureEach {
            logLevel = org.slf4j.event.Level.INFO
            // A Gradle daemon started outside the desktop session has no display: default to the usual desktop ones
            // (scripts/join-test.sh sets DISPLAY to its own Xvfb).
            if (headless) {
                environment("DISPLAY", System.getenv("DISPLAY") ?: error("P2PJOIN_HEADLESS needs DISPLAY (an Xvfb)"))
                environment("XDG_SESSION_TYPE", "x11")
            } else {
                environment("WAYLAND_DISPLAY", System.getenv("WAYLAND_DISPLAY") ?: "wayland-1")
                environment("DISPLAY", System.getenv("DISPLAY") ?: ":0")
            }
            runXmx?.let { jvmArgument("-Xmx$it") }
        }
    }
    mods {
        register(modId) {
            sourceSet(sourceSets.main.get())
        }
    }
    addModdingDependenciesTo(sourceSets.test.get())
}
tasks.matching { it.name in listOf("runClient", "runClient2", "runServer") }.configureEach { dependsOn("stageNatives") }

// The NeoForge entry point (plain Java, no Stonecutter comments): the shared game code in src/main reaches the
// loader only through Platform and Config.
sourceSets.main.get().java.srcDir(rootProject.file("src/neoforge/java"))

val generateModMetadata = tasks.register<ProcessResources>("generateModMetadata") {
    val props = mapOf(
        "minecraft_version_range" to sc.properties["mod.mc_compat"],
        "neo_version" to sc.properties["deps.neo_loader"],
        "mod_id" to modId,
        "mod_name" to sc.properties["mod.name"],
        "mod_license" to sc.properties["mod.license"],
        "mod_version" to sc.properties["mod.version"],
    )
    inputs.properties(props)
    expand(props)
    from(rootProject.file("src/neoforge/templates"))
    into(layout.buildDirectory.dir("generated/sources/modMetadata"))
}
sourceSets.main.get().resources.srcDir(generateModMetadata)
neoForge.ideSyncTask(generateModMetadata)

tasks.withType<JavaCompile>().configureEach {
    options.encoding = "UTF-8"
}
