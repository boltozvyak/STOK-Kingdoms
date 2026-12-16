import java.io.IOException;
import java.nio.file.*;
import java.security.MessageDigest;
import java.util.*;

public final class WebRecovery {
    private static final String TARGET = "house_a_02/0";
    private static final Relocation.Move A = new Relocation.Move("M29","T29","B.npc.29","house_b_08/1",TARGET);
    private static final Relocation.Move B = new Relocation.Move("M28","T28","B.npc.28","house_b_08/0",TARGET);

    private static void check(boolean ok, String what) {
        if (!ok) throw new AssertionError(what);
    }

    private static void expect(Path file, boolean accepted, Relocation.Event event) throws IOException {
        byte[] original = Files.readAllBytes(file);
        check(Relocation.commit(file,event)==accepted, "unexpected decision " + event);
        if (!accepted) check(Arrays.equals(original,Files.readAllBytes(file)), "rejected event changed bytes");
    }

    private static Relocation.Event east(Relocation.Move m, int rev, int z, String next) {
        return new Relocation.Event(Relocation.Action.EAST_EXIT,m,"E1",rev,new Relocation.Cell(630,80,z),next);
    }

    private static void active(Path file) throws IOException {
        Relocation.create(file,Map.of(A.npc(),A.from(),B.npc(),B.from()),
                Set.of(A.from(),B.from(),TARGET),Set.of("E1"));
        expect(file,true,new Relocation.Event(Relocation.Action.BOOK,A,"",0));
        expect(file,true,new Relocation.Event(Relocation.Action.RESERVE,A,"E1",0));
        expect(file,true,new Relocation.Event(Relocation.Action.PLACE,A,"E1",1));
        expect(file,false,new Relocation.Event(Relocation.Action.EXIT,A,"E1",1));
        expect(file,true,new Relocation.Event(Relocation.Action.CANCEL,A,"",0));
        expect(file,true,new Relocation.Event(Relocation.Action.BOOK,B,"",0));
        expect(file,true,new Relocation.Event(Relocation.Action.WAIT_EAST,B,"E1",1));
        check(Relocation.open(file).point("E1").equals(new Relocation.Point("T29",1,true)),"cancel released E1");
        expect(file,false,east(A,1,180,""));
        expect(file,true,east(A,1,180,"T28"));
        expect(file,true,new Relocation.Event(Relocation.Action.PLACE,B,"E1",2));
        expect(file,false,east(A,1,180,"T28"));
        expect(file,false,new Relocation.Event(Relocation.Action.EXIT,B,"E1",2));
        for (int z=184;z>=181;z--) expect(file,false,east(B,2,z,""));
        expect(file,false,east(B,1,180,""));
        var arrival = new Relocation.Event(Relocation.Action.ARRIVE,B,TARGET,0);
        expect(file,false,arrival);
        expect(file,true,east(B,2,180,""));
        expect(file,false,east(B,2,180,""));
        expect(file,false,new Relocation.Event(Relocation.Action.ARRIVE,A,TARGET,0));
        expect(file,true,arrival);
        expect(file,false,arrival);
        var world=Relocation.open(file);
        check(world.point("E1").equals(new Relocation.Point(null,3,false)), "point revision");
        check(world.homes().equals(Map.of(A.npc(),A.from(),B.npc(),TARGET)), "wrong house");
        System.out.println("PASS W82 E1 cancel -> handoff, EXIT blocked, Z184..181 blocked, Z180 accepted, arrival once");
    }

    private static void legacy(Path fixture, Path file) throws Exception {
        if (Files.notExists(fixture)) {
            System.out.println("SKIP W83 no legacy fixture: " + fixture);
            return;
        }
        byte[] bytes=Base64.getMimeDecoder().decode(Files.readString(fixture));
        String hash=HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
        check(hash.equals("cfc489d6b7b0e671a59bd71476e9fbe10fe41a446470e03384276ecc54e6d11c"),"fixture digest");
        Files.write(file,bytes);
        var old=Relocation.open(file);
        check(old.point("E1").equals(new Relocation.Point(null,2,false)), "legacy EXIT not replayed");
        check(old.homes().get(B.npc()).equals(B.from()),"EXIT moved residence");
        check(Arrays.equals(bytes,Files.readAllBytes(file)),"read rewrote legacy log");
        var arrival=new Relocation.Event(Relocation.Action.ARRIVE,B,TARGET,0);
        expect(file,true,arrival);
        expect(file,false,arrival);
        check(Relocation.open(file).homes().get(B.npc()).equals(TARGET),"legacy continuation");
        System.out.println("PASS W83 old active EXIT replayed, original bytes stable, journal extended once");
    }

    private static void rewards(Path dir) throws Exception {
        try (var in=Files.newInputStream(Path.of("data/rules.properties"))) { Mill.rules.load(in); }
        Path game=dir.resolve("quest"), history=dir.resolve("history");
        var w=new Mill(game,7,Path.of("data/crossing.txt"));
        w.prepare();
        w.act("i","p1","inspect",0);
        for(String p:List.of("p1","p2")) w.vote(p,"A","peace");
        w.act("r","p1","peace",1);
        w.save();
        Mill.RewardHistory.create(history);
        var key=Mill.register(game,"p1");
        int before=Mill.open(game).num("p1");
        var first=Mill.claim(game,key,Mill.Channel.NPC);
        check(first.amount()==25 && Mill.RewardHistory.collect(history,game,key), "first reward");
        byte[] paid=Files.readAllBytes(game);
        byte[] credited=Files.readAllBytes(history);
        check(Mill.claim(game,key,Mill.Channel.BOOK).equals(first),"receipt changed");
        check(!Mill.RewardHistory.collect(history,game,key),"double entry");
        check(Mill.RewardHistory.read(history).earned("p1")==25 && Mill.open(game).num("p1")==before+25,"balance");
        check(Arrays.equals(paid,Files.readAllBytes(game)) && Arrays.equals(credited,Files.readAllBytes(history)),
            "replay rewrote snapshot");
        Path corrupt=dir.resolve("broken");
        byte[] altered=paid.clone();
        altered[altered.length-1]^=1;
        Files.write(corrupt,altered);
        try {
            Mill.claim(corrupt,key,Mill.Channel.BOOK);
            throw new AssertionError("damaged snapshot accepted");
        } catch (IOException expected) {
            check(Arrays.equals(altered,Files.readAllBytes(corrupt)),"corrupt save overwritten");
        }
        System.out.println("PASS W84 NPC -> BOOK one reward +25, history stable, damaged save rejected");
    }

    public static void main(String[] args) throws Exception {
        Path dir=Files.createTempDirectory("web-recovery-");
        active(dir.resolve("active"));
        legacy(Path.of(args[0]),dir.resolve("legacy"));
        rewards(dir);
    }
}
