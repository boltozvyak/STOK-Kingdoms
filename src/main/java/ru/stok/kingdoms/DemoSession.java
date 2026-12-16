package ru.stok.kingdoms;

import java.io.IOException;
import java.nio.file.Path;
import java.util.concurrent.*;
import ru.stok.kingdoms.core.MineLedger.Stock;

/** Game thread owns the model. A single disk worker receives only immutable command data. */
final class DemoSession implements AutoCloseable {
    private final DemoJournal journal;
    private final ExecutorService io=Executors.newSingleThreadExecutor(
            Thread.ofPlatform().daemon().name("STOK-demo-save").factory());
    private Future<Stock> saving;
    private boolean dirty;
    DemoState state;
    Stock stock;

    DemoSession(Path world) throws IOException {
        journal=new DemoJournal(world);
        DemoJournal.Loaded loaded=journal.open();
        if (loaded!=null) {
            state=loaded.state();
            stock=loaded.stock();
        }
    }

    void begin(DemoState initial) throws IOException {
        if (state!=null) throw new IllegalStateException("already created");
        stock=journal.begin(initial);
        state=initial;
    }

    String status() {
        if (state==null) return "нет снимка";
        return saving!=null ? "идёт запись" : dirty ? "ожидает записи" : "сохранено";
    }

    private void consume(Stock committed) {
        if (committed!=null) {
            state.acknowledge(committed.shifts());
            stock=committed;
            dirty=true;
        }
    }

    private void join() throws IOException {
        if (saving==null) return;
        try {
            consume(saving.get());
            saving=null;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IOException("Interrupted village save",e);
        } catch (ExecutionException e) {
            throw new IOException("Could not save settlement",e.getCause());
        }
    }

    void changed() { dirty=true; }

    void tick(boolean event) throws IOException {
        if (state==null) return;
        if (event || state.live() && state.tick%200==0) dirty=true;
        if (saving!=null && saving.isDone()) join();
        if (dirty && saving==null) {
            DemoJournal.Checkpoint entry=DemoJournal.Checkpoint.capture(state);
            dirty=false;
            saving=io.submit(() -> journal.commit(entry));
        }
    }

    // Only operator actions, creation boundaries and orderly shutdown wait on disk.
    void flush() throws IOException {
        if (state==null) return;
        join();
        do {
            dirty=false;
            consume(journal.commit(DemoJournal.Checkpoint.capture(state)));
        } while (dirty);
    }

    @Override public void close() throws IOException {
        try { flush(); }
        finally { io.shutdown(); }
    }

    void abort() { io.shutdown(); }
}
