package ru.stok.kingdoms.core;

import java.nio.file.*;
import java.util.*;
import java.io.IOException;

/** One production shift and its warehouse receipts commit in a single snapshot. */
public final class Settlement {
  static final String STONE="minecraft:cobblestone",COMMON="stok:common_ore",RARE="stok:rare_ore",
      DIAMOND="minecraft:diamond",NETHERITE="minecraft:ancient_debris";
  static boolean mine(Path store,String source,long seed,Production.Level level,long shift,boolean building)
      throws IOException{
    return catchUp(store,source,seed,level,shift,1,building)==1;
  }
  static int catchUp(Path store,String source,long seed,Production.Level level,long first,int count,boolean building)
      throws IOException{
    if(count<1 || count>1008 || first<0 || first>Long.MAX_VALUE-count)
      throw new IllegalArgumentException("shift interval");
    var mine=new Production.Mine(seed,first);
    var outputs=new ArrayList<Warehouse.Output>(count);
    String signature=level+"|"+building;
    for(int i=0;i<count;i++){
      var draws=new ArrayList<Production.Material>();
      var b=mine.work(level,first+i,level.blocks(),building,draws);
      var order=draws.stream().map(Settlement::item).toList();
      outputs.add(new Warehouse.Output(signature,Map.of(STONE,b.stone(),COMMON,b.common(),
          RARE,b.rare(),DIAMOND,b.diamond(),NETHERITE,b.netherite()),order));
    }
    return Warehouse.submit(store,()->Warehouse.receiveShifts(store,source,seed,first,outputs));
  }
  record Source(String id,long seed,Production.Level level,boolean building){}
  // Each day is the unit of allocation, regardless of the size of the catch-up call.
  static int calendar(Path store,List<Source> sources,long first,int days)throws IOException{
    if(days<1 || days>1008 || first<0 || first>Long.MAX_VALUE-days || sources.isEmpty())
      throw new IllegalArgumentException("calendar interval");
    var sorted=new TreeMap<String,Source>();
    for(Source s:sources){
      if(s.id==null || !s.id.matches("[a-z0-9_]{1,48}") || s.level==null || sorted.put(s.id,s)!=null)
        throw new IllegalArgumentException("invalid or duplicate mine");
    }
    var roster=List.copyOf(sorted.values());
    return Warehouse.submit(store,()->Warehouse.receiveCalendar(store,List.copyOf(sorted.keySet()),first,days,(day,index)->{
      Source s=roster.get(index);
      var draws=new ArrayList<Production.Material>();
      var b=new Production.Mine(s.seed,day).work(s.level,day,s.level.blocks(),s.building,draws);
      var output=new Warehouse.Output(s.level+"|"+s.building,Map.of(STONE,b.stone(),COMMON,b.common(),
          RARE,b.rare(),DIAMOND,b.diamond(),NETHERITE,b.netherite()),draws.stream().map(Settlement::item).toList());
      return new Warehouse.DayOutput(s.seed,output);
    }));
  }
  static String item(Production.Material material){
    return switch(material){
      case COMMON -> COMMON;
      case RARE -> RARE;
      case DIAMOND -> DIAMOND;
      case NETHERITE -> NETHERITE;
      case STONE -> STONE;
    };
  }
  static void check(boolean condition){if(!condition)throw new AssertionError();}
  static void create(Path store,int stone,int ore)throws IOException{
    var rules=new HashMap<String,Warehouse.Rule>();
    rules.put(STONE,new Warehouse.Rule(Warehouse.Group.BUILDING,Warehouse.Use.CONSTRUCTION));
    for(String item:List.of(COMMON,RARE,DIAMOND,NETHERITE))
      rules.put(item,new Warehouse.Rule(Warehouse.Group.ORE,Warehouse.Use.TRADE));
    var limits=Map.of(Warehouse.Group.BUILDING,320,Warehouse.Group.ORE,ore,
        Warehouse.Group.QUEST,0,Warehouse.Group.FOOD,0);
    new Warehouse(rules,limits,120,0,stone==0?Map.of():Map.of(STONE,stone)).save(store);
  }
  static void testRotation(Path dir)throws Exception{
    var level=Production.load(Path.of("data/production.csv")).get(4);
    var roster=List.of(new Source("a",6,level,false),new Source("b",77,level,false));
    for(int period:List.of(1,2,3,4)){
      Path file=dir.resolve("period"+period);
      create(file,320,1);
      int day=0;
      if(period==4){
        calendar(file,roster,0,1);
        check(Warehouse.commit(file,"warmup",Warehouse.Action.TAKE,COMMON,1));day++;
      }
      int start=day,step=period==4?2:period;
      for(int n=0;n<60;n++){
        check(calendar(file,n%2==0?roster:roster.reversed(),day,step)==step);
        check(Warehouse.commit(file,"sale"+n,Warehouse.Action.TAKE,COMMON,1));
        day+=step;
      }
      var receipts=Warehouse.open(file).snapshot().receipts();
      int a=0,b=0;
      for(int i=start;i<day;i++){
        if(receipts.containsKey("@mine/a/"+i+"/"+COMMON))a++;
        if(receipts.containsKey("@mine/b/"+i+"/"+COMMON))b++;
      }
      System.out.println("period="+step+" start="+start+" a="+a+" b="+b);
      check(a+b==60 && Math.abs(a-b)<=2);
    }
    // A retry after consumption can contain both committed days and a new suffix.
    var three=List.of(roster.getFirst(),roster.getLast(),new Source("c",99,level,false));
    Path exact=dir.resolve("exact"),retry=dir.resolve("retry");
    create(exact,320,2);
    check(calendar(exact,three,0,6)==6);
    Path early=Files.copy(exact,dir.resolve("sale-first"));
    Path late=Files.copy(exact,dir.resolve("sale-last"));
    check(Warehouse.commit(early,"sale",Warehouse.Action.TAKE,COMMON,2));
    for(Path path:List.of(early,late))check(calendar(path,three,0,12)==6);
    check(Warehouse.commit(late,"sale",Warehouse.Action.TAKE,COMMON,2));
    check(Files.mismatch(early,late)!=-1);
    try(var pool=java.util.concurrent.Executors.newFixedThreadPool(2)){
      for(int n=0;n<24;n++){
        Path race=Files.copy(exact,dir.resolve("race"+n));
        var start=new java.util.concurrent.CyclicBarrier(2);
        var sale=pool.submit(()->{start.await();return Warehouse.commit(race,"sale",Warehouse.Action.TAKE,COMMON,2);});
        var days=pool.submit(()->{start.await();return calendar(race,three.reversed(),0,12);});
        check(sale.get() && days.get()==6);
        Path reference=Files.mismatch(early,race)==-1?early:late;
        check(Files.mismatch(reference,race)==-1);
        check(!Warehouse.commit(race,"sale",Warehouse.Action.TAKE,COMMON,2));
        check(calendar(race,three,0,12)==0 && Files.mismatch(reference,race)==-1);
      }
    }
    Files.copy(exact,retry);
    for(int day=6;day<=72;day+=6){
      for(Path file:List.of(exact,retry)){
        var stock=Warehouse.open(file).snapshot().available();
        int sold=0;
        for(String item:List.of(COMMON,RARE,DIAMOND,NETHERITE)){
          int qty=stock.getOrDefault(item,0);
          if(qty>0)check(Warehouse.commit(file,"sale/"+day+"/"+item,Warehouse.Action.TAKE,item,qty));
          sold+=qty;
        }
        check(sold==2);
      }
      check(calendar(retry,three.reversed(),day-6,6)==0);
      check(Files.mismatch(exact,retry)==-1);
      check(calendar(exact,three,day,6)==6);
      check(calendar(retry,three.reversed(),day-6,12)==6);
      check(Files.mismatch(exact,retry)==-1);
    }
  }
  static void testCalendar(Path dir)throws Exception{
    var levels=Production.load(Path.of("data/production.csv"));
    var a=new Source("a",6,levels.getFirst(),false);
    var b=new Source("b",77,levels.getLast(),false);
    var roster=List.of(a,b);
    Path whole=dir.resolve("calendar");
    create(whole,320,256);
    check(calendar(whole,roster,0,1008)==1008);
    check(calendar(whole,roster.reversed(),0,1008)==0);
    check(Warehouse.open(whole).room(COMMON)==0);
    for(int size:new int[]{1,12,24,48}){
      Path split=dir.resolve("split-"+size);
      create(split,320,256);
      for(int i=0;i<48;i+=size)check(calendar(split,roster.reversed(),i,size)==size);
      check(calendar(split,roster,48,960)==960);
      check(Files.mismatch(whole,split)==-1);
    }
    byte[] before=Files.readAllBytes(whole);
    try{calendar(whole,List.of(a),1008,1);throw new AssertionError();}catch(IllegalArgumentException expected){}
    try{calendar(whole,List.of(a,a),1008,1);throw new AssertionError();}catch(IllegalArgumentException expected){}
    try{mine(whole,"a",6,a.level,1008,false);throw new AssertionError();}catch(IllegalArgumentException expected){}
    try{calendar(whole,List.of(a,new Source("b",78,b.level,false)),1008,1);throw new AssertionError();}
    catch(IllegalArgumentException expected){}
    check(Arrays.equals(before,Files.readAllBytes(whole)));
    Path online=dir.resolve("online"),offline=dir.resolve("offline");
    for(Path store:List.of(online,offline)){
      create(store,320,256);
      for(int start:new int[]{0,24}){
        int chunk=store.equals(online)?1:24;
        for(int day=start;day<start+24;day+=chunk)calendar(store,roster,day,chunk);
        check(Warehouse.commit(store,"sale"+start,Warehouse.Action.TAKE,COMMON,30));
      }
    }
    check(Files.mismatch(online,offline)==-1);
    System.out.println(Warehouse.open(whole).snapshot().available());
  }
  public static void main(String[] args)throws Exception{
    var level=Production.load(Path.of("data/production.csv")).getLast();
    Path dir=Files.createTempDirectory("settlement"),full=dir.resolve("full"),free=dir.resolve("free");
    testCalendar(dir);testRotation(dir);
    create(full,320,5000);create(free,0,5000);
    for(int i=0;i<10;i++){
      for(Path store:List.of(full,free))check(mine(store,"mine_a",77,level,i,false));
      var a=Warehouse.open(full).snapshot().available();
      var b=Warehouse.open(free).snapshot().available();
      for(String item:List.of(COMMON,RARE,DIAMOND,NETHERITE))check(Objects.equals(a.get(item),b.get(item)));
    }
    check(Warehouse.commit(full,"sale",Warehouse.Action.TAKE,STONE,100));
    byte[] before=Files.readAllBytes(full);
    check(!mine(full,"mine_a",77,level,9,false));
    try{mine(full,"mine_a",78,level,9,false);throw new AssertionError();}catch(IllegalArgumentException expected){}
    try{mine(full,"mine_a",77,level,11,false);throw new AssertionError();}catch(IllegalArgumentException expected){}
    check(Arrays.equals(before,Files.readAllBytes(full)));
    check(mine(full,"mine_a",77,level,10,true));
    check(Warehouse.open(full).room(STONE)==100);
    check(mine(full,"mine_a",77,level,11,false));
    int stone=new Production.Mine(77,11).work(level,11,100,false).stone();
    check(Warehouse.open(full).room(STONE)==100-stone);
    Path blocked=dir.resolve("blocked");create(blocked,320,0);
    check(mine(blocked,"mine_b",77,level,0,false));
    check(!mine(blocked,"mine_b",77,level,0,false));
    check(Warehouse.open(blocked).snapshot().available().equals(Map.of(STONE,320)));
    try{mine(blocked,"mine_b",78,level,1,false);throw new AssertionError();}catch(IllegalArgumentException expected){}
    try(var pool=java.util.concurrent.Executors.newFixedThreadPool(2)){
      var barrier=new java.util.concurrent.CyclicBarrier(2);
      java.util.concurrent.Callable<Boolean> task=()->{
        barrier.await();
        return mine(full,"mine_a",77,level,12,false);
      };
      var x=pool.submit(task);var y=pool.submit(task);
      check(x.get()!=y.get());
      check(!mine(full,"mine_a",77,level,12,false));
    }
    // Independently reconstruct the first shift in draw order for each remaining ore capacity.
    var expectedOrder=new ArrayList<String>();
    var rng=new SplittableRandom(77);
    for(int i=0;i<level.blocks();i++){
      String id=item(level.roll(rng.nextInt(Production.SCALE)));
      if(!id.equals(STONE))expectedOrder.add(id);
    }
    for(int room=0;room<=expectedOrder.size()+1;room++){
      Path limited=dir.resolve("capacity"+room);
      create(limited,320,room);
      check(mine(limited,"mine",77,level,0,false));
      var expected=new HashMap<String,Integer>();expected.put(STONE,320);
      expectedOrder.stream().limit(room).forEach(id->expected.merge(id,1,Integer::sum));
      check(Warehouse.open(limited).snapshot().available().equals(expected));
      check(!mine(limited,"mine",77,level,0,false));
    }
    Path lastSlot=dir.resolve("last-slot");create(lastSlot,320,1);
    byte[] untouched=Files.readAllBytes(lastSlot);
    var pair=Map.of(COMMON,1,DIAMOND,1);
    for(var invalid:List.of(List.<String>of(),List.of(COMMON),List.of(COMMON,COMMON),List.of(COMMON,DIAMOND,RARE))){
      try{
        Warehouse.receiveShifts(lastSlot,"test",77,0,List.of(new Warehouse.Output("pair",pair,invalid)));
        throw new AssertionError();
      }catch(IllegalArgumentException expected){}
      check(Arrays.equals(untouched,Files.readAllBytes(lastSlot)));
    }
    check(Warehouse.receiveShifts(lastSlot,"test",77,0,List.of(
        new Warehouse.Output("pair",pair,List.of(COMMON,DIAMOND))))==1);
    check(Warehouse.open(lastSlot).snapshot().available().equals(Map.of(STONE,320,COMMON,1)));
    byte[] ordered=Files.readAllBytes(lastSlot);
    check(Warehouse.receiveShifts(lastSlot,"test",77,0,List.of(
        new Warehouse.Output("pair",pair,List.of(COMMON,DIAMOND))))==0);
    try{
      Warehouse.receiveShifts(lastSlot,"test",77,0,List.of(
          new Warehouse.Output("pair",pair,List.of(DIAMOND,COMMON))));
      throw new AssertionError();
    }catch(IllegalArgumentException expected){}
    check(Arrays.equals(ordered,Files.readAllBytes(lastSlot)));
    Path whole=dir.resolve("whole"),split=dir.resolve("split");
    create(whole,0,Integer.MAX_VALUE);create(split,0,Integer.MAX_VALUE);
    check(catchUp(whole,"mine",77,level,0,1008,false)==1008);
    check(catchUp(split,"mine",77,level,0,503,false)==503);
    check(catchUp(split,"mine",77,level,500,508,false)==505);
    check(Files.mismatch(whole,split)==-1);
    check(catchUp(split,"mine",77,level,0,1008,false)==0);
    check(Files.mismatch(whole,split)==-1);
    var totals=Warehouse.open(whole).snapshot().available();
    var reference=new Production.Mine(77,0);
    int stoneSum=0,common=0,rare=0,diamond=0,netherite=0;
    for(int i=0;i<1008;i++){
      var batch=reference.work(level,i,320-stoneSum,false);
      stoneSum+=batch.stone();common+=batch.common();rare+=batch.rare();
      diamond+=batch.diamond();netherite+=batch.netherite();
    }
    check(totals.getOrDefault(STONE,0)==stoneSum && totals.getOrDefault(COMMON,0)==common &&
        totals.getOrDefault(RARE,0)==rare && totals.getOrDefault(DIAMOND,0)==diamond &&
        totals.getOrDefault(NETHERITE,0)==netherite);
    for(int n:new int[]{0,1009}){
      try{catchUp(split,"mine",77,level,1008,n,false);throw new AssertionError();}
      catch(IllegalArgumentException expected){}
    }
    try{catchUp(split,"mine",77,level,1007,2,true);throw new AssertionError();}
    catch(IllegalArgumentException expected){}
    check(Files.mismatch(whole,split)==-1);
    System.out.println("PASS settlement shifts, quotas, replay and construction pause");
  }
}
