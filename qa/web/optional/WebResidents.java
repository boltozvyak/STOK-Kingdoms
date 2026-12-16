import java.util.*;
import ru.stok.residents.Residents;
import ru.stok.residents.Residents.*;

public final class WebResidents {
    static void check(boolean ok, String label) {
        if (!ok) throw new AssertionError(label);
    }

    static void views(Residents r, long tick, boolean arrived) {
        var jobs=List.of("MINER","PORTER","MILLER","ELDER","HELPER");
        var work=List.of("mine_a","warehouse_a","mill_a","hall_a","warehouse_a");
        var actual=r.advance(tick);
        check(actual.size()==5 && actual.equals(r.advance(tick)), "roster or same tick");
        for (int i=0;i<5;i++) {
            String home=i==4?"house_a_02":"house_a_01";
            String phase=tick==0?"HOME":arrived && i==0?"WORK":"TRAVEL";
            var expected=new View("A.npc.0"+(i+1),home,jobs.get(i),tick==2000?work.get(i):home,phase);
            check(actual.get(i).equals(expected),"tick "+tick+" index "+i);
        }
    }

    public static void main(String[] args) throws Exception {
        var sites=WebSites.read(args[0]).stream().map(e ->
            new Site(e.id(),e.x(),e.y(),e.z(),e.capacity())).toList();
        var r=Residents.create(42,sites);
        String miner="A.npc.01";
        var arrive=new Event("smoke-1",miner,"ARRIVE","mine_a",2000);
        check(!r.accept(arrive),"premature");
        views(r,0,false);
        views(r,2000,false);
        byte[] initial=r.save();
        for (var bad : List.of(new Event("old",miner,"ARRIVE","mine_a",1999),
                new Event("foreign","unknown","ARRIVE","mine_a",2000),
                new Event("wrong",miner,"ARRIVE","hall_a",2000)))
            check(!r.accept(bad) && Arrays.equals(initial,r.save()),"invalid event");
        check(r.accept(arrive),"arrival");
        views(r,2000,true);
        byte[] snapshot=r.save();
        var copy=Residents.restore(snapshot);
        views(copy,2000,true);
        check(!copy.accept(arrive) && Arrays.equals(snapshot,copy.save()),"replay after restart");
        views(r,13000,false);
        views(copy,13000,false);
        check(Arrays.equals(r.save(),copy.save()),"restart divergence");
        var lifecycle=Residents.restore(initial);
        check(lifecycle.accept(new Event("u",miner,"UNLOAD","",2000)),"unload");
        views(lifecycle,2000,false);
        lifecycle=Residents.restore(lifecycle.save());
        check(!lifecycle.accept(arrive),"offline arrival");
        check(lifecycle.accept(new Event("l",miner,"LOAD","",2000)) && lifecycle.accept(arrive),"load");
        check(lifecycle.accept(new Event("d",miner,"DEATH","",2000)),"death");
        var alive=Residents.restore(lifecycle.save()).advance(13000);
        check(alive.size()==4 && alive.stream().noneMatch(v->miner.equals(v.id())),"resurrection");
        snapshot[snapshot.length/2]^=1;
        try { Residents.restore(snapshot); throw new AssertionError("corrupt restore"); }
        catch (IllegalArgumentException ok) { /* rejected */ }
        System.out.println("PASS W86 five residents, 0/2000/13000, replay, restart, lifecycle, corruption");
    }
}
