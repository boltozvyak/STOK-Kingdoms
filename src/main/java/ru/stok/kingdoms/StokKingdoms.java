package ru.stok.kingdoms;

import com.mojang.logging.LogUtils;
import net.minecraft.commands.Commands;
import net.minecraft.network.chat.Component;
import net.neoforged.fml.common.Mod;
import net.neoforged.neoforge.common.NeoForge;
import net.neoforged.neoforge.event.RegisterCommandsEvent;
import org.slf4j.Logger;

@Mod(StokKingdoms.ID)
public final class StokKingdoms {
    public static final String ID = "stokkingdoms";
    static final String VERSION = "0.1.0";
    static final Logger LOG = LogUtils.getLogger();

    public StokKingdoms() {
        NeoForge.EVENT_BUS.addListener(this::register);
        LOG.info("STOK Kingdoms {} loaded. Automatic placement disabled.", VERSION);
    }

    private void register(RegisterCommandsEvent event) {
        event.getDispatcher().register(Commands.literal("stok").requires(source -> source.hasPermission(2))
                .then(Commands.literal("status").executes(context -> {
                    context.getSource().sendSuccess(() -> Component.literal(
                            "STOK Kingdoms " + VERSION + " · поселение не создано · автогенерация выключена"), false);
                    return 1;
                })));
    }
}
