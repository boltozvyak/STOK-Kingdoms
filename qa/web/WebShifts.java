import java.io.IOException;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.*;

public final class WebShifts {
    private static final String STONE = Settlement.STONE;
    private static final int RUNS = 40;
    private static final Map<String,Integer> ONE = Map.of(STONE, 1);
    private enum Result { APPLIED, REPLAY, STALE, INVALID, IO }
    private interface Call { boolean run() throws IOException; }

    private static Result classify(Call job) {
        try { return job.run() ? Result.APPLIED : Result.REPLAY; }
        catch (Warehouse.Stale ex) { return Result.STALE; }
        catch (IllegalArgumentException ex) { return Result.INVALID; }
        catch (IOException ex) { return Result.IO; }
    }

    private static boolean send(Path p, long index, Map<String,Integer> items) throws IOException {
        return Warehouse.receiveShift(p, "mine_a", 42, index, "web", items);
    }

    private static void check(boolean ok, String label) {
        if (!ok) throw new AssertionError(label);
    }

    private static void compare(Path ref, Path actual) throws IOException {
        check(Warehouse.open(ref).snapshot().equals(Warehouse.open(actual).snapshot()), "state mismatch");
        check(Files.mismatch(ref, actual) == -1, "journal differs from sequential reference");
    }

    private static void race(Path dir, boolean queued) throws Exception {
        var totals = new EnumMap<Result,Integer>(Result.class);
        Path ref = dir.resolve("reference-" + queued);
        Settlement.create(ref, 0, 10);
        check(send(ref, 0, ONE), "reference");
        var state = Warehouse.open(ref).snapshot();
        check(state.available().equals(ONE), "one credit");
        var journal = state.receipts().values();
        check(journal.size() == 2 && journal.stream().filter(x -> x.action() == Warehouse.Action.SHIFT).count() == 1
            && journal.contains(new Warehouse.Transfer(Warehouse.Action.RECEIVE, STONE, 1)), "SHIFT + RECEIVE");
        try (var pool = Executors.newFixedThreadPool(2)) {
            for (int i=0; i<RUNS; i++) {
                Path p = dir.resolve("race-" + queued + "-" + i);
                Settlement.create(p, 0, 10);
                var gate = new CyclicBarrier(2);
                Callable<Result> job = () -> {
                    gate.await(5,TimeUnit.SECONDS);
                    return classify(() -> queued ? Warehouse.submit(p, () -> send(p,0,ONE)) : send(p,0,ONE));
                };
                var left = pool.submit(job);
                var right = pool.submit(job);
                var pair = List.of(left.get(10,TimeUnit.SECONDS),right.get(10,TimeUnit.SECONDS));
                for (Result r : pair) totals.merge(r, 1, Integer::sum);
                check(Collections.frequency(pair, Result.APPLIED)==1 &&
                    (pair.contains(Result.REPLAY) || (!queued && pair.contains(Result.STALE))), "race " + pair);
                compare(ref,p);
                check(classify(() -> send(p,0,ONE))==Result.REPLAY, "reopen");
                compare(ref,p);
            }
        }
        System.out.println("PASS W79 " + (queued ? "submit" : "direct") + " pairs=" + RUNS + " " + totals);
    }

    private static void limits(Path dir) throws Exception {
        Path p=dir.resolve("full");
        Settlement.create(p,320,10);
        check(classify(() -> send(p,1,ONE))==Result.INVALID, "gap before first");
        check(send(p,0,ONE), "full shift recorded");
        var full=Warehouse.open(p).snapshot();
        check(full.available().get(STONE)==320 && full.receipts().size()==1, "full: no RECEIVE");
        check(Warehouse.commit(p,"sell",Warehouse.Action.TAKE,STONE,1), "sale");
        byte[] before=Files.readAllBytes(p);
        check(!send(p,0,ONE), "no back pay");
        check(classify(() -> send(p,0,Map.of(STONE,2)))==Result.INVALID, "quantity");
        check(classify(() -> send(p,0,Map.of(Settlement.COMMON,1)))==Result.INVALID, "composition");
        check(classify(() -> send(p,2,ONE))==Result.INVALID, "missing shift");
        check(classify(() -> Warehouse.receiveShift(p,"mine_a",43,1,"web",ONE))==Result.INVALID, "seed");
        check(classify(() -> {Warehouse.status(p,"test",Warehouse.Action.SHIFT,STONE,1);return true;})
            ==Result.INVALID,"status must reject SHIFT");
        check(Arrays.equals(before,Files.readAllBytes(p)), "invalid request wrote journal");
        check(send(p,1,ONE) && Warehouse.open(p).snapshot().available().get(STONE)==320, "next shift");
        Path broken=Files.write(dir.resolve("truncated"),Arrays.copyOf(before,7));
        check(classify(() -> send(broken,0,ONE))==Result.IO,"read error");
        check(classify(() -> {Warehouse.status(broken,"sale",Warehouse.Action.TAKE,STONE,1);return true;})
            ==Result.IO,"read error is not ABSENT");
        System.out.println("PASS W80 full + replay, gap, seed, quantity, composition, SHIFT status INVALID, corrupt file IO");
    }

    private static void intervals(Path dir) throws Exception {
        var level = Production.load(Path.of("data/production.csv")).getLast();
        Path p=dir.resolve("split"), ref=dir.resolve("other");
        for (Path file : List.of(p,ref)) Settlement.create(file,0,20000);
        byte[] initial = Files.readAllBytes(p);
        check(classify(() -> Settlement.catchUp(p,"mine",77,level,0,1009,false)>0)==Result.INVALID,"1009 at once");
        check(Arrays.equals(initial,Files.readAllBytes(p)), "partial write");
        check(Settlement.catchUp(p,"mine",77,level,0,1008,false)==1008,"1008");
        check(Settlement.mine(p,"mine",77,level,1008,false),"last day");
        check(Settlement.catchUp(ref,"mine",77,level,0,503,false)==503,"503");
        check(Settlement.catchUp(ref,"mine",77,level,503,506,false)==506,"506");
        check(Settlement.catchUp(p,"mine",77,level,1,1008,false)==0,"overlap");
        compare(ref,p);
        check(Warehouse.open(p).snapshot().receipts().values().stream()
            .filter(t -> t.action()==Warehouse.Action.SHIFT).count()==1009, "shift count");
        System.out.println("PASS W81 catchUp 1009 rejected; 1008+1 == 503+506; overlap=0");
    }

    public static void main(String[] args) throws Exception {
        Path dir=Files.createTempDirectory("web-shift-");
        race(dir,false);
        race(dir,true);
        limits(dir);
        intervals(dir);
    }
}
