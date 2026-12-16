package ru.stok.kingdoms;

import java.util.*;
import net.minecraft.ChatFormatting;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.*;
import net.minecraft.world.entity.npc.Villager;
import net.minecraft.world.entity.npc.VillagerProfession;
import net.minecraft.world.phys.Vec3;
import ru.stok.residents.Residents.View;
import static ru.stok.kingdoms.DemoLayout.*;
import static ru.stok.kingdoms.DemoState.COUNT;

/** Actors are ordinary saved villagers. No custom client registry, packet or chunk ticket. */
final class PhysicalResidents {
    static final String TAG = "stokkingdoms.demo";
    private static final String[] NAMES = {"Данила", "Лука", "Марфа", "Ефим", "Дарья"};
    private static final String[] ROLES = {"Шахтёр", "Носильщик", "Мельник", "Староста", "Помощник"};
    private static final VillagerProfession[] LOOK = {VillagerProfession.MASON, VillagerProfession.LEATHERWORKER,
            VillagerProfession.FARMER, VillagerProfession.LIBRARIAN, VillagerProfession.SHEPHERD};
    private static final ChatFormatting[] COLOR = {ChatFormatting.AQUA, ChatFormatting.YELLOW,
            ChatFormatting.GREEN, ChatFormatting.GOLD, ChatFormatting.LIGHT_PURPLE};
    private final ServerLevel level;
    private final DemoState state;
    final BuildingSite site;
    private final Walker[] walkers = new Walker[COUNT];

    PhysicalResidents(ServerLevel level, DemoState state) {
        this.level=level;
        this.state=state;
        this.site=new BuildingSite(level,state.anchor);
        Arrays.setAll(walkers, i -> new Walker());
    }

    static String name(int i) { return NAMES[i] + " · " + ROLES[i]; }
    static String siteName(String target) {
        return switch (target) {
            case "house_a_01" -> "первый дом";
            case "house_a_02" -> "второй дом";
            case "mine_a" -> "шахта";
            case "mill_a" -> "мельница";
            case "hall_a" -> "ратуша";
            case "warehouse_a" -> "склад";
            default -> target;
        };
    }

    int index(Entity entity) {
        return entity instanceof Villager && entity.getTags().contains(TAG) && entity.level()==level
                ? state.uuids.indexOf(entity.getUUID()) : -1;
    }

    Villager lookup(int i) {
        Entity found=level.getEntity(state.uuids.get(i));
        if (found==null) return null;
        if (index(found)!=i) throw new IllegalStateException("UUID collision for " + DemoState.IDS.get(i));
        return (Villager)found;
    }

    int count() {
        int count=0;
        for (int i=0;i<COUNT;i++) {
            Villager villager=lookup(i);
            if (villager!=null && villager.isAlive()) count++;
        }
        return count;
    }

    // Never called in LIVE, including after a chunk unload. A missing loaded UUID is not a death.
    String populate() {
        if (state.stage!=DemoState.Stage.SPAWNING) throw new IllegalStateException("not spawning");
        if (!site.ready(true)) return "Ожидание загрузки всех чанков поселения.";
        for (int i=0;i<COUNT;i++) {
            Villager villager=lookup(i);
            if (villager==null) {
                if ((state.spawned & 1<<i)!=0) return "Ожидание сохранённого жителя " + DemoState.IDS.get(i);
                Spot slot=destination(i,false);
                if (!site.open(slot)) return "Занято место жителя " + site.position(slot).toShortString();
                BlockPos feet=site.position(slot);
                villager=EntityType.VILLAGER.create(level);
                if (villager==null) return "Не удалось создать жителя.";
                villager.setUUID(state.uuids.get(i));
                villager.addTag(TAG);
                villager.addTag(DemoState.IDS.get(i));
                villager.setVillagerData(villager.getVillagerData().setProfession(LOOK[i]));
                villager.setPersistenceRequired();
                villager.setCanPickUpLoot(false);
                villager.setNoAi(true);
                villager.setCustomName(Component.literal(name(i)).withStyle(COLOR[i]));
                villager.setCustomNameVisible(true);
                // Only the spawn location is set directly. Every subsequent step uses collision movement.
                villager.moveTo(feet.getX()+0.5,feet.getY(),feet.getZ()+0.5,0,0);
                if (!level.noCollision(villager) || !level.addFreshEntity(villager))
                    return "Место появления недоступно для " + name(i);
            }
            state.spawned |= 1<<i;
        }
        return null;
    }

