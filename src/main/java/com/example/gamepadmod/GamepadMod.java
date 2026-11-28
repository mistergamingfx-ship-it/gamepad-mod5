package com.example.gamepadmod;

import net.minecraftforge.fml.common.Mod;
import net.minecraftforge.fml.common.event.FMLPreInitializationEvent;

/**
 * Клиентский мод: поддержка геймпада вместо клавиатуры и мыши (Forge 1.12.2).
 * Вся логика в {@link GamepadHandler}.
 */
@Mod(modid = GamepadMod.MODID,
        name = GamepadMod.NAME,
        version = GamepadMod.VERSION,
        clientSideOnly = true,
        acceptedMinecraftVersions = "[1.12.2]",
        acceptableRemoteVersions = "*")
public class GamepadMod {
    public static final String MODID = "gamepadmod";
    public static final String NAME = "Gamepad Support";
    public static final String VERSION = "1.0.0";

    @Mod.EventHandler
    public void preInit(FMLPreInitializationEvent event) {
        GamepadHandler.configFile = event.getSuggestedConfigurationFile();
    }
}
