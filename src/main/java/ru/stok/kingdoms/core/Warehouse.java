package ru.stok.kingdoms.core;

import java.util.*;
import java.io.*;
import java.nio.file.*;

/** Single settlement. All externally visible stock views are immutable. */
public final class Warehouse {
  static final class Stale extends IOException {
    Stale(){super("stale warehouse");}
  }
  interface Attempt<T>{T run()throws IOException;}
  private static final class Queue {
    final java.util.concurrent.locks.ReentrantLock lock=new java.util.concurrent.locks.ReentrantLock(true);
    int users;
  }
  private static final Map<Path,Queue> queues=new HashMap<>();
  // Count waiters as well as owners so the queue cannot disappear during handoff.
  static <T> T submit(Path path,Attempt<T> request)throws IOException{
    Path key=path.toAbsolutePath().normalize();
    Queue queue;
    synchronized(queues){
      queue=queues.computeIfAbsent(key,k->new Queue());
      queue.users++;
    }
    queue.lock.lock();
    try{return retryConflict(request);}
    finally{
      queue.lock.unlock();
      synchronized(queues){if(--queue.users==0)queues.remove(key);}
    }
  }
  // Only replay immutable requests that reopen the warehouse on every attempt.
  static <T> T retryConflict(Attempt<T> request)throws IOException{
    for(int attempt=1;;attempt++){
      try{return request.run();}
      catch(Stale conflict){if(attempt>=3)throw conflict;}
    }
  }
  enum Group { FOOD, BUILDING, ORE, QUEST }
  enum Use { CONSUMPTION, CONSTRUCTION, TRADE }
  record Rule(Group group,Use use){
    Rule{Objects.requireNonNull(group);Objects.requireNonNull(use);}
  }
  enum Action { RECEIVE, TAKE, RETURN, SHIFT }
  record Transfer(Action action,String item,int quantity){}
  record Snapshot(Map<String,Integer> available,Map<String,Integer> quarantine,Map<String,Transfer> receipts){
    Snapshot{
      available=Map.copyOf(available);
      quarantine=Map.copyOf(quarantine);
      receipts=Collections.unmodifiableMap(new LinkedHashMap<>(receipts));
    }
  }
  private final Map<String,Rule> rules;
  private final Map<Group,Integer> limits;
  private final int stoneLimit;
  private static final String STONE="minecraft:cobblestone";
  private final int blocksPerShift,ordered;
  private final Map<String,Integer> initial;
  private final Map<String,Transfer> journal=new LinkedHashMap<>();
  private Map<String,Integer> available,quarantine;
  private Snapshot cached;
  private byte[] baseline;
  private static void require(boolean ok){if(!ok)throw new IllegalArgumentException();}
  private static void itemId(String id){
    require(id!=null && id.matches("[a-z0-9_.-]+:[a-z0-9_./-]+"));
  }
  Warehouse(Map<String,Rule> allowed,Map<Group,Integer> quotas,int blocksPerShift,int ordered,
            Map<String,Integer> existing){
    this.blocksPerShift=blocksPerShift;this.ordered=ordered;initial=Map.copyOf(existing);
    rules=Map.copyOf(allowed);limits=Map.copyOf(quotas);
    rules.keySet().forEach(Warehouse::itemId);
    for(Group g:Group.values())require(limits.getOrDefault(g,-1)>=0);
    require(blocksPerShift>0 && ordered>=0);
    stoneLimit=Math.toIntExact(3L*blocksPerShift+ordered);
    var stock=new HashMap<String,Integer>();
    var held=new HashMap<String,Integer>();
    existing.forEach((id,n)->{
      require(id!=null && !id.isBlank() && n>0);
      (rules.containsKey(id)?stock:held).put(id,n);
    });
    // Existing excess is retained; a full category cannot accept further deliveries.
    available=stock;quarantine=held;
  }
  static Warehouse restore(Map<String,Rule> allowed,Map<Group,Integer> quotas,int blocksPerShift,
                           int ordered,Map<String,Integer> initial,Snapshot saved){
    var result=new Warehouse(allowed,quotas,blocksPerShift,ordered,initial);
    saved.receipts.forEach((id,t)->result.recordTransfer(id,t.action,t.item,t.quantity));
    require(result.snapshot().equals(saved));
    return result;
  }
  synchronized Snapshot snapshot(){
    if(cached==null)cached=new Snapshot(available,quarantine,journal);
    return cached;
  }
  synchronized int room(String item){
    Rule rule=rules.get(item);
    if(rule==null)return 0;
    long left=limits.get(rule.group);
    for(var e:available.entrySet())
      if(rules.get(e.getKey()).group==rule.group)left-=e.getValue();
    if(STONE.equals(item))left=Math.min(left,(long)stoneLimit-available.getOrDefault(item,0));
    return (int)Math.max(0,left);
  }
  // A replay acknowledges the previous transfer but authorizes no new movement.
  synchronized boolean apply(String id,Action action,String item,int quantity){
    require(action!=Action.SHIFT && id!=null && !id.startsWith("@mine/"));
    return recordTransfer(id,action,item,quantity);
  }
  private boolean recordTransfer(String id,Action action,String item,int quantity){
    require(id!=null && !id.isBlank() && action!=null && item!=null && quantity>0);
    Transfer requested=new Transfer(action,item,quantity);
    Transfer prior=journal.get(id);
    if(prior!=null){require(prior.equals(requested));return false;}
    if(action==Action.SHIFT){
      require(id.startsWith("@mine/") && !item.isBlank() &&
          (quantity==1 || (id.startsWith("@mine//day/") && item.startsWith("rotation-v2:") &&
          quantity<=item.substring("rotation-v2:".length()).split(",").length)));
      journal.put(id,requested);cached=null;return true;
    }
    boolean held=action==Action.RETURN;
    if(!held)require(rules.containsKey(item));
    var balances=new HashMap<>(held?quarantine:available);
    int before=balances.getOrDefault(item,0);
    if(action==Action.RECEIVE){
      require(quantity<=room(item));
      balances.put(item,Math.addExact(before,quantity));
    }else{
      require(quantity<=before);
      if(quantity==before)balances.remove(item);else balances.put(item,before-quantity);
    }
    journal.put(id,requested);
    if(held)quarantine=balances;else available=balances;
    cached=null;
    return true;
  }
  // Use a private copy of the warehouse so a failed shift cannot expose partial stock.
  record Output(String signature,Map<String,Integer> goods,List<String> oreOrder){
    Output(String signature,Map<String,Integer> goods){this(signature,goods,List.of());}
    Output{goods=Map.copyOf(goods);oreOrder=List.copyOf(oreOrder);}
  }
  static boolean receiveShift(Path file,String mine,long seed,long shift,String signature,Map<String,Integer> goods)throws IOException{
    return receiveShifts(file,mine,seed,shift,List.of(new Output(signature,goods)))==1;
  }
  static int receiveShifts(Path file,String mine,long seed,long first,List<Output> shifts)throws IOException{
    shifts=List.copyOf(shifts);
    require(!shifts.isEmpty() && shifts.size()<=1008 && first>=0 && first<=Long.MAX_VALUE-shifts.size());
    Warehouse copy=open(file);
    require(!copy.journal.containsKey("@mine//day/0"));
    int added=0;
    for(Output output:shifts){
      if(copy.acceptShift(mine,seed,first++,output.signature,output.goods,output.oreOrder))added++;
    }
    if(added>0)copy.save(file);
    return added;
  }
  record DayOutput(long seed,Output output){}
  interface Schedule {DayOutput get(long day,int index);}
  static int receiveCalendar(Path file,List<String> roster,long first,int days,Schedule schedule)throws IOException{
    roster=List.copyOf(roster);
    require(!roster.isEmpty() && roster.equals(List.copyOf(new TreeSet<>(roster))));
    require(days>0 && days<=1008 && first>=0 && first<=Long.MAX_VALUE-days);
    Warehouse w=open(file);
    if(!w.journal.containsKey("@mine//day/0"))
      require(w.journal.values().stream().noneMatch(t->t.action==Action.SHIFT));
    String ids=String.join(",",roster);
    Transfer initial=w.journal.get("@mine//day/0");
    boolean legacy=initial!=null && initial.item.equals("rotation-v1:"+ids);
    String policy=(legacy?"rotation-v1:":"rotation-v2:")+ids;
    int added=0;
    for(long day=first;day<first+days;day++){
      String key="@mine//day/"+day;
      int lead=0;
      if(day>0){
        Transfer prev=w.journal.get("@mine//day/"+(day-1));
        require(prev!=null && prev.action==Action.SHIFT && policy.equals(prev.item));
        lead=legacy?(int)(day%roster.size()):prev.quantity-1;
        require(lead>=0 && lead<roster.size());
      }
      Transfer saved=w.journal.get(key);
      boolean fresh=saved==null;
      if(!fresh)require(saved.action==Action.SHIFT && policy.equals(saved.item) && saved.quantity<=roster.size());
      if(fresh && legacy)require(w.recordTransfer(key,Action.SHIFT,policy,1));
      var batch=new ArrayList<DayOutput>();
      long demand=0;
      String sample=null;
      for(int i=0;i<roster.size();i++){
        DayOutput entry=schedule.get(day,i);
        batch.add(entry);
        demand+=entry.output.oreOrder.size();
        if(!entry.output.oreOrder.isEmpty())sample=entry.output.oreOrder.getFirst();
      }
      int room=sample==null?0:w.room(sample);
      boolean contested=!legacy && fresh && room>0 && demand>room;
      int next=lead;
      for(int offset=0;offset<roster.size();offset++){
        int i=(lead+offset)%roster.size();
        DayOutput entry=batch.get(i);
        Output output=entry.output;
        boolean changed=w.acceptShift(roster.get(i),entry.seed,day,output.signature,output.goods,output.oreOrder);
        require(changed==fresh);
        if(contested && room>0){
          int left=w.room(sample);
          if(left<room)next=(i+1)%roster.size();
          room=left;
        }
      }
      if(fresh){
        if(!legacy)require(w.recordTransfer(key,Action.SHIFT,policy,next+1));
        added++;
      }
    }
    if(added!=0)w.save(file);
    return added;
  }
  private static String shiftDigest(long seed,String original,List<String> oreOrder){
    try{
      var digest=java.security.MessageDigest.getInstance("SHA-256");
      digest.update(original.getBytes(java.nio.charset.StandardCharsets.UTF_8));
      // Valid material IDs contain no zero bytes. Separate every ordered draw.
      for(String item:oreOrder){
        digest.update((byte)0);
        digest.update(item.getBytes(java.nio.charset.StandardCharsets.UTF_8));
      }
      return seed+"|v2|"+Base64.getUrlEncoder().withoutPadding().encodeToString(digest.digest());
    }catch(java.security.NoSuchAlgorithmException e){throw new AssertionError(e);}
  }
  private boolean acceptShift(String mine,long seed,long shift,String signature,Map<String,Integer> goods,List<String> oreOrder){
    require(mine!=null && mine.matches("[a-z0-9_]{1,48}") && shift>=0 && shift<Long.MAX_VALUE);
    require(signature!=null && !signature.isBlank());
    signature=seed+"|"+signature+"|"+new TreeMap<>(goods);
    String prefix="@mine/"+mine+"/",id=prefix+shift;
    if(shift>0){
      Transfer previous=journal.get(prefix+(shift-1));
      require(previous!=null && previous.action==Action.SHIFT && previous.item.startsWith(seed+"|"));
    }
    var acceptedGoods=new TreeMap<>(goods);
    {
      // The remaining ore slots go to the earliest actual draws, without another roll.
      var counts=new HashMap<String,Integer>();
      for(String item:oreOrder){
        require(rules.containsKey(item) && rules.get(item).group==Group.ORE);
        counts.merge(item,1,Integer::sum);
      }
      for(var e:goods.entrySet()){
        Rule rule=rules.get(e.getKey());
        require(rule!=null && e.getValue()>=0);
        if(rule.group==Group.ORE)require(e.getValue().equals(counts.getOrDefault(e.getKey(),0)));
      }
      for(var e:counts.entrySet()){
        require(e.getValue().equals(goods.get(e.getKey())));
        acceptedGoods.put(e.getKey(),0);
      }
      int slots=oreOrder.isEmpty()?0:Math.min(room(oreOrder.getFirst()),oreOrder.size());
      for(int i=0;i<slots;i++)acceptedGoods.merge(oreOrder.get(i),1,Integer::sum);
    }
    Transfer prior=journal.get(id);
    // Earlier journals have counts only. Do not invent an order for those entries.
    if(prior!=null && prior.equals(new Transfer(Action.SHIFT,signature,1)))return false;
    if(!recordTransfer(id,Action.SHIFT,shiftDigest(seed,signature,oreOrder),1))return false;
    for(var e:acceptedGoods.entrySet()){
      require(rules.containsKey(e.getKey()) && e.getValue()>=0);
      int accepted=Math.min(e.getValue(),room(e.getKey()));
      if(accepted>0)require(recordTransfer(id+"/"+e.getKey(),Action.RECEIVE,e.getKey(),accepted));
    }
    return true;
  }
  // The file stores the initial inventory and ordered journal once. Replaying
  // them reconstructs available and quarantined balances without a second ledger.
  private static final int MAGIC=0x57485331;
  private static int crc(byte[] bytes,int length){
    var sum=new java.util.zip.CRC32C();sum.update(bytes,0,length);return (int)sum.getValue();
  }
  private byte[] encode()throws IOException{
    var bytes=new ByteArrayOutputStream();
    try(var out=new DataOutputStream(bytes)){
      out.writeInt(MAGIC);out.writeInt(blocksPerShift);out.writeInt(ordered);
      for(Group g:Group.values())out.writeInt(limits.get(g));
      out.writeInt(rules.size());
      for(var e:new TreeMap<>(rules).entrySet()){
        out.writeUTF(e.getKey());out.writeUTF(e.getValue().group.name());out.writeUTF(e.getValue().use.name());
      }
      out.writeInt(initial.size());
      for(var e:new TreeMap<>(initial).entrySet()){out.writeUTF(e.getKey());out.writeInt(e.getValue());}
      out.writeInt(journal.size());
      for(var e:journal.entrySet()){
        Transfer t=e.getValue();
        out.writeUTF(e.getKey());out.writeUTF(t.action.name());out.writeUTF(t.item);out.writeInt(t.quantity);
      }
      out.writeInt(crc(bytes.toByteArray(),bytes.size()));
    }
    return bytes.toByteArray();
  }
  private static int count(DataInputStream in)throws IOException{
    int n=in.readInt();
    if(n<0 || n>in.available()/6)throw new IOException("warehouse count");
    return n;
  }
  static Warehouse open(Path file)throws IOException{
    byte[] bytes=Files.readAllBytes(file);
    if(bytes.length<4 || java.nio.ByteBuffer.wrap(bytes).getInt(bytes.length-4)!=crc(bytes,bytes.length-4))
      throw new IOException("warehouse checksum");
    try(var in=new DataInputStream(new ByteArrayInputStream(bytes,0,bytes.length-4))){
      if(in.readInt()!=MAGIC)throw new IOException("warehouse version");
      int blocks=in.readInt(),ordered=in.readInt();
      var quotas=new EnumMap<Group,Integer>(Group.class);
      for(Group group:Group.values())quotas.put(group,in.readInt());
      var rules=new HashMap<String,Rule>();
      for(int i=count(in);i>0;i--){
        String id=in.readUTF();
        require(rules.put(id,new Rule(Group.valueOf(in.readUTF()),Use.valueOf(in.readUTF())))==null);
      }
      var initial=new HashMap<String,Integer>();
      for(int i=count(in);i>0;i--)require(initial.put(in.readUTF(),in.readInt())==null);
      var w=new Warehouse(rules,quotas,blocks,ordered,initial);
      for(int i=count(in);i>0;i--)require(w.recordTransfer(in.readUTF(),Action.valueOf(in.readUTF()),in.readUTF(),in.readInt()));
      if(in.read()!=-1)throw new IOException("trailing warehouse data");
      w.baseline=bytes;
      return w;
    }catch(IllegalArgumentException|ArithmeticException e){throw new IOException("invalid warehouse",e);}
  }
  synchronized void save(Path path)throws IOException{
    Path file=path.toAbsolutePath().normalize();
    byte[] next=encode();
    synchronized(Warehouse.class){
      try(var channel=java.nio.channels.FileChannel.open(Path.of(file+".lock"),StandardOpenOption.CREATE,
          StandardOpenOption.WRITE);var lock=channel.lock()){
        byte[] disk=Files.notExists(file)?null:Files.readAllBytes(file);
        if(!Arrays.equals(disk,baseline))throw new Stale();
        if(Arrays.equals(disk,next))return;
        Path tmp=Files.createTempFile(file.getParent(),"warehouse-",".tmp");
        try{
          try(var out=java.nio.channels.FileChannel.open(tmp,StandardOpenOption.WRITE)){
            var buf=java.nio.ByteBuffer.wrap(next);
            while(buf.hasRemaining())out.write(buf);
            out.force(true);
          }
          Files.move(tmp,file,StandardCopyOption.ATOMIC_MOVE,StandardCopyOption.REPLACE_EXISTING);
          baseline=next;
        }finally{Files.deleteIfExists(tmp);}
      }
    }
  }
  enum Status { ABSENT, CONFIRMED, CONFLICT }
  // Point-in-time observation only. An absent request may still be in flight.
  static Status status(Path path,String id,Action action,String item,int quantity)throws IOException{
    require(id!=null && !id.isBlank() && !id.startsWith("@mine/") && action!=null &&
        action!=Action.SHIFT && item!=null && !item.isBlank() && quantity>0);
    Transfer stored=open(path).journal.get(id);
    if(stored==null)return Status.ABSENT;
    return stored.equals(new Transfer(action,item,quantity))?Status.CONFIRMED:Status.CONFLICT;
  }
  // Acknowledge a transfer only after its journal entry has committed.
  static boolean commit(Path path,String id,Action action,String item,int quantity)throws IOException{
    return submit(path,()->{
      Warehouse copy=open(path);
      if(!copy.apply(id,action,item,quantity))return false;
      copy.save(path);
      return true;
    });
  }
  private static void check(boolean ok){if(!ok)throw new AssertionError();}
  private void rejected(String id,Action action,String item,int n){
    var before=snapshot();
    try{apply(id,action,item,n);throw new AssertionError();}catch(IllegalArgumentException expected){}
    check(snapshot()==before);
  }
  public static void main(String[] args)throws Exception{
    String iron="minecraft:iron_ore",gold="minecraft:gold_ore",unknown="example:ore";
    var ore=new Rule(Group.ORE,Use.TRADE);
    var w=new Warehouse(Map.of(STONE,new Rule(Group.BUILDING,Use.CONSTRUCTION),iron,ore,gold,ore,
        "minecraft:bread",new Rule(Group.FOOD,Use.CONSUMPTION),"stok:token",new Rule(Group.QUEST,Use.TRADE)),
        Map.of(Group.BUILDING,500,Group.ORE,100,Group.FOOD,20,Group.QUEST,1),120,10,Map.of(unknown,9));
    check(w.room(STONE)==370 && w.room(unknown)==0 && w.snapshot().available.isEmpty());
    w.rejected("bad",Action.RECEIVE,unknown,1);
    w.rejected("bad",Action.TAKE,unknown,1);
    w.rejected("bad",Action.RECEIVE,"#forge:ores",1);
    check(w.apply("return",Action.RETURN,unknown,4));
    check(!w.apply("return",Action.RETURN,unknown,4) && w.snapshot().quarantine.get(unknown)==5);
    w.rejected("return",Action.RETURN,unknown,5);
    w.rejected("bad",Action.RECEIVE,STONE,371);
    check(w.apply("stone",Action.RECEIVE,STONE,370));
    check(w.room(STONE)==0 && w.room(iron)==100 && w.room("minecraft:bread")==20 && w.room("stok:token")==1);
    try(var pool=java.util.concurrent.Executors.newFixedThreadPool(2)){
      var gate=new java.util.concurrent.CyclicBarrier(2);
      var results=new ArrayList<java.util.concurrent.Future<Boolean>>();
      for(String item:List.of(iron,gold))results.add(pool.submit(()->{
        gate.await();
        try{return w.apply(item,Action.RECEIVE,item,60);}catch(IllegalArgumentException e){return false;}
      }));
      check(results.getFirst().get()!=results.getLast().get());
    }
    check(w.room(iron)==40 && w.room(gold)==40);
    check(w.apply("take",Action.TAKE,STONE,20) && !w.apply("take",Action.TAKE,STONE,20));
    check(w.room(STONE)==20 && w.snapshot().available.get(STONE)==350);
    var saved=w.snapshot();
    var restored=restore(w.rules,w.limits,120,10,Map.of(unknown,9),saved);
    check(!restored.apply("take",Action.TAKE,STONE,20) && !restored.apply("return",Action.RETURN,unknown,4));
    check(restored.snapshot().equals(saved));
    try{
      restore(w.rules,w.limits,120,10,Map.of(unknown,9),new Snapshot(saved.available,Map.of(),saved.receipts));
      throw new AssertionError();
    }catch(IllegalArgumentException expected){}
    Path file=Files.createTempDirectory("warehouse").resolve("inventory");
    w.save(file);
    Warehouse first=open(file),stale=open(file);
    check(first.snapshot().equals(saved));
    check(!first.apply("return",Action.RETURN,unknown,4));
    check(!first.apply("take",Action.TAKE,STONE,20));
    first.apply("sale",Action.TAKE,STONE,50);first.save(file);
    byte[] committed=Files.readAllBytes(file);
    stale.apply("other",Action.TAKE,STONE,60);
    try{stale.save(file);throw new AssertionError();}catch(Stale expected){}
    int[] calls={0};
    try{retryConflict(()->{calls[0]++;throw new Stale();});throw new AssertionError();}
    catch(Stale expected){check(calls[0]==3);}
    try{retryConflict(()->{calls[0]++;throw new IOException("stale warehouse");});throw new AssertionError();}
    catch(IOException expected){check(calls[0]==4);}
    check(Arrays.equals(committed,Files.readAllBytes(file)));
    var current=open(file);
    check(current.snapshot().available.get(STONE)==300 && current.snapshot().quarantine.get(unknown)==5);
    check(!current.apply("sale",Action.TAKE,STONE,50));
    current.save(file);check(Arrays.equals(committed,Files.readAllBytes(file)));
    check(saved.available.get(STONE)==350 && !saved.receipts.containsKey("sale"));
    for(int i=0;i<1000;i++){
      current.apply("in"+i,Action.RECEIVE,STONE,1);
      current.apply("out"+i,Action.TAKE,STONE,1);
    }
    current.save(file);check(open(file).snapshot().equals(current.snapshot()));
    check(commit(file,"last",Action.RETURN,unknown,5));
    check(!commit(file,"last",Action.RETURN,unknown,5));
    check(open(file).snapshot().quarantine.isEmpty());
    try(var pool=java.util.concurrent.Executors.newFixedThreadPool(8)){
      var start=new java.util.concurrent.CyclicBarrier(8);
      for(int round=0;round<2;round++){
        var results=new ArrayList<java.util.concurrent.Future<Boolean>>();
        for(int i=0;i<8;i++){
          String id="burst"+i;
          Path target=i%2==0?file:file.getParent().resolve(".").resolve(file.getFileName());
          results.add(pool.submit(()->{
            start.await();
            return commit(target,id,Action.TAKE,STONE,1);
          }));
        }
        for(var result:results)check(result.get()==(round==0));
        check(open(file).snapshot().available.get(STONE)==292 && queues.isEmpty());
      }
    }
    try{commit(file,"burst0",Action.TAKE,STONE,2);throw new AssertionError();}
    catch(IllegalArgumentException expected){check(queues.isEmpty());}
    byte[] afterBurst=Files.readAllBytes(file);
    check(status(file,"burst0",Action.TAKE,STONE,1)==Status.CONFIRMED);
    check(status(file,"burst0",Action.TAKE,STONE,2)==Status.CONFLICT);
    check(status(file,"burst0",Action.RECEIVE,STONE,1)==Status.CONFLICT);
    check(status(file,"burst0",Action.TAKE,unknown,1)==Status.CONFLICT);
    check(status(file,"missing",Action.TAKE,STONE,1)==Status.ABSENT);
    check(Arrays.equals(afterBurst,Files.readAllBytes(file)));
    Path bad=file.resolveSibling("bad");
    committed[10]^=1;Files.write(bad,committed);
    try{open(bad);throw new AssertionError();}catch(IOException expected){}
    try{status(bad,"missing",Action.TAKE,STONE,1);throw new AssertionError();}catch(IOException expected){}
    System.out.println("PASS warehouse quotas, quarantine, replay, concurrent deliveries");
  }
}
