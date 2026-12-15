plugins {
    id("dev.kikugie.stonecutter")
}

stonecutter active "26.1.2-neoforge"

stonecutter parameters {
    val (_, loader) = current.project.split('-', limit = 2)
    properties {
        tags(current.version, loader)
    }
    // `//? if neoforge {`, `//? if fabric {`
    constants {
        match(loader, "neoforge", "fabric")
    }
    // Mojang's renames, applied both ways (the source is written for 26.1.2). Structural changes are `//? if >=26.3 {` blocks.
    replacements {
        string(current.parsed >= "26.3") {
            // The open screen moved from Minecraft to Minecraft.gui.
            replace("mc.setScreen(", "mc.gui.setScreen(")
            // Chat moved to the HUD.
            replace("mc.gui.getChat()", "mc.gui.hud.getChat()")
        }
    }
}

// The helper's release build, once for every node's unit tests (HelperProcessTest runs it). Cargo isn't run
// from several nodes at once.
tasks.register<Exec>("cargoBuildHelper") {
    workingDir = file("helper")
    commandLine("cargo", "build", "--locked", "--release")
    inputs.files(fileTree("helper") { include("Cargo.toml", "Cargo.lock", ".cargo/config.toml", "src/**") })
    outputs.file("helper/target/release/p2pjoin-helper")
}
