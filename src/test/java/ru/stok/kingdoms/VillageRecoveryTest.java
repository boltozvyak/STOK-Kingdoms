package ru.stok.kingdoms;

import java.io.IOException;
import java.nio.file.*;
import java.util.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import ru.stok.kingdoms.core.MineLedger;
import static org.junit.jupiter.api.Assertions.*;

class VillageRecoveryTest {
    @TempDir Path world;

    static DemoState ready(DemoJournal db) throws IOException {
        var s=DemoState.create(new DemoLayout.Anchor(-9,-59,0),42);
        assertNull(db.open());
        assertEquals(0,db.begin(s).shifts());
        s.stage=DemoState.Stage.SPAWNING;
        s.spawned=DemoState.ALL;
        s.stage=DemoState.Stage.LIVE;
        db.commit(DemoJournal.Checkpoint.capture(s));
        return s;
    }

    static void travel(DemoState s) {
        while (s.tick<2000) s.advance();
        var views=s.views();
        for (int i=0;i<5;i++) assertTrue(s.arrive(i,views.get(i).target()));
    }

    static void work(DemoState s,int ticks) {
        for (int t=0;t<ticks;t++) {
            for (var v:s.views()) s.attend(DemoState.IDS.indexOf(v.id()),v,true);
            s.advance();
        }
    }

    @ParameterizedTest @ValueSource(booleans={false,true})
    void pendingSurvivesBothCrashWindows(boolean afterWarehouse) throws Exception {
        var db=new DemoJournal(world);
        var s=ready(db);
        travel(s);
        work(s,1199);
        assertEquals(-1,s.pendingDay);
        assertEquals(0,MineLedger.inspect(db.mine,s.seed).shifts());
        work(s,1);
        assertEquals(0,s.pendingDay);
        assertEquals(17,s.treasury);
        assertEquals(2,s.sold);
        var entry=DemoJournal.Checkpoint.capture(s);
        if (afterWarehouse) db.commit(entry); else db.save(entry);
        var previous=Files.readAllBytes(db.mine);
        // Throw away the server objects without publishing an acknowledgement.
        var reopened=new DemoJournal(world);
        var restored=reopened.open();
        var stock=restored.stock();
        assertEquals(1,stock.shifts());
        assertEquals(32,stock.stone()+stock.ore());
        if (afterWarehouse) assertArrayEquals(previous,Files.readAllBytes(db.mine));
        var resumed=restored.state();
        assertEquals(-1,resumed.pendingDay);
        assertEquals(1,resumed.serial);
        assertEquals(s.id,resumed.id);
        assertEquals(s.uuids,resumed.uuids);
        assertEquals(5,new HashSet<>(resumed.uuids).size());
        assertEquals(s.views(),resumed.views());
        assertEquals(s.anchor,resumed.anchor);
        var stable=Files.readAllBytes(db.mine);
        work(resumed,5000);
        assertEquals(2,resumed.sold);
        assertNull(reopened.commit(DemoJournal.Checkpoint.capture(resumed)));
        assertEquals(stock,new DemoJournal(world).open().stock());
        assertArrayEquals(stable,Files.readAllBytes(db.mine));
    }

    @Test void travelUnloadPauseAndDeathNeverEarn() throws Exception {
        var db=new DemoJournal(world);
        var s=ready(db);
        for (int t=0;t<2000;t++) s.advance();
        work(s,1201);
        assertEquals(0,s.worked[0]);
        assertTrue(s.arrive(0,"mine_a"));
        assertTrue(s.availability(0,false));
        work(s,1300);
        assertEquals(0,s.worked[0]);
        assertTrue(s.availability(0,true));
        s.paused=true;
        long now=s.tick; work(s,1300); assertEquals(now,s.tick);
        s.paused=false;
        assertTrue(s.death(0));
        assertFalse(s.death(0));
        work(s,1300);
        db.commit(DemoJournal.Checkpoint.capture(s));
        var restored=new DemoJournal(world).open();
        assertEquals(4,restored.state().views().size());
        assertEquals(0,restored.stock().shifts());
    }

    @Test void corruptOrMissingSnapshotsFailClosed() throws Exception {
        var db=new DemoJournal(world);
        var s=ready(db);
        byte[] ok=Files.readAllBytes(db.snapshot);
        byte[] bad=ok.clone(); bad[bad.length/2]^=1;
        Files.write(db.snapshot,bad);
        assertThrows(IOException.class, () -> new DemoJournal(world).open());
        s.advance();
        assertThrows(IOException.class, () -> db.commit(DemoJournal.Checkpoint.capture(s)));
        assertArrayEquals(bad,Files.readAllBytes(db.snapshot));
        Files.move(db.snapshot,world.resolve("damaged"));
        assertThrows(IOException.class, () -> new DemoJournal(world).open());
        Files.write(db.snapshot,ok);
        Files.move(db.mine,world.resolve("other"));
        assertThrows(IOException.class, () -> new DemoJournal(world).open());
        assertTrue(Files.notExists(db.mine));
    }

    @Test void buildingPlanPersistsBeforeAnySpawning() throws Exception {
        var db=new DemoJournal(world);
        var s=DemoState.create(new DemoLayout.Anchor(0,80,0),42);
        db.begin(s);
        var restored=new DemoJournal(world).open().state();
        assertEquals(DemoState.Stage.BUILDING,restored.stage);
        assertEquals(s.id,restored.id);
        assertThrows(IOException.class, () -> new DemoJournal(world).begin(s));
    }
}