    String describe(int i, View person, boolean debug) {
        Villager actor=lookup(i);
        String phase;
        if (actor==null || !state.present(i)) phase="вне активной зоны";
        else if (state.paused) phase="пауза";
        else if (walkers[i].waiting) phase="ждёт свободный путь";
        else if (walkers[i].moving || person.phase().equals("TRAVEL")) phase="в пути";
        else if (person.phase().equals("HOME")) phase="дома";
        else if (state.finished(i)) phase="работа завершена";
        else if (state.worked[i]>=DemoState.DURATION[i]) phase="ждёт сырьё или место";
        else phase="работает " + state.worked[i] + "/" + DemoState.DURATION[i];
        return name(i) + " · " + siteName(person.target()) + " · " + phase +
                (debug ? " · " + person.id() + " · " + state.uuids.get(i)
                        + (actor==null ? "" : " · " + actor.blockPosition().toShortString()) : "");
    }

    /** Returns true on durable events. Merely being in a loaded chunk earns nothing. */
    boolean tick() {
        boolean changed=false;
        for (View person:state.views()) {
            int i=DemoState.IDS.indexOf(person.id());
            Villager v=lookup(i);
            if (v!=null && v.isDeadOrDying()) {
                changed |= state.death(i);
                continue;
            }
            boolean active=v!=null && v.isAlive() && level.isPositionEntityTicking(v.blockPosition());
            changed |= state.availability(i,active);
            if (!active) {
                walkers[i].reset();
                continue;
            }
            Spot target=destination(i,state.workingHours());
            boolean atDesk=walkers[i].walk(v,target,state.tick);
            if (atDesk && person.phase().equals("TRAVEL")) {
                changed |= state.arrive(i,person.target());
            } else {
                changed |= state.attend(i,person,atDesk);
            }
        }
        return changed;
    }

    private final class Walker {
        private final ArrayDeque<Spot> path=new ArrayDeque<>();
        private Spot goal;
        private long retry;
        private int stuck;
        private boolean waiting,moving;

        void reset() {
            goal=null;
            path.clear();
            waiting=false; moving=false; stuck=0; retry=0;
        }

        private void waitForPath(long tick) {
            path.clear();
            waiting=true; moving=false;
            retry=tick+60;
            stuck=0;
        }

        private Vec3 center(Spot spot) { return Vec3.atBottomCenterOf(site.position(spot)); }

        boolean walk(Villager entity,Spot target,long tick) {
            if (!target.equals(goal)) {
                reset();
                goal=target;
            }
            if (tick<retry) return false;
            if (entity.isPassenger() || Math.abs(entity.getY()-state.anchor.y())>0.2) {
                waitForPath(tick);
                return false;
            }
            Vec3 pos=entity.position();
            if (pos.distanceToSqr(center(target))<0.09 && site.open(target)) {
                path.clear(); waiting=false; moving=false; stuck=0;
                return true;
            }
            Spot start=site.relative(entity.blockPosition());
            if (!start.inside()) { waitForPath(tick); return false; }
            while (!path.isEmpty() && pos.distanceToSqr(center(path.getFirst()))<0.0064) path.removeFirst();
            if (path.isEmpty()) {
                if (start.equals(target) && site.open(target)) path.add(target);
                else path.addAll(route(start,target,site::open));
            }
            if (path.isEmpty() || !site.open(path.getFirst())) { waitForPath(tick); return false; }
            Vec3 delta=center(path.getFirst()).subtract(pos).multiply(1,0,1);
            if (delta.lengthSqr()>3.25) { waitForPath(tick); return false; }
            float yaw=(float)Math.toDegrees(Math.atan2(-delta.x,delta.z));
            entity.setYRot(yaw); entity.setYBodyRot(yaw); entity.setYHeadRot(yaw);
            waiting=false; moving=true;
            entity.move(MoverType.SELF,delta.normalize().scale(Math.min(0.105,delta.length())));
            if (entity.position().distanceToSqr(pos)<0.0001) {
                if (++stuck>=12) waitForPath(tick);
            } else stuck=0;
            return false;
        }
    }
}
