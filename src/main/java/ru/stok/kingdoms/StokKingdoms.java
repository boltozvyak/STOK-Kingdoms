package ru.stok.kingdoms;

import com.mojang.logging.LogUtils;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.network.chat.Component;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResult;
import net.neoforged.fml.common.Mod;
import net.neoforged.neoforge.common.NeoForge;
import net.neoforged.neoforge.event.RegisterCommandsEvent;
import net.neoforged.neoforge.event.entity.EntityLeaveLevelEvent;
import net.neoforged.neoforge.event.entity.player.PlayerInteractEvent;
import net.neoforged.neoforge.event.server.ServerStartedEvent;
import net.neoforged.neoforge.event.server.ServerStoppingEvent;
import net.neoforged.neoforge.event.tick.ServerTickEvent;
import org.slf4j.Logger;

@Mod(StokKingdoms.ID)
public final class StokKingdoms {
    public static final String ID = "stokkingdoms";
    static final String VERSION = "0.1.0";
    static final Logger LOG = LogUtils.getLogger();
    private VillageRuntime runtime;

    public StokKingdoms() {
        var bus=NeoForge.EVENT_BUS;
        bus.addListener(this::register);
        bus.addListener(this::start);
        bus.addListener(this::tick);
        bus.addListener(this::leave);
        bus.addListener(this::interact);
        bus.addListener(this::stop);
        LOG.info("STOK Kingdoms {} loaded. Automatic placement disabled.", VERSION);
    }

    private void register(RegisterCommandsEvent event) {
        var demo=Commands.literal("demo");
        for (String action:new String[]{"plan","create","inspect","pause"})
            demo.then(Commands.literal(action).executes(context -> execute(context.getSource(),action)));
        event.getDispatcher().register(Commands.literal("stok").requires(source -> source.hasPermission(2))
                .then(Commands.literal("status").executes(context -> execute(context.getSource(),"status")))
                .then(demo));
    }

    private int execute(CommandSourceStack source,String action) {
        if (runtime!=null) return runtime.command(source,action);
        source.sendFailure(Component.literal("Мир ещё загружается."));
        return 0;
    }

    private void start(ServerStartedEvent event) { runtime=new VillageRuntime(event.getServer()); }
    private void tick(ServerTickEvent.Post event) { if (runtime!=null) runtime.tick(); }
    private void leave(EntityLeaveLevelEvent event) {
        if (!event.getLevel().isClientSide() && runtime!=null) runtime.removed(event.getEntity());
    }
    private void interact(PlayerInteractEvent.EntityInteract event) {
        if (event.getLevel().isClientSide() || runtime==null) return;
        String text=runtime.talk(event.getTarget());
        if (text==null) return;
        event.setCanceled(true);
        event.setCancellationResult(InteractionResult.CONSUME);
        if (event.getHand()==InteractionHand.MAIN_HAND)
            event.getEntity().sendSystemMessage(Component.literal(text));
    }
    private void stop(ServerStoppingEvent event) {
        if (runtime!=null) runtime.close();
        runtime=null;
    }
}
