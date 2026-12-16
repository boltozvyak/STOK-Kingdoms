package ru.stok.kingdoms;

import java.util.*;
import org.junit.jupiter.api.Test;
import ru.stok.residents.Residents;
import ru.stok.residents.Residents.Event;
import ru.stok.residents.Residents.Site;
import static org.junit.jupiter.api.Assertions.*;

class ResidentsContractTest {
    static final List<Site> SITES = List.of(
            new Site("house_a_01",0,80,0,4), new Site("house_a_02",12,80,0,4),
            new Site("mine_a",24,80,0,2), new Site("warehouse_a",12,80,12,2),
            new Site("mill_a",0,80,12,2), new Site("hall_a",24,80,12,2));
    static final String MINER = "A.npc.01";

    @Test void scheduleAndRestore() {
        var model = Residents.create(42, SITES);
        var first = model.advance(0);
        assertEquals(List.of("MINER","PORTER","MILLER","ELDER","HELPER"),
                first.stream().map(Residents.View::job).toList());
        assertEquals(5, first.stream().map(Residents.View::id).distinct().count());
        assertEquals(4, first.stream().filter(v -> v.home().equals("house_a_01")).count());
        assertEquals("house_a_02", first.getLast().home());
        assertTrue(first.stream().allMatch(v -> v.target().equals(v.home()) && v.phase().equals("HOME")));
        assertEquals(first, model.advance(1999));
        var shift = model.advance(2000);
        assertEquals(List.of("mine_a","warehouse_a","mill_a","hall_a","warehouse_a"),
                shift.stream().map(Residents.View::target).toList());
        assertTrue(shift.stream().allMatch(v -> v.phase().equals("TRAVEL")));
        var arrival = new Event("smoke-1",MINER,"ARRIVE","mine_a",2000);
        assertTrue(model.accept(arrival));
        assertFalse(model.accept(arrival));
        assertEquals("WORK", model.advance(2000).getFirst().phase());
        var restarted = Residents.restore(model.save());
        assertFalse(restarted.accept(arrival));
        for (long tick : new long[]{2000,12999,13000,23999,24000,26000,50000}) {
            var people = model.advance(tick);
            assertEquals(people, restarted.advance(tick));
            assertArrayEquals(model.save(), restarted.save());
            if (tick == 13000) {
                assertTrue(people.stream().allMatch(v -> v.target().equals(v.home()) && v.phase().equals("TRAVEL")));
                var home = new Event("home",MINER,"ARRIVE","house_a_01",tick);
                assertTrue(model.accept(home));
                assertTrue(restarted.accept(home));
            }
            if (tick == 24000) assertEquals("HOME", people.getFirst().phase());
        }
        assertThrows(IllegalArgumentException.class, () -> model.advance(49999));
    }

    @Test void unloadedIsAliveButCannotWork() {
        var r = Residents.create(42, SITES);
        assertFalse(r.accept(new Event("invalid",MINER,"DEATH","",0)));
        r.advance(2000);
        assertFalse(r.accept(new Event("stale",MINER,"ARRIVE","mine_a",1999)));
        assertFalse(r.accept(new Event("unknown","A.npc.99","ARRIVE","mine_a",2000)));
        assertFalse(r.accept(new Event("wrong",MINER,"ARRIVE","mill_a",2000)));
        assertTrue(r.accept(new Event("u",MINER,"UNLOAD","",2000)));
        r = Residents.restore(r.save());
        assertEquals(5, r.advance(2010).size());
        assertFalse(r.accept(new Event("a",MINER,"ARRIVE","mine_a",2010)));
        assertTrue(r.accept(new Event("l",MINER,"LOAD","",2010)));
        assertTrue(r.accept(new Event("a",MINER,"ARRIVE","mine_a",2010)));
        assertFalse(r.accept(new Event("u",MINER,"DEATH","",2010)));
        assertTrue(r.accept(new Event("dead",MINER,"DEATH","",2010)));
        assertFalse(r.accept(new Event("late",MINER,"LOAD","",2010)));
        assertEquals(4, Residents.restore(r.save()).advance(26000).size());
    }

    @Test void rejectBrokenData() {
        var data = Residents.create(42,SITES).save();
        assertArrayEquals(data, Residents.restore(data).save());
        for (int i=0; i<data.length; i++) {
            byte[] changed = data.clone();
            changed[i] ^= 1;
            assertThrows(IllegalArgumentException.class, () -> Residents.restore(changed));
        }
        assertThrows(IllegalArgumentException.class, () -> Residents.restore(Arrays.copyOf(data,3)));
        var low = new ArrayList<>(SITES);
        low.set(3,new Site("warehouse_a",12,80,12,1));
        assertThrows(IllegalArgumentException.class, () -> Residents.create(42,low));
    }
}
