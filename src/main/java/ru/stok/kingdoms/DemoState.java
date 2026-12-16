package ru.stok.kingdoms;

import java.io.*;
import java.nio.ByteBuffer;
import java.util.*;
import java.util.zip.CRC32;
import ru.stok.kingdoms.core.MineLedger;
import ru.stok.residents.Residents;
import ru.stok.residents.Residents.View;

/** Server-thread state. The world owns one demo, never one instance per visiting player. */
final class DemoState {
    private static final int FORMAT = 0x534B4401;
    static final String DIMENSION = "minecraft:overworld";
    static final int COUNT = 5, ALL = (1 << COUNT) - 1;
    static final List<String> IDS = List.of("A.npc.01","A.npc.02","A.npc.03","A.npc.04","A.npc.05");
    static final int[] DURATION = {1200, 500, 750, 1000, 250};
    enum Stage { BUILDING, SPAWNING, LIVE }

    final UUID id;
    final DemoLayout.Anchor anchor;
    final long seed;
    final MineLedger.Profile profile;
    final List<UUID> uuids;
    final Residents residents;
    final int[] worked = new int[COUNT];
    Stage stage = Stage.BUILDING;
    boolean paused;
    long tick, eventNumber, serial;
    long pendingDay = -1;
    int spawned, available = ALL, dead, done;
    // One batch of two sacks. Only completed, physically attended jobs can transform it.
    int treasury = 16, sacks, grain, flour;
    long sold;

    private DemoState(UUID id, DemoLayout.Anchor anchor, long seed, MineLedger.Profile profile,
                      List<UUID> uuids, Residents residents) {
        this.id = id;
        this.anchor = anchor;
        this.seed = seed;
        this.profile = profile;
        this.uuids = List.copyOf(uuids);
        this.residents = residents;
    }

    static DemoState create(DemoLayout.Anchor anchor, long seed) throws IOException {
        var uuids = new ArrayList<UUID>();
        for (int i=0;i<COUNT;i++) uuids.add(UUID.randomUUID());
        var state = new DemoState(UUID.randomUUID(),anchor,seed,MineLedger.Profile.starting(),uuids,
                Residents.create(seed,anchor.sites()));
        state.validate();
        return state;
    }

    List<View> views() { return residents.advance(tick); }
    long day() { return tick / 24000; }
    boolean workingHours() { long t = tick % 24000; return t>=2000 && t<13000; }
    boolean live() { return stage==Stage.LIVE && !paused; }
    boolean present(int index) { return (available & 1<<index)!=0; }
    boolean finished(int index) { return (done & 1<<index)!=0; }
    boolean lost(int index) { return (dead & 1<<index)!=0; }

    void advance() {
        if (!live()) return;
        tick = Math.incrementExact(tick);
        if (tick % 24000 == 0) {
            done = 0;
            Arrays.fill(worked,0);
        }
        residents.advance(tick);
    }

    private boolean event(int index,String kind,String site) {
        boolean accepted = residents.accept(new Residents.Event("demo-"+eventNumber,IDS.get(index),kind,site,tick));
        if (accepted) eventNumber++;
        return accepted;
    }
    boolean availability(int i,boolean loaded) {
        if (lost(i) || loaded==present(i) || !event(i,loaded?"LOAD":"UNLOAD","")) return false;
        available ^= 1<<i;
        return true;
    }
    boolean death(int i) {
        if (lost(i) || !event(i,"DEATH","")) return false;
        dead |= 1<<i;
        available &= ~(1<<i);
        return true;
    }
    boolean arrive(int i, String target) {
        return live() && present(i) && event(i,"ARRIVE",target);
    }

    /** Called once per server tick after a physical position check, never on a command or login. */
    boolean attend(int i, View view, boolean atDesk) {
        if (!live() || !atDesk || !workingHours() || !present(i) || finished(i)
                || !view.id().equals(IDS.get(i)) || !view.phase().equals("WORK")) return false;
        if (worked[i] < DURATION[i]) worked[i]++;
        if (worked[i] < DURATION[i]) return false;
        switch (view.job()) {
            case "MINER" -> {
                if (pendingDay>=0) return false;
                pendingDay=day();
            }
            case "HELPER" -> {
                if (treasury<2 || sacks>14) return false;
                treasury-=2; sacks+=2;
            }
            case "PORTER" -> {
                if (sacks<2 || grain>14) return false;
                sacks-=2; grain+=2;
            }
            case "MILLER" -> {
                if (grain<2 || flour>14) return false;
                grain-=2; flour+=2;
            }
            case "ELDER" -> {
                if (flour<2) return false;
                treasury=Math.addExact(treasury,3); flour-=2; sold+=2;
            }
            default -> throw new IllegalStateException("unknown demo job");
        }
        done |= 1<<i;
        return true;
    }

    void acknowledge(long completed) {
        if (pendingDay < 0 || completed != serial+1) throw new IllegalStateException("unexpected mine acknowledgement");
        serial=completed;
        pendingDay=-1;
    }

