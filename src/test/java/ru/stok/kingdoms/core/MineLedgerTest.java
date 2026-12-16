package ru.stok.kingdoms.core;

import java.nio.file.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import static org.junit.jupiter.api.Assertions.*;

class MineLedgerTest {
    @TempDir Path dir;

    @Test void matchesProductionAndReplaysWithoutAnotherReceive() throws Exception {
        var file=dir.resolve("mine");
        MineLedger.create(file);
        var rates=MineLedger.Profile.starting();
        var expected=new Production.Mine(42,0).work(Production.load(Path.of("data/production.csv")).getFirst(),0,320,false);
        var stock=MineLedger.finish(file,42,0,rates);
        assertEquals(expected.stone(),stock.stone());
        assertEquals(expected.common(),stock.common());
        assertEquals(32,stock.stone()+stock.ore());
        byte[] before=Files.readAllBytes(file);
        assertEquals(stock,MineLedger.finish(file,42,0,rates));
        var changed=new MineLedger.Profile(1,16,31,5000,0,0,0,10);
        assertThrows(IllegalArgumentException.class, () -> MineLedger.finish(file,42,0,changed));
        assertArrayEquals(before,Files.readAllBytes(file));
        System.out.println("seed 42 / shift 0 = " + stock);
    }

    @Test void completedShiftAtCapacityHasOneReceiptAndNoOutput() throws Exception {
        var file=dir.resolve("full");
        Settlement.create(file,320,0);
        var rates=MineLedger.Profile.starting();
        var stock=MineLedger.finish(file,42,0,rates);
        assertEquals(320,stock.stone());
        assertEquals(0,stock.ore());
        assertEquals(1,Warehouse.open(file).snapshot().receipts().size());
        assertEquals(stock,MineLedger.finish(file,42,0,rates));
        assertEquals(1,Warehouse.open(file).snapshot().receipts().size());
    }
}
