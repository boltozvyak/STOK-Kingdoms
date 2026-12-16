package ru.stok.kingdoms;

import java.nio.file.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import static org.junit.jupiter.api.Assertions.*;

class DemoSessionTest {
    @TempDir Path world;

    @Test void queuedIntentSurvivesPauseAndStop() throws Exception {
        var journal=new DemoJournal(world);
        var state=VillageRecoveryTest.ready(journal);
        var uuids=state.uuids;
        try (var session=new DemoSession(world)) {
            var s=session.state;
            VillageRecoveryTest.travel(s);
            VillageRecoveryTest.work(s,1200);
            session.tick(true);
            // Changes made while the immutable request is being written must not be lost at join.
            s.paused=true;
            assertTrue(s.availability(1,false));
            session.changed();
            session.flush();
            assertEquals(1,session.stock.shifts());
            assertEquals(-1,s.pendingDay);
            assertEquals(1,s.serial);
        }
        byte[] first=Files.readAllBytes(journal.mine);
        try (var after=new DemoSession(world)) {
            var s=after.state;
            assertTrue(s.paused);
            assertFalse(s.present(1));
            assertEquals(uuids,s.uuids);
            s.paused=false;
            s.availability(1,true);
            VillageRecoveryTest.work(s,1000);
            after.tick(true);
        }
        assertArrayEquals(first,Files.readAllBytes(journal.mine));
        assertEquals(1,new DemoJournal(world).open().stock().shifts());
    }

    @Test void anUnworkedDayDoesNotCreditAtNextLogin() throws Exception {
        VillageRecoveryTest.ready(new DemoJournal(world));
        try (var session=new DemoSession(world)) {
            var s=session.state;
            for (int i=0;i<5;i++) s.availability(i,false);
            for (int t=0;t<26000;t++) s.advance();
            assertEquals(0,s.serial);
            assertTrue(s.availability(0,true));
            assertTrue(s.arrive(0,"mine_a"));
            VillageRecoveryTest.work(s,1200);
            assertEquals(1,s.pendingDay);
            session.tick(true);
        }
        var reloaded=new DemoJournal(world).open();
        assertEquals(1,reloaded.state().serial);
        assertEquals(1,reloaded.stock().shifts());
        assertEquals(0,reloaded.state().sold);
    }
}
