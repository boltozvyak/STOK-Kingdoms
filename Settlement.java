import java.nio.file.*;
import java.util.*;
import java.io.IOException;

/** One production shift and its warehouse receipts commit in a single snapshot. */
public final class Settlement {
  static final String STONE="minecraft:cobblestone",COMMON="stok:common_ore",RARE="stok:rare_ore",
      DIAMOND="minecraft:diamond",NETHERITE="minecraft:ancient_debris";
  static boolean mine(Path store,String source,long seed,Production.Level level,long shift,boolean building)
      throws IOException{
    var result=new Production.Mine(seed,shift).work(level,shift,level.blocks(),building);
    String signature=level+"|"+building;
    return Warehouse.receiveShift(store,source,seed,shift,signature,Map.of(STONE,result.stone(),
        COMMON,result.common(),RARE,result.rare(),DIAMOND,result.diamond(),NETHERITE,result.netherite()));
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
  public static void main(String[] args)throws Exception{
    var level=Production.load(Path.of("data/production.csv")).getLast();
    Path dir=Files.createTempDirectory("settlement"),full=dir.resolve("full"),free=dir.resolve("free");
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
        try{return mine(full,"mine_a",77,level,12,false);}
        catch(IOException conflict){return mine(full,"mine_a",77,level,12,false);}
      };
      var x=pool.submit(task);var y=pool.submit(task);
      check(x.get()!=y.get());
      check(!mine(full,"mine_a",77,level,12,false));
    }
    System.out.println("PASS settlement shifts, quotas, replay and construction pause");
  }
}
