package net.martipops.p2pjoin.mixin;

import net.minecraft.commands.CommandSource;
import net.minecraft.commands.CommandSourceStack;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

/** Who sent a command (the console, RCON, a player): private in vanilla, public only through NeoForge's access transformer. */
@Mixin(CommandSourceStack.class)
public interface CommandSourceStackAccessor {
    @Accessor(value = "source", remap = false)
    CommandSource p2pjoin$source();
}