    private void validate() throws IOException {
        if (tick<0 || eventNumber<0 || serial<0 || serial>day()+1 || pendingDay < -1 || pendingDay>day()
                || pendingDay==day() && !finished(0) || (spawned|available|dead|done)>>>COUNT!=0
                || (dead&available)!=0 || stage==Stage.LIVE && spawned!=ALL
                || stage==Stage.BUILDING && spawned!=0 || new HashSet<>(uuids).size()!=COUNT)
            throw new IOException("Invalid settlement state");
        if (treasury<0 || sold<0 || sold%2!=0 || sacks<0 || grain<0 || flour<0
                || sacks>16 || grain>16 || flour>16 || (sacks|grain|flour)%2!=0
                || treasury + (long)sacks + grain + flour != 16 + sold/2)
            throw new IOException("Invalid market state");
        var people=views();
        if (people.size()!=COUNT-Integer.bitCount(dead)) throw new IOException("Invalid roster size");
        int seen=0;
        for (View v:people) {
            int i=IDS.indexOf(v.id());
            if (i<0 || lost(i) || (seen & 1<<i)!=0) throw new IOException("Invalid resident id");
            seen|=1<<i;
        }
        for (int i=0;i<COUNT;i++)
            if (worked[i]<0 || worked[i]>DURATION[i] || (finished(i) && worked[i]!=DURATION[i]))
                throw new IOException("Invalid attendance");
    }

    private static void putId(DataOutputStream out, UUID id) throws IOException {
        out.writeLong(id.getMostSignificantBits()); out.writeLong(id.getLeastSignificantBits());
    }
    private static UUID getId(DataInputStream in) throws IOException {
        return new UUID(in.readLong(),in.readLong());
    }

    byte[] encode() throws IOException {
        validate();
        var bytes=new ByteArrayOutputStream();
        try (var out=new DataOutputStream(bytes)) {
            out.writeInt(FORMAT); out.writeInt(DemoLayout.VERSION); out.writeUTF(DIMENSION);
            putId(out,id);
            out.writeInt(anchor.x()); out.writeInt(anchor.y()); out.writeInt(anchor.z()); out.writeLong(seed);
            profile.write(out);
            for (UUID npc:uuids) putId(out,npc);
            out.writeUTF(stage.name()); out.writeBoolean(paused);
            out.writeLong(tick); out.writeLong(eventNumber); out.writeLong(serial); out.writeLong(pendingDay);
            out.writeInt(spawned); out.writeInt(available); out.writeInt(dead); out.writeInt(done);
            for (int time:worked) out.writeInt(time);
            out.writeInt(treasury); out.writeInt(sacks); out.writeInt(grain); out.writeInt(flour); out.writeLong(sold);
            byte[] model=residents.save();
            out.writeInt(model.length); out.write(model);
            CRC32 crc=new CRC32(); crc.update(bytes.toByteArray()); out.writeInt((int)crc.getValue());
        }
        return bytes.toByteArray();
    }

    static DemoState decode(byte[] data) throws IOException {
        if (data.length<8) throw new IOException("Short settlement snapshot");
        int length=data.length-4;
        CRC32 crc=new CRC32(); crc.update(data,0,length);
        if (ByteBuffer.wrap(data).getInt(length)!=(int)crc.getValue()) throw new IOException("Settlement checksum");
        try (var in=new DataInputStream(new ByteArrayInputStream(data,0,length))) {
            if (in.readInt()!=FORMAT || in.readInt()!=DemoLayout.VERSION || !DIMENSION.equals(in.readUTF()))
                throw new IOException("Unknown settlement version or dimension");
            UUID id=getId(in);
            var anchor=new DemoLayout.Anchor(in.readInt(),in.readInt(),in.readInt());
            long seed=in.readLong();
            var profile=MineLedger.Profile.read(in);
            var npcs=new ArrayList<UUID>();
            for (int i=0;i<COUNT;i++) npcs.add(getId(in));
            Stage stage=Stage.valueOf(in.readUTF());
            boolean paused=in.readBoolean();
            long tick=in.readLong(), eventNumber=in.readLong(), serial=in.readLong(), pendingDay=in.readLong();
            int spawned=in.readInt(),available=in.readInt(),dead=in.readInt(),done=in.readInt();
            int[] times=new int[COUNT];
            for (int i=0;i<COUNT;i++) times[i]=in.readInt();
            int treasury=in.readInt(),sacks=in.readInt(),grain=in.readInt(),flour=in.readInt();
            long sold=in.readLong();
            int n=in.readInt();
            if (n<0 || n!=in.available()) throw new IOException("Invalid residents length");
            var state=new DemoState(id,anchor,seed,profile,npcs,Residents.restore(in.readNBytes(n)));
            state.stage=stage; state.paused=paused; state.tick=tick; state.eventNumber=eventNumber;
            state.serial=serial; state.pendingDay=pendingDay; state.spawned=spawned; state.available=available;
            state.dead=dead; state.done=done;
            System.arraycopy(times,0,state.worked,0,COUNT);
            state.treasury=treasury; state.sacks=sacks; state.grain=grain; state.flour=flour; state.sold=sold;
            state.validate();
            return state;
        } catch (IllegalArgumentException ex) { throw new IOException("Invalid settlement snapshot",ex); }
    }
}
