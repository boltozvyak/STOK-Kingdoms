package ru.stok.kingdoms.core;

import java.nio.file.*;
import java.util.*;
import java.util.concurrent.*;
public class StokShiftCheck {
 static final String ITEM="minecraft:cobblestone";
 static boolean send(Path file,int qty)throws Exception{
   return Warehouse.submit(file, () -> Warehouse.receiveShift(file,"mine_a",42,0,"test_v1",Map.of(ITEM,qty)));
 }
 static void check(boolean value){if(!value)throw new AssertionError();}
 public static void main(String[] args)throws Exception{
   var folder=Files.createTempDirectory("stok-test");
   Path file=folder.resolve("warehouse");
   var limits=new EnumMap<Warehouse.Group,Integer>(Warehouse.Group.class);
   for(var g:Warehouse.Group.values())limits.put(g,100);
   new Warehouse(Map.of(ITEM,new Warehouse.Rule(Warehouse.Group.BUILDING,Warehouse.Use.CONSTRUCTION)),limits,10,0,Map.of()).save(file);
   try(var pool=Executors.newFixedThreadPool(2)){
     var gate=new CyclicBarrier(2);
     Callable<Boolean> job=()->{gate.await();return send(file,1);};
     var first=pool.submit(job);var second=pool.submit(job);
     check(first.get()!=second.get());
   }
   var before=Files.readAllBytes(file);
   check(!send(file,1));
   try{send(file,2);throw new AssertionError();}catch(IllegalArgumentException expected){}
   check(Arrays.equals(before,Files.readAllBytes(file)));
   var state=Warehouse.open(file).snapshot();
   check(state.available().get(ITEM)==1);
   check(state.receipts().size()==2);
   System.out.println("PASS balance=1, replay ignored, changed quantity rejected, receipts="+state.receipts().size());
 }
}
