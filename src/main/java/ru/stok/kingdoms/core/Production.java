package ru.stok.kingdoms.core;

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
    var lines=CoreData.text(file).lines().toList();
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
      return work(level,shift,stoneRoom,building,null);
    }
    synchronized Batch work(Level level,long shift,int stoneRoom,boolean building,List<Material> oreOrder){
      if(shift!=next || shift==Long.MAX_VALUE || stoneRoom<0 || level==null)
        throw new IllegalArgumentException("shift or capacity");
      var random=new SplittableRandom(seed+0xD1342543DE82EF95L*shift);
      int[] counts=new int[Material.values().length];
      if(!building)for(int i=0;i<level.blocks;i++){
        Material result=level.roll(random.nextInt(SCALE));
        counts[result.ordinal()]++;
        if(oreOrder!=null && result!=Material.STONE)oreOrder.add(result);
      }
      int kept=Math.min(stoneRoom,counts[0]);
      next++;
      return new Batch(shift,kept,counts[0]-kept,counts[1],counts[2],counts[3],counts[4]);
    }
  }
  // Returned totals are already credited. They must not be deposited a second time.
  record Stock(long next,int stone,long discarded,long common,long rare,long diamond,long netherite){
    Stock add(Batch b){
      if(b.shift()!=next)throw new IllegalArgumentException("shift sequence");
      return new Stock(Math.incrementExact(next),Math.addExact(stone,b.stone),
          Math.addExact(discarded,b.discardedStone),Math.addExact(common,b.common),
          Math.addExact(rare,b.rare),Math.addExact(diamond,b.diamond),Math.addExact(netherite,b.netherite));
    }
  }
  record Depot(long seed,Level level,int capacity,Stock stock){
    private static final int MAGIC=0x4d494e31;
    private static final int SIZE=104;
    private static final int MAX_SHIFTS=1008;
    Depot{
      if(level==null || capacity<0 || stock.next<0 || stock.stone<0 || stock.stone>capacity ||
          stock.discarded<0 || stock.common<0 || stock.rare<0 || stock.diamond<0 || stock.netherite<0)
        throw new IllegalArgumentException("invalid depot");
      long total=Math.addExact(Math.addExact(stock.stone,stock.discarded),
          Math.addExact(Math.addExact(stock.common,stock.rare),Math.addExact(stock.diamond,stock.netherite)));
      if(total%level.blocks!=0 || total/level.blocks>stock.next)throw new IllegalArgumentException("production total");
    }
    private byte[] encode(){
      var buf=java.nio.ByteBuffer.allocate(SIZE);
      buf.putInt(MAGIC).putLong(seed);
      for(int v:new int[]{level.level,level.logs,level.blocks,level.common,level.rare,level.diamond,
          level.netherite,level.costTenths,capacity})buf.putInt(v);
      buf.putLong(stock.next).putInt(stock.stone).putLong(stock.discarded).putLong(stock.common)
          .putLong(stock.rare).putLong(stock.diamond).putLong(stock.netherite);
      var crc=new java.util.zip.CRC32C();crc.update(buf.array(),0,buf.position());
      buf.putInt((int)crc.getValue());return buf.array();
    }
    static Depot open(Path file)throws IOException{
      byte[] bytes=Files.readAllBytes(file);
      if(bytes.length!=SIZE)throw new IOException("mine size");
      var buf=java.nio.ByteBuffer.wrap(bytes);
      var crc=new java.util.zip.CRC32C();crc.update(bytes,0,SIZE-4);
      if(buf.getInt()!=MAGIC || buf.getInt(SIZE-4)!=(int)crc.getValue())throw new IOException("mine checksum");
      try{
        long seed=buf.getLong();
        var level=new Level(buf.getInt(),buf.getInt(),buf.getInt(),buf.getInt(),buf.getInt(),buf.getInt(),buf.getInt(),buf.getInt());
        return new Depot(seed,level,buf.getInt(),new Stock(buf.getLong(),buf.getInt(),buf.getLong(),buf.getLong(),
            buf.getLong(),buf.getLong(),buf.getLong()));
      }catch(IllegalArgumentException|ArithmeticException ex){throw new IOException("mine data",ex);}
    }
    private void save(Path file)throws IOException{
      Path tmp=Files.createTempFile(file.getParent(),"mine-",".tmp");
      try{
        try(var out=java.nio.channels.FileChannel.open(tmp,StandardOpenOption.WRITE)){
          var bytes=java.nio.ByteBuffer.wrap(encode());
          while(bytes.hasRemaining())out.write(bytes);
          out.force(true);
        }
        Files.move(tmp,file,StandardCopyOption.ATOMIC_MOVE,StandardCopyOption.REPLACE_EXISTING);
      }finally{Files.deleteIfExists(tmp);}
    }
    static synchronized void create(Path path,long seed,Level level,int capacity)throws IOException{
      Path file=path.toAbsolutePath().normalize();
      try(var ch=java.nio.channels.FileChannel.open(Path.of(file+".lock"),StandardOpenOption.CREATE,
          StandardOpenOption.WRITE);var lock=ch.lock()){
        if(!Files.notExists(file))throw new FileAlreadyExistsException(file.toString());
        new Depot(seed,level,capacity,new Stock(0,0,0,0,0,0,0)).save(file);
      }
    }
    static synchronized Stock advance(Path path,long expected,int count,boolean building)throws IOException{
      if(count<1 || count>MAX_SHIFTS)throw new IllegalArgumentException("shift count");
      Path file=path.toAbsolutePath().normalize();
      try(var ch=java.nio.channels.FileChannel.open(Path.of(file+".lock"),StandardOpenOption.CREATE,
          StandardOpenOption.WRITE);var lock=ch.lock()){
        Depot d=open(file);
        Stock s=d.stock;
        if(expected!=s.next)throw new IllegalArgumentException("stale shift");
        Mine mine=new Mine(d.seed,s.next);
        for(int i=0;i<count;i++)s=s.add(mine.work(d.level,s.next,d.capacity-s.stone,building));
        new Depot(d.seed,d.level,d.capacity,s).save(file);
        return s;
      }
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
  static void testDepot(Level level)throws Exception{
    Path dir=Files.createTempDirectory("production");
    Path whole=dir.resolve("whole"),split=dir.resolve("split");
    for(Path file:List.of(whole,split))Depot.create(file,77,level,320);
    Stock full=Depot.advance(whole,0,1008,false);
    Depot.advance(split,0,503,false);
    check(Depot.open(split).stock.next==503);
    check(Depot.advance(split,503,505,false).equals(full));
    check(Files.mismatch(whole,split)==-1 && full.stone==320);
    check(full.stone+full.discarded+full.common+full.rare+full.diamond+full.netherite==120960);
    try{Depot.advance(split,503,505,false);throw new AssertionError();}catch(IllegalArgumentException expected){}
    try{Depot.create(split,99,level,100);throw new AssertionError();}catch(FileAlreadyExistsException expected){}
    check(Files.mismatch(whole,split)==-1);
    Stock paused=Depot.advance(split,1008,2,true);
    check(paused.equals(new Stock(1010,full.stone,full.discarded,full.common,full.rare,full.diamond,full.netherite)));
    try(var pool=java.util.concurrent.Executors.newFixedThreadPool(2)){
      var gate=new java.util.concurrent.CyclicBarrier(2);
      java.util.concurrent.Callable<Boolean> request=()->{
        gate.await();
        try{Depot.advance(split,1010,1,false);return true;}catch(IllegalArgumentException e){return false;}
      };
      var first=pool.submit(request);var second=pool.submit(request);
      check(first.get()!=second.get() && Depot.open(split).stock.next==1011);
    }
    byte[] bad=Files.readAllBytes(whole);bad[60]^=1;Files.write(whole,bad);
    try{Depot.advance(whole,1008,1,false);throw new AssertionError();}catch(IOException expected){}
    check(Arrays.equals(bad,Files.readAllBytes(whole)));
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
    testDepot(top);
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
