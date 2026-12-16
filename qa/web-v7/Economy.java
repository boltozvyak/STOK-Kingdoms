package ru.stok.kingdoms.core;

import java.io.*;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.*;

public final class Economy {
    static void check(boolean ok,String label){if(!ok)throw new AssertionError(label);}
    static Path warehouse(int initial)throws IOException{
        var p=Files.createTempDirectory("stock-").resolve("state");
        Settlement.create(p,initial,1000);
        return p;
    }
    static boolean send(Path p,int n,boolean queue)throws IOException{
        if(queue)return Warehouse.submit(p,()->send(p,n,false));
        return Warehouse.receiveShift(p,"mine_a",42,0,"web7",Map.of(Settlement.STONE,n));
    }
    static void compare(Path p,Path ref,int initial)throws Exception{
        var s=Warehouse.open(p).snapshot();
        check(s.equals(Warehouse.open(ref).snapshot())&&Files.mismatch(p,ref)==-1,"journal");
        check(s.available().equals(Map.of(Settlement.STONE,Math.min(320,initial+1))),"balance");
        var values=s.receipts().values();
        check(values.size()==(initial==320?1:2)&&
            values.stream().filter(v->v.action()==Warehouse.Action.SHIFT).count()==1&&
            values.stream().filter(v->v.action()==Warehouse.Action.RECEIVE).count()==(initial==320?0:1),"receipt");
    }
    static void retry(Path p,Path ref,int initial)throws Exception{
        compare(p,ref,initial);
        check(!send(p,1,true),"second effect");
        try{send(p,2,true);throw new AssertionError("quantity conflict accepted");}
        catch(IllegalArgumentException expected){}
        compare(p,ref,initial);
    }
    static String race(Path p,boolean queue)throws Exception{
        var barrier=new CyclicBarrier(2);
        Callable<String> task=()->{
            barrier.await(5,TimeUnit.SECONDS);
            try{return send(p,1,queue)?"applied":"replay";}
            catch(Warehouse.Stale stale){return "stale";}
        };
        var pool=Executors.newFixedThreadPool(2);
        try{
            var a=pool.submit(task);var b=pool.submit(task);
            var pair=List.of(a.get(8,TimeUnit.SECONDS),b.get(8,TimeUnit.SECONDS));
            check(Collections.frequency(pair,"applied")==1&&(!queue||pair.contains("replay")),pair.toString());
            return pair.toString();
        }finally{pool.shutdownNow();}
    }
    static void lostReply(Path p)throws Exception{
        var child=new ProcessBuilder(Path.of(System.getProperty("java.home"),"bin","java").toString(),
            "-cp",System.getProperty("java.class.path"),Economy.class.getName(),"writer",p.toString())
            .redirectError(ProcessBuilder.Redirect.INHERIT).start();
        var pool=Executors.newSingleThreadExecutor();
        try{
            var in=child.inputReader();
            check("COMMITTED".equals(pool.submit(()->in.readLine()).get(8,TimeUnit.SECONDS)),"commit signal");
            child.getOutputStream().write(1);child.getOutputStream().flush();
            check(child.waitFor(6,TimeUnit.SECONDS)&&child.exitValue()==73,"expected lost reply");
            check(in.readLine()==null,"unexpected response");
        }finally{
            if(child.isAlive())child.destroyForcibly();
            pool.shutdownNow();
            check(child.waitFor(3,TimeUnit.SECONDS),"child still alive");
        }
    }
    public static void main(String[] args)throws Exception{
        if(args[0].equals("writer")){
            check(send(Path.of(args[1]),1,true),"initial shift");
            System.out.println("COMMITTED");System.out.flush();
            check(System.in.read()==1,"missing controller");
            Runtime.getRuntime().halt(73);
        }
        int initial=Integer.parseInt(args[1]);
        Path ref=warehouse(initial), actual=warehouse(initial);
        check(send(ref,1,false),"reference");
        String mode=args[0];
        System.out.println("seed=42 shift=0 mode="+mode+" initial="+initial);
        String detail="commit -> halt(73)";
        if(mode.equals("crash"))lostReply(actual);
        else detail=race(actual,mode.equals("submit"));
        retry(actual,ref,initial);
        System.out.println("PASS "+detail+" final="+Math.min(320,initial+1)+" replay=false conflict=rejected journal=equal");
    }
}
