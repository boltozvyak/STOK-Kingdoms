package ru.stok.residents;

import java.io.*;
import java.nio.ByteBuffer;
import java.util.*;
import java.util.zip.CRC32;

/** Residents-v1, five-person settlement. All changes come from the server thread. */
public final class Residents {
    public record Site(String id, int x, int y, int z, int capacity) {}
    public record View(String id, String home, String job, String target, String phase) {}
    public record Event(String id, String npc, String kind, String site, long tick) {}

    private static final int FORMAT = 0x53524D01;
    private static final Map<String, Integer> NEED = Map.of(
            "house_a_01", 4, "house_a_02", 1, "mine_a", 1,
            "warehouse_a", 2, "mill_a", 1, "hall_a", 1);
    private static final String[] JOB = {"MINER", "PORTER", "MILLER", "ELDER", "HELPER"};
    private static final String[] WORK = {"mine_a", "warehouse_a", "mill_a", "hall_a", "warehouse_a"};
    private static final class Person {
        final String id, home, job, work;
        boolean alive = true, available = true, arrived = true;
        Person(int i) {
            id = "A.npc.0" + (i + 1);
            home = i < 4 ? "house_a_01" : "house_a_02";
            job = JOB[i];
            work = WORK[i];
        }
    }

    private final long seed;
    private final List<Site> sites;
    private final Map<String, Person> roster = new LinkedHashMap<>();
    private final Set<String> accepted = new LinkedHashSet<>();
    private long now = -1;
    private List<View> cached;

    private Residents(long seed, List<Site> sites) {
        this.seed = seed;
        if (sites == null || sites.size() != NEED.size()) throw new IllegalArgumentException("site count");
        Set<String> ids = new HashSet<>();
        for (Site site : sites) {
            if (site == null || site.id == null || !NEED.containsKey(site.id) ||
                    !ids.add(site.id) || site.capacity < NEED.get(site.id))
                throw new IllegalArgumentException("site or capacity");
        }
        this.sites = sites.stream().sorted(Comparator.comparing(Site::id)).toList();
        for (int i = 0; i < JOB.length; i++) {
            Person p = new Person(i);
            roster.put(p.id, p);
        }
    }

    public static Residents create(long seed, List<Site> sites) { return new Residents(seed, sites); }

    private static boolean workingHours(long tick) {
        long daytime = tick % 24000;
        return daytime >= 2000 && daytime < 13000;
    }

    // A night spans midnight. Skipping two transitions never counts as an arrival.
    private static long journey(long tick) {
        long daytime = tick % 24000;
        return tick / 24000 * 2 + (daytime < 2000 ? 0 : daytime < 13000 ? 1 : 2);
    }

    public List<View> advance(long tick) {
        if (tick < 0 || tick < now) throw new IllegalArgumentException("time moved backwards");
        if (journey(tick) != journey(Math.max(0, now))) {
            for (Person p : roster.values()) p.arrived = false;
            cached = null;
        }
        now = tick;
        if (cached == null) {
            boolean work = workingHours(now);
            cached = roster.values().stream().filter(p -> p.alive)
                    .map(p -> new View(p.id, p.home, p.job, work ? p.work : p.home,
                            !p.arrived ? "TRAVEL" : work ? "WORK" : "HOME")).toList();
        }
        return cached;
    }

    public boolean accept(Event event) {
        if (event == null || now < 0 || event.tick != now || event.id == null || event.id.isBlank()
                || event.id.length() > 256 || accepted.contains(event.id) || event.kind == null
                || event.site == null) return false;
        Person p = roster.get(event.npc);
        if (p == null || !p.alive || (!event.kind.equals("ARRIVE") && !event.site.isEmpty())) return false;
        switch (event.kind) {
            case "ARRIVE" -> {
                if (!p.available || p.arrived || !event.site.equals(workingHours(now) ? p.work : p.home)) return false;
                p.arrived = true;
            }
            case "UNLOAD" -> {
                if (!p.available) return false;
                p.available = false;
            }
            case "LOAD" -> {
                if (p.available) return false;
                p.available = true;
            }
            case "DEATH" -> {
                p.alive = false;
                p.available = false;
            }
            default -> { return false; }
        }
        accepted.add(event.id);
        cached = null;
        return true;
    }

    public byte[] save() {
        var bytes = new ByteArrayOutputStream();
        try (var out = new DataOutputStream(bytes)) {
            out.writeInt(FORMAT);
            out.writeLong(seed);
            out.writeLong(now);
            for (Site s : sites) {
                out.writeUTF(s.id);
                out.writeInt(s.x); out.writeInt(s.y); out.writeInt(s.z); out.writeInt(s.capacity);
            }
            for (Person p : roster.values())
                out.writeByte((p.alive ? 1 : 0) | (p.available ? 2 : 0) | (p.arrived ? 4 : 0));
            out.writeInt(accepted.size());
            for (String id : accepted) out.writeUTF(id);
            CRC32 crc = new CRC32();
            crc.update(bytes.toByteArray());
            out.writeInt((int) crc.getValue());
            return bytes.toByteArray();
        } catch (IOException impossible) { throw new UncheckedIOException(impossible); }
    }

    public static Residents restore(byte[] snapshot) {
        if (snapshot == null || snapshot.length < 8) throw new IllegalArgumentException("short snapshot");
        int length = snapshot.length - 4;
        CRC32 crc = new CRC32();
        crc.update(snapshot, 0, length);
        if ((int) crc.getValue() != ByteBuffer.wrap(snapshot).getInt(length))
            throw new IllegalArgumentException("resident checksum");
        try (var in = new DataInputStream(new ByteArrayInputStream(snapshot, 0, length))) {
            if (in.readInt() != FORMAT) throw new IllegalArgumentException("resident version");
            long seed = in.readLong(), tick = in.readLong();
            if (tick < -1) throw new IllegalArgumentException("resident clock");
            var sites = new ArrayList<Site>();
            for (int i = 0; i < NEED.size(); i++)
                sites.add(new Site(in.readUTF(), in.readInt(), in.readInt(), in.readInt(), in.readInt()));
            Residents restored = create(seed, sites);
            restored.now = tick;
            for (Person p : restored.roster.values()) {
                int flags = in.readUnsignedByte();
                if (flags > 7 || (flags & 3) == 2) throw new IllegalArgumentException("resident flags");
                p.alive = (flags & 1) != 0;
                p.available = (flags & 2) != 0;
                p.arrived = (flags & 4) != 0;
            }
            int count = in.readInt();
            if (count < 0 || count > in.available() / 3 || (tick == -1 && count != 0))
                throw new IllegalArgumentException("event count");
            for (int i = 0; i < count; i++) {
                String id = in.readUTF();
                if (id.isBlank() || id.length() > 256 || !restored.accepted.add(id))
                    throw new IllegalArgumentException("event id");
            }
            if (in.available() != 0) throw new IllegalArgumentException("trailing resident data");
            return restored;
        } catch (IOException ex) { throw new IllegalArgumentException("resident data", ex); }
    }
}
