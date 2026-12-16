package ru.stok.kingdoms;

import java.nio.file.*;
import java.util.*;
import ru.stok.kingdoms.core.MineLedger;

public final class DemoProbe {
    static void check(boolean ok,String label){if(!ok)throw new AssertionError(label);}
    static String identity(DemoState s){return s.id+" "+s.uuids;}
    static void prepare(Path p)throws Exception{
        var s=DemoState.create(new DemoLayout.Anchor(0,80,0),42);
        s.stage=DemoState.Stage.LIVE;s.spawned=DemoState.ALL;
        while(s.tick<2000)s.advance();
        check(s.arrive(0,"mine_a"),"arrive miner");
        check(!s.attend(0,s.views().getFirst(),false)&&s.worked[0]==0,"absence");
        for(int tick=1;tick<=1200;tick++){
            check(s.attend(0,s.views().getFirst(),true)==(tick==1200),"duration "+tick);
            if(tick<1200){
                check(s.pendingDay==-1&&!s.finished(0),"early payment");
                s.advance();
            }
        }
        check(s.tick==3199&&s.worked[0]==1200&&s.pendingDay==0&&s.finished(0),"pending day");
        Files.writeString(p.resolveSibling(p.getFileName()+".ids"),identity(s));
        Files.write(p,s.encode());
        System.out.println("PASS duration 1199 pending=-1 -> 1200 pending=0");
    }
    static void recover(Path p)throws Exception{
        String ids=Files.readString(p.resolveSibling(p.getFileName()+".ids"));
        var bytes=Files.readAllBytes(p);
        var s=DemoState.decode(bytes);
        check(Arrays.equals(bytes,Files.readAllBytes(p)),"source");
        check(identity(s).equals(ids)&&s.uuids.size()==5,"UUID order");
        check(s.views().getFirst().phase().equals("WORK")&&s.pendingDay==0&&s.serial==0
            &&s.finished(0)&&s.worked[0]==1200&&s.eventNumber==1,"pending state");
        Path file=Files.createTempDirectory("ledger-").resolve("store");
        MineLedger.create(file);
        var first=MineLedger.finish(file,s.seed,s.serial,s.profile);
        byte[] committed=Files.readAllBytes(file);
        s=DemoState.decode(s.encode());
        check(s.pendingDay==0&&!s.attend(0,s.views().getFirst(),true),"pending after restart");
        var second=MineLedger.finish(file,s.seed,s.serial,s.profile);
        check(first.shifts()==1&&first.equals(second)&&Arrays.equals(committed,Files.readAllBytes(file)),"duplicate");
        s.acknowledge(second.shifts());
        s=DemoState.decode(s.encode());
        check(identity(s).equals(ids)&&s.serial==1&&s.pendingDay==-1&&s.finished(0),"ack");
        try{s.acknowledge(1);throw new AssertionError("duplicate ack");}
        catch(IllegalStateException ok){}
        check(!s.attend(0,s.views().getFirst(),true)&&s.pendingDay==-1,"second attendance");
        System.out.println("PASS UUID, pendingDay, ledger replay, serial=1, stock equal, duplicate ack rejected");
    }
    public static void main(String[] args)throws Exception{
        var p=Path.of(args[1]);
        if(args[0].equals("write"))prepare(p);else recover(p);
    }
}
