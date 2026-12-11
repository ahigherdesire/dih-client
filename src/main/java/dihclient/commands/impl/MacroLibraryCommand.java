package dihclient.commands.impl;

import com.mojang.brigadier.builder.LiteralArgumentBuilder;
import dihclient.commands.Command;
import dihclient.commands.DihCommandSource;
import dihclient.gui.screen.DihMacroLibraryScreen;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.ChatScreen;
import net.minecraft.client.gui.screens.Screen;

/** {@code .macrolib}: opens the Public Macro Library. */
public final class MacroLibraryCommand extends Command {
    public MacroLibraryCommand() {
        super("macrolib", "Open the Public Macro Library: browse, inspect, install and share macros.", "macrolibrary", "macrostore");
    }

    @Override
    public void build(LiteralArgumentBuilder<DihCommandSource> root) {
        root.executes(ctx -> {
            Minecraft mc = Minecraft.getInstance();
            mc.execute(() -> {
                Screen current = mc.gui.screen();
                mc.gui.setScreen(new DihMacroLibraryScreen(current instanceof ChatScreen ? null : current));
            });
            return SUCCESS;
        });
    }
}
