import java.io.*;
import java.nio.file.*;
import java.util.*;

/** One worker, one indexed shift. Rates are counts per 100,000 draws. */
public final class Production {
  static final int SCALE=100_000;
  enum Material { STONE, COMMON, RARE, DIAMOND, NETHERITE }
  record Level(int level,int logs,int blocks,int common,int rare,int diamond,int netherite,int costTenths){
    Level{
      if(level<1 || level>12 || logs<=0 || blocks<=0 || blocks>SCALE || costTenths<=0 ||
          common<0 || rare<0 || diamond<0 || netherite<0 ||
          (long)common+rare+diamond+netherite>SCALE || (level<6 && rare!=0) ||
          (level<9 && (diamond!=0 || netherite!=0)))throw new IllegalArgumentException("production level");
    }
    int cost(int base){
      if(base<0)throw new IllegalArgumentException("base");
      return Math.toIntExact(((long)base*costTenths+9)/10);
    }
    Material roll(int ticket){
      if(ticket<0 || ticket>=SCALE)throw new IllegalArgumentException("ticket");
      if(ticket<common)return Material.COMMON;
      if(ticket<common+rare)return Material.RARE;
      if(ticket<common+rare+diamond)return Material.DIAMOND;
      if(ticket<common+rare+diamond+netherite)return Material.NETHERITE;
      return Material.STONE;
    }
  }
  static List<Level> load(Path file)throws IOException{
    var lines=Files.readAllLines(file);
    if(lines.size()!=13 || !lines.getFirst().equals("level,logs,blocks,common,rare,diamond,netherite,costTenths"))
      throw new IOException("expected production header and twelve levels");
    var levels=new ArrayList<Level>();
    for(int i=1;i<=12;i++)try{
      int[] a=Arrays.stream(lines.get(i).split(",",-1)).mapToInt(Integer::parseInt).toArray();
      if(a.length!=8 || a[0]!=i)throw new IllegalArgumentException();
      levels.add(new Level(i,a[1],a[2],a[3],a[4],a[5],a[6],a[7]));
    }catch(IllegalArgumentException e){throw new IOException(file+" line "+(i+1),e);}
    return List.copyOf(levels);
  }
  record Batch(long shift,int stone,int discardedStone,int common,int rare,int diamond,int netherite){
    int total(){return stone+discardedStone+common+rare+diamond+netherite;}
  }
  static final class Mine {
    final long seed;
    private long next;
    Mine(long seed,long next){
      if(next<0)throw new IllegalArgumentException("shift");
      this.seed=seed;this.next=next;
    }
    synchronized long nextShift(){return next;}
    synchronized Batch work(Level level,long shift,int stoneRoom,boolean building){
      if(shift!=next || shift==Long.MAX_VALUE || stoneRoom<0 || level==null)
        throw new IllegalArgumentException("shift or capacity");
      var random=new SplittableRandom(seed+0xD1342543DE82EF95L*shift);
      int[] counts=new int[Material.values().length];
      if(!building)for(int i=0;i<level.blocks;i++)counts[level.roll(random.nextInt(SCALE)).ordinal()]++;
      int kept=Math.min(stoneRoom,counts[0]);
      next++;
      return new Batch(shift,kept,counts[0]-kept,counts[1],counts[2],counts[3],counts[4]);
    }
  }
  enum Cell { AIR, OWN_TREE, ROOF, FOREIGN }
  enum Status { READY, BUILDING, FULL, DEPLETED, NO_TEMPLATE, ROOF, FOREIGN }
  record Harvest(int logs,int replant,Status status){}
  // The world adapter supplies marked natural wood outside the settlement and
  // the complete footprint of a checked template, including crown clearance.
  static Harvest forestry(Level level,int room,int markedLogs,boolean building,
                          int trunkWidth,int templateWidth,List<Cell> footprint){
    if(room<0 || markedLogs<0)throw new IllegalArgumentException("negative stock");
    if(building)return new Harvest(0,0,Status.BUILDING);
    if(room==0)return new Harvest(0,0,Status.FULL);
    int logs=Math.min(room,level.logs);
    if(level.level<=4){
      int cut=Math.min(markedLogs,logs);
      return new Harvest(cut,cut,cut==0?Status.DEPLETED:Status.READY);
    }
    if(level.level<=8){
      if((trunkWidth!=1 && trunkWidth!=2) || templateWidth!=trunkWidth ||
          footprint==null || footprint.size()<trunkWidth*trunkWidth)
        return new Harvest(0,0,Status.NO_TEMPLATE);
      for(Cell cell:footprint){
        if(cell==Cell.ROOF)return new Harvest(0,0,Status.ROOF);
        if(cell!=Cell.AIR && cell!=Cell.OWN_TREE)return new Harvest(0,0,Status.FOREIGN);
      }
    }
    return new Harvest(logs,0,Status.READY);
  }
  static void testForestry(List<Level> levels){
    for(Level l:levels){
      check(forestry(l,120,120,true,1,1,List.of(Cell.AIR)).status==Status.BUILDING);
      check(forestry(l,0,120,false,1,1,List.of(Cell.AIR)).status==Status.FULL);
      if(l.level<=4){
        check(forestry(l,120,0,false,0,0,null).status==Status.DEPLETED);
        check(forestry(l,5,7,false,0,0,null).equals(new Harvest(5,5,Status.READY)));
      }else if(l.level<=8){
        var cells=new ArrayList<>(Collections.nCopies(64,Cell.AIR));
        check(forestry(l,120,0,false,2,1,cells).status==Status.NO_TEMPLATE);
        for(int i=0;i<cells.size();i++){
          cells.set(i,Cell.ROOF);
          check(forestry(l,120,0,false,2,2,cells).status==Status.ROOF);
          cells.set(i,Cell.FOREIGN);
          check(forestry(l,120,0,false,2,2,cells).status==Status.FOREIGN);
          cells.set(i,Cell.AIR);
        }
        check(forestry(l,120,0,false,2,2,cells).logs==l.logs);
      }else check(forestry(l,120,0,false,0,0,null).logs==l.logs);
    }
  }
  static void check(boolean ok){if(!ok)throw new AssertionError();}
  public static void main(String[] args)throws Exception{
    var levels=load(Path.of("data/production.csv"));
    for(Level l:levels){
      int[] bins=new int[5];
      for(int i=0;i<SCALE;i++)bins[l.roll(i).ordinal()]++;
      check(Arrays.equals(bins,new int[]{SCALE-l.common-l.rare-l.diamond-l.netherite,l.common,l.rare,l.diamond,l.netherite}));
    }
    testForestry(levels);
    Level top=levels.getLast();
    check(top.cost(32)==2688 && top.logs==104 && top.blocks==120);
    check(top.common==10500 && top.rare==850 && top.diamond==250 && top.netherite==25);
    Mine free=new Mine(73,0),full=new Mine(73,0);
    for(int i=0;i<1008;i++){
      Batch a=free.work(top,i,120,false), b=full.work(top,i,i<504?0:120,false);
      check(a.total()==120 && b.total()==120 && a.common==b.common && a.rare==b.rare &&
          a.diamond==b.diamond && a.netherite==b.netherite);
      if(i<504)check(b.stone==0 && b.discardedStone==a.stone);
      else check(a.equals(b));
      if(i==503)full=new Mine(full.seed,full.nextShift());
    }
    try{full.work(top,1007,120,false);throw new AssertionError();}catch(IllegalArgumentException expected){}
    check(full.work(top,1008,120,true).total()==0);
    System.out.println("PASS production levels=12 bins=1200000 shifts=1008");
  }
}
