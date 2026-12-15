// p2pjoin: join a Minecraft server peer to peer by a code. One source tree for many versions and loaders.
//   helper/                Rust helper (iroh tunnel), one build for all; its six prebuilt binaries in natives/
//   versions/<mc>-<loader> Stonecutter nodes over src/: one jar each, every one carrying the same helpers
pluginManagement {
    repositories {
        mavenCentral()
        gradlePluginPortal()
        maven("https://maven.fabricmc.net/") { name = "FabricMC" }
        maven("https://maven.neoforged.net/releases/") { name = "NeoForged" }
        maven("https://maven.kikugie.dev/releases") { name = "KikuGie Releases" }
    }
}

plugins {
    id("dev.kikugie.stonecutter") version "0.10.1"
    // Fabric Loom across the 26.1 split (remapping before, plain after): https://codeberg.org/KikuGie/loom-back-compat
    id("dev.kikugie.loom-back-compat") version "0.4.3" apply false
    id("net.fabricmc.fabric-loom") version "1.20.2" apply false
    id("org.gradle.toolchains.foojay-resolver-convention") version "1.0.0"
}

stonecutter {
    create(rootProject) {
        /** Nodes `versions/<mc>-<loader>`, each built by `build.<loader>.gradle.kts`. */
        fun match(mc: String, vararg loaders: String) {
            for (loader in loaders) version("$mc-$loader", mc).buildscript("build.$loader.gradle.kts")
        }
        // The versions mc-surf ships: 26.1.2 and 26.3 on both loaders, 26.4 on Fabric only (no stable NeoForge 26.4 yet).
        match("26.1.2", "neoforge", "fabric")
        match("26.3", "neoforge", "fabric")
        match("26.4", "fabric")
        vcsVersion = "26.1.2-neoforge"
    }
}

rootProject.name = "p2pjoin"
