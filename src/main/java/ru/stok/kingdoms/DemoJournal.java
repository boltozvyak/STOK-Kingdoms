package ru.stok.kingdoms;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.file.*;
import java.util.Arrays;
import ru.stok.kingdoms.core.MineLedger;
import ru.stok.kingdoms.core.MineLedger.Stock;
import static java.nio.file.StandardCopyOption.*;

/** The world directory is already owned by the Minecraft server. One writer per settlement. */
final class DemoJournal {
    record Loaded(DemoState state, Stock stock) {}
    record Intent(long seed, long serial, long day, MineLedger.Profile rates) {}
    record Checkpoint(byte[] bytes, Intent intent) {
        static Checkpoint capture(DemoState state) throws IOException {
            Intent intent=state.pendingDay<0 ? null : new Intent(state.seed,state.serial,state.pendingDay,state.profile);
            return new Checkpoint(state.encode(),intent);
        }
    }

    private final Path folder;
    final Path snapshot, mine;
    private final Path backup;
    private byte[] baseline;

    DemoJournal(Path world) {
        folder=world.resolve("stokkingdoms").resolve("demo-a");
        snapshot=folder.resolve("village.dat");
        backup=folder.resolve("village.dat.bak");
        mine=folder.resolve("mine_a.dat");
    }

    Loaded open() throws IOException {
        if (Files.notExists(snapshot)) {
            if (!Files.notExists(backup) || !Files.notExists(mine))
                throw new IOException("Missing village.dat, existing settlement files retained");
            return null;
        }
        baseline=Files.readAllBytes(snapshot);
        DemoState state=DemoState.decode(baseline);
        if (state.stage==DemoState.Stage.BUILDING && Files.notExists(mine)) MineLedger.create(mine);
        Stock stock=MineLedger.inspect(mine,state.seed);
        if (state.pendingDay>=0) {
            if (stock.shifts()!=state.serial && stock.shifts()!=state.serial+1)
                throw new IOException("Missing or unexpected mine receipt");
            stock=settle(Checkpoint.capture(state).intent);
            state.acknowledge(stock.shifts());
            save(Checkpoint.capture(state));
        }
        if (stock.shifts()!=state.serial) throw new IOException("Warehouse and settlement disagree");
        return new Loaded(state,stock);
    }

    Stock begin(DemoState state) throws IOException {
        if (state.stage!=DemoState.Stage.BUILDING || baseline!=null || !Files.notExists(snapshot)
                || !Files.notExists(mine) || !Files.notExists(backup)) throw new IOException("Settlement exists");
        Files.createDirectories(folder);
        save(Checkpoint.capture(state));
        MineLedger.create(mine);
        return MineLedger.inspect(mine,state.seed);
    }

    /** A prepared shift survives a crash before or after the warehouse's atomic move. */
    Stock commit(Checkpoint entry) throws IOException {
        save(entry);
        return entry.intent==null ? null : settle(entry.intent);
    }

    private Stock settle(Intent intent) throws IOException {
        return MineLedger.finish(mine,intent.seed,intent.serial,intent.rates);
    }

    void save(Checkpoint entry) throws IOException {
        byte[] disk=Files.notExists(snapshot)?null:Files.readAllBytes(snapshot);
        if (!Arrays.equals(baseline,disk)) throw new IOException("Village changed outside this session");
        if (Arrays.equals(baseline,entry.bytes)) return;
        if (baseline!=null) replace(backup,baseline);
        replace(snapshot,entry.bytes);
        baseline=entry.bytes;
    }

    private void replace(Path file,byte[] data) throws IOException {
        Path temp=Files.createTempFile(folder,"checkpoint-",".tmp");
        try {
            try (FileChannel out=FileChannel.open(temp,StandardOpenOption.WRITE)) {
                ByteBuffer buffer=ByteBuffer.wrap(data);
                while (buffer.hasRemaining()) out.write(buffer);
                out.force(true);
            }
            Files.move(temp,file,ATOMIC_MOVE,REPLACE_EXISTING);
        } finally {
            Files.deleteIfExists(temp);
        }
    }
}
