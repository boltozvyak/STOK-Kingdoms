package ru.stok.kingdoms;

import java.io.IOException;
import java.util.*;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.storage.LevelResource;
import static ru.stok.kingdoms.DemoState.Stage;

/** One per Minecraft server, with one opt-in settlement in the Overworld. */
final class VillageRuntime implements AutoCloseable {
    private final ServerLevel level;
    private DemoSession session;
    private PhysicalResidents actors;
    private String failure;
    private String waiting;
    private long retryAt;
    private record Plan(DemoLayout.Anchor anchor,String operator,long expires) {}
    private Plan plan;

    VillageRuntime(MinecraftServer server) {
        level=server.overworld();
        try {
            session=new DemoSession(server.getWorldPath(LevelResource.ROOT));
            if (session.state!=null) actors=new PhysicalResidents(level,session.state);
        } catch (IOException | RuntimeException ex) { fail(ex); }
    }

    private void fail(Exception ex) {
        failure="Поселение остановлено. Проверьте журнал сервера и файлы stokkingdoms/demo-a. Данные не сброшены.";
        StokKingdoms.LOG.error("STOK settlement stopped without resetting its snapshot",ex);
    }

    private String inventory() {
        var s=session.state;
        var w=session.stock;
        return "Камень " + w.stone() + " · руда " + w.ore() + " · смены " + w.shifts()
                + " · мешки " + s.sacks + " · зерно " + s.grain + " · мука " + s.flour
                + " · продано " + s.sold + " · казна " + s.treasury
                + (s.pendingDay>=0 ? " · смена на сверке" : "");
    }

    private String status() {
        String title="STOK Kingdoms " + StokKingdoms.VERSION + " · residents · ";
        if (failure!=null) return title + failure;
        var s=session.state;
        if (s==null) return title + "ID нет · записей 0 · NPC 0 · нет снимка · автогенерация выключена. /stok demo plan";
        String phase=s.paused ? "пауза" : switch (s.stage) {
            case BUILDING -> "строительство";
            case SPAWNING -> "заселение";
            case LIVE -> "работает";
        };
        return title + "ID " + s.id + " · " + phase + " · записей " + s.views().size()
                + " · NPC в мире " + actors.count() + " · день " + (s.day()+1) + " · такт " + s.tick%24000
                + " · " + session.status() + (waiting==null ? "" : " · " + waiting);
    }

    private static int reply(CommandSourceStack source,String text) {
        source.sendSuccess(() -> Component.literal(text),false);
        return 1;
    }
    private static int error(CommandSourceStack source,String text) {
        source.sendFailure(Component.literal(text));
        return 0;
    }

    private static String operator(CommandSourceStack source) {
        return source.getEntity()==null ? source.getTextName() : source.getEntity().getStringUUID();
    }
    int command(CommandSourceStack source,String action) {
        try {
            if (action.equals("status")) return reply(source,status());
            if (failure!=null) return error(source,failure);
            if (source.getLevel()!=level) return error(source,"Демо доступно только в обычном мире.");
            var s=session.state;
            switch (action) {
                case "plan" -> {
                    if (s!=null) return reply(source,status());
                    plan=null;
                    BlockPos p=BlockPos.containing(source.getPosition());
                    if (Math.abs((long)p.getX())>29_999_920 || Math.abs((long)p.getZ())>29_999_920)
                        return error(source,"Слишком близко к краю мира.");
                    var a=new DemoLayout.Anchor(p.getX()+6,p.getY()+1,p.getZ());
                    String issue=new BuildingSite(level,a).check(false);
                    if (issue!=null) return error(source,issue);
                    plan=new Plan(a,operator(source),level.getGameTime()+1200);
                    return reply(source,"Проверено 33×29. Участок от " + p.offset(2,0,-8).toShortString()
                            + " до " + p.offset(34,12,20).toShortString()
                            + ". Два дома, шахта, склад, мельница и ратуша. Мир не изменён. В течение минуты — /stok demo create");
                }
                case "create" -> {
                    if (s==null) {
                        if (plan==null || !plan.operator.equals(operator(source)) || level.getGameTime()>plan.expires)
                            return error(source,"Сначала проверьте участок командой /stok demo plan.");
                        String issue=new BuildingSite(level,plan.anchor).check(false);
                        if (issue!=null) { plan=null; return error(source,issue); }
                        var initial=DemoState.create(plan.anchor,level.getSeed());
                        session.begin(initial);
                        actors=new PhysicalResidents(level,initial);
                        plan=null;
                    }
                    if (session.state.stage!=Stage.LIVE) continueCreation();
                    if (waiting!=null) return error(source,waiting);
                    return reply(source,status());
                }
                case "pause" -> {
                    if (s==null || s.stage!=Stage.LIVE) return error(source,"Заселение ещё не завершено.");
                    s.paused=!s.paused;
                    session.flush();
                    return reply(source,s.paused ? "Смена приостановлена и сохранена. Повтор команды продолжит её."
                            : "Смена продолжена.");
                }
                case "inspect" -> {
                    reply(source,status());
                    if (s!=null) {
                        reply(source,"Вход в первый дом " + s.anchor.x() + " " + s.anchor.y() + " " + s.anchor.z());
                        for (var v:s.views()) reply(source,actors.describe(DemoState.IDS.indexOf(v.id()),v,true));
                        reply(source,inventory());
                    }
                    return 1;
                }
                default -> { return error(source,"Неизвестная команда."); }
            }
        } catch (IOException | RuntimeException ex) { fail(ex); return error(source,failure); }
    }

    private void continueCreation() throws IOException {
        var s=session.state;
        retryAt=level.getGameTime()+100;
        if (s.stage==Stage.BUILDING) {
            waiting=actors.site.build();
            if (waiting!=null) return;
            s.stage=Stage.SPAWNING;
            session.flush();
        }
        if (s.stage==Stage.SPAWNING) {
            waiting=actors.populate();
            if (waiting!=null) return;
            s.stage=Stage.LIVE;
            session.flush();
            StokKingdoms.LOG.info("STOK settlement {} created with {} residents",s.id,actors.count());
        }
    }

    void tick() {
        if (failure!=null || actors==null) return;
        try {
            var s=session.state;
            if (s.stage!=Stage.LIVE) {
                if (level.getGameTime()>=retryAt) continueCreation();
                return;
            }
            boolean event=false;
            if (s.live()) {
                s.advance();
                event=actors.tick();
            }
            session.tick(event);
        } catch (IOException | RuntimeException ex) { fail(ex); }
    }

    void removed(Entity entity) {
        if (failure!=null || actors==null || session.state.stage!=Stage.LIVE) return;
        int i=actors.index(entity);
        if (i<0) return;
        boolean died=entity.getRemovalReason()==Entity.RemovalReason.KILLED;
        if (died ? session.state.death(i) : session.state.availability(i,false)) session.changed();
    }

    String talk(Entity target) {
        if (actors==null || failure!=null) return null;
        int i=actors.index(target);
        if (i<0) return null;
        for (var v:session.state.views()) if (v.id().equals(DemoState.IDS.get(i)))
            return actors.describe(i,v,false) + (v.job().equals("ELDER") ? "\n" + inventory() : "");
        return null;
    }

    @Override public void close() {
        if (session==null) return;
        if (failure!=null) { session.abort(); return; }
        try { session.close(); }
        catch (IOException | RuntimeException ex) { fail(ex); }
    }
}
