package ru.stok.kingdoms.core;

import java.nio.file.*;
import java.io.*;
import java.util.*;
import static java.nio.file.StandardCopyOption.*;

public class Supply {
  enum Phase { OPEN, RESERVED, TRANSIT, DELIVERED, CANCELLED }
  int seller=500, protectedStock=250, building=100, buyer=0, cash=300, escrow, revenue, cargo, reserved;
  Phase phase=Phase.OPEN;
  int free(){return seller-protectedStock-building-reserved;}
  static void check(boolean ok){if(!ok)throw new IllegalStateException();}
  void invariant(){
    check(free()>=0 && seller+buyer+cargo==500 && cash+escrow+revenue==300);
    check(Math.min(Math.min(cash,escrow),Math.min(cargo,reserved))>=0);
  }
  synchronized void reserve(int qty,int price){
    check(phase==Phase.OPEN && qty>0 && qty<=free() && price>0);
    int total=Math.multiplyExact(qty,price); check(total<=cash);
    cash-=total; escrow=total; reserved=qty; phase=Phase.RESERVED; invariant();
  }
  synchronized void ship(){
    check(phase==Phase.RESERVED); cargo=reserved; seller-=reserved; reserved=0;
    phase=Phase.TRANSIT; invariant();
  }
  synchronized void finish(boolean present,int room){
    if(phase==Phase.DELIVERED || phase==Phase.CANCELLED)return;
    check(phase==Phase.TRANSIT || phase==Phase.RESERVED);
    if(present && phase==Phase.TRANSIT && room>=cargo){
      buyer+=cargo; revenue+=escrow; phase=Phase.DELIVERED;
    }else{
      seller+=cargo; cash+=escrow; phase=Phase.CANCELLED;
    }
    reserved=cargo=escrow=0; invariant();
  }
  private byte[] baseline;
  final Site site=new Site();

  synchronized void save(Path path)throws IOException{
    invariant();site.audit();
    var buffer=new ByteArrayOutputStream();
    try(var d=new DataOutputStream(buffer)){
      d.writeInt(3); d.writeUTF(phase.name());
      for(int n:new int[]{seller,buyer,cash,escrow,revenue,cargo,reserved,
          site.stock,site.staged,site.returns,site.built,site.mined,site.sold})d.writeInt(n);
      d.writeBoolean(site.cancelled);
      d.writeInt(checksum(buffer.toByteArray(),buffer.size()));
    }
    byte[] next=buffer.toByteArray();
    synchronized(Supply.class){
      try(var channel=java.nio.channels.FileChannel.open(Path.of(path+".lock"),
          StandardOpenOption.CREATE,StandardOpenOption.WRITE);var lock=channel.lock()){
        byte[] disk=Files.exists(path)?Files.readAllBytes(path):null;
        if(!Arrays.equals(disk,baseline) && !(baseline==null && disk!=null && disk.length==0))
          throw new IOException("stale shipment");
        Path tmp=Path.of(path+".tmp");
        Files.write(tmp,next);
        Files.move(tmp,path,ATOMIC_MOVE,REPLACE_EXISTING);
        baseline=next;
      }
    }
  }
  private static int checksum(byte[] data,int length){
    var crc=new java.util.zip.CRC32C();
    crc.update(data,0,length);
    return (int)crc.getValue();
  }
  static Supply open(Path path)throws IOException{
    var r=new Supply();
    r.baseline=Files.readAllBytes(path);
    try(var d=new DataInputStream(new ByteArrayInputStream(r.baseline))){
      int version=d.readInt();
      if(version<1 || version>3)throw new IOException("shipment version");
      try{r.phase=Phase.valueOf(d.readUTF());}
      catch(IllegalArgumentException e){throw new IOException("invalid shipment phase",e);}
      r.seller=d.readInt();r.buyer=d.readInt();r.cash=d.readInt();r.escrow=d.readInt();
      r.revenue=d.readInt();r.cargo=d.readInt();r.reserved=d.readInt();
      if(version>=2){
        Site t=r.site;
        t.stock=d.readInt();t.staged=d.readInt();t.returns=d.readInt();
        t.built=d.readInt();t.mined=d.readInt();t.sold=d.readInt();int flag=d.readUnsignedByte();
        if(flag>1)throw new IOException("invalid cancellation flag");
        t.cancelled=flag==1;
        if(version==3 && d.readInt()!=checksum(r.baseline,r.baseline.length-4))
          throw new IOException("shipment checksum");
      }
      if(d.read()!=-1)throw new IOException("unexpected shipment data");
    }
    try{r.invariant();r.site.audit();return r;}
    catch(IllegalStateException e){throw new IOException("invalid shipment state",e);}
  }
  Supply restart(Path path)throws IOException{
    save(path);return open(path);
  }
  static class Site {
    final int cap=320, floor=120, need=330;
    int stock, staged, returns, built, mined, sold;
    boolean cancelled;
    void audit(){
      check(stock>=0 && stock<=cap && staged>=0 && staged<=need && returns>=0);
      check(cancelled ? staged==0 : returns==0);
      check(returns<=need && built>=0 && sold>=0 && mined>=0);
      check(mined==(long)stock+staged+returns+(long)built*need+sold);
    }
    int receive(int n){
      check(n>=0);int accepted=Math.min(n,cap-stock);
      mined=Math.addExact(mined,accepted); stock+=accepted; audit(); return accepted;
    }
    void stage(){
      check(!cancelled);
      int n=Math.min(need-staged,Math.max(0,stock-floor));
      stock-=n; staged+=n; audit();
    }
    void build(){
      if(staged==need){built++;staged=0;} audit();
    }
    void cancel(){
      if(cancelled)return;
      cancelled=true;returns+=staged;staged=0;refund();
    }
    void refund(){
      int n=Math.min(returns,cap-stock);returns-=n;stock+=n;audit();
    }
    void sell(int limit){
      check(limit>=0);
      int n=Math.min(limit,Math.max(0,stock-floor));stock-=n;sold+=n;audit();
    }
  }
  // Multiple orders share a seller, buyer and receiving capacity. Balances are
  // derived from the orders, so no second copy of a reserve can drift on disk.
  static final class Book {
    record Order(int qty,int price,Phase phase){}
    record Balances(int stock,int free,int cargo,int received,int cash,int escrow,int revenue){}
    private final Map<String,Order> orders=new TreeMap<>();
    static final int CAPACITY=120;
    Balances balances(){
      long reserved=0,cargo=0,received=0,escrow=0,revenue=0;
      for(Order o:orders.values()){
        check(o.qty>0 && o.qty<=150 && o.price>0 && (long)o.qty*o.price<=300);
        long cost=(long)o.qty*o.price;
        switch(o.phase){
          case RESERVED -> {reserved+=o.qty;escrow+=cost;}
          case TRANSIT -> {cargo+=o.qty;escrow+=cost;}
          case DELIVERED -> {received+=o.qty;revenue+=cost;}
          case CANCELLED -> {}
          default -> throw new IllegalStateException();
        }
      }
      long stock=500-cargo-received, free=stock-250-100-reserved, cash=300-escrow-revenue;
      check(free>=0 && cash>=0 && received<=CAPACITY);
      return new Balances((int)stock,(int)free,(int)cargo,(int)received,(int)cash,(int)escrow,(int)revenue);
    }
    private static boolean valid(String id){return id!=null && id.matches("[A-Za-z0-9_-]{1,64}");}
    private static Book read(Path path)throws IOException{return read(path,false);}
    private static Book read(Path path,boolean required)throws IOException{
      var b=new Book();
      if(!required && Files.notExists(path)){
        if(!Files.notExists(workspace(path).resolve("committed")))throw new IOException("missing committed book");
        return b;
      }
      byte[] bytes=Files.readAllBytes(path);
      try(var in=new DataInputStream(new ByteArrayInputStream(bytes))){
        if(in.readInt()!=0x424f4f31)throw new IOException("order book version");
        int count=in.readInt();
        if(count<0 || count>bytes.length/12)throw new IOException("order count");
        for(int i=0;i<count;i++){
          String id=in.readUTF();
          Order o=new Order(in.readInt(),in.readInt(),Phase.valueOf(in.readUTF()));
          if(!valid(id) || b.orders.put(id,o)!=null)throw new IOException("order ID");
        }
        if(in.readInt()!=checksum(bytes,bytes.length-4) || in.read()!=-1)throw new IOException("order checksum");
        b.balances();return b;
      }catch(IllegalArgumentException|IllegalStateException e){throw new IOException("invalid order book",e);}
    }
    private static Path workspace(Path path){return Path.of(path+".book-work");}
    // Only the book holding its lock may dispose of an abandoned staging file.
    private static Path prepare(Path path)throws IOException{
      Path dir=workspace(path);
      if(Files.notExists(dir))Files.createDirectory(dir);
      if(!Files.isDirectory(dir,LinkOption.NOFOLLOW_LINKS))throw new IOException("invalid book directory");
      Path owner=dir.resolve("format");
      if(Files.notExists(owner)){
        try(var files=Files.list(dir)){
          if(files.findAny().isPresent())throw new IOException("unrecognized book directory");
        }
        Files.writeString(owner,"STOK-BOOK-1",StandardOpenOption.CREATE_NEW);
      }
      if(!Files.isRegularFile(owner,LinkOption.NOFOLLOW_LINKS) || !"STOK-BOOK-1".equals(Files.readString(owner)))
        throw new IOException("unknown book workspace");
      Path pending=dir.resolve("pending.tmp");
      if(Files.isRegularFile(pending,LinkOption.NOFOLLOW_LINKS))Files.delete(pending);
      return pending;
    }
    private static void markCommitted(Path path)throws IOException{
      Path marker=workspace(path).resolve("committed");
      if(Files.notExists(marker))Files.createFile(marker);
      if(!Files.isRegularFile(marker,LinkOption.NOFOLLOW_LINKS))throw new IOException("invalid book marker");
    }
    private void write(Path path,Path tmp)throws IOException{
      var bytes=new ByteArrayOutputStream();
      try(var out=new DataOutputStream(bytes)){
        out.writeInt(0x424f4f31);out.writeInt(orders.size());
        for(var entry:orders.entrySet()){
          out.writeUTF(entry.getKey());Order o=entry.getValue();
          out.writeInt(o.qty);out.writeInt(o.price);out.writeUTF(o.phase.name());
        }
        out.writeInt(checksum(bytes.toByteArray(),bytes.size()));
      }
      Files.createFile(tmp);
      try{
        try(var out=java.nio.channels.FileChannel.open(tmp,StandardOpenOption.WRITE)){
          var data=java.nio.ByteBuffer.wrap(bytes.toByteArray());
          while(data.hasRemaining())out.write(data);
          out.force(true);
        }
        Files.move(tmp,path,ATOMIC_MOVE,REPLACE_EXISTING);
      }finally{Files.deleteIfExists(tmp);}
    }
    static Balances inspect(Path file)throws IOException{return read(file).balances();}
    static Balances inspectExisting(Path file)throws IOException{
      return read(file,true).balances();
    }
    // The first committed snapshot is empty. No inventory can move until its marker exists.
    private static void initialize(Path path,Path tmp)throws IOException{
      if(Files.notExists(path))new Book().write(path,tmp);
      markCommitted(path);
    }
    static synchronized void create(Path file)throws IOException{
      Path path=file.toAbsolutePath().normalize();
      try(var channel=java.nio.channels.FileChannel.open(Path.of(path+".lock"),
          StandardOpenOption.CREATE,StandardOpenOption.WRITE);var lock=channel.lock()){
        if(!Files.notExists(path))throw new FileAlreadyExistsException(path.toString());
        read(path); // refuse recreation when a previously committed book is missing
        initialize(path,prepare(path));
      }
    }
    static Order reserve(Path file,String id,int qty,int price)throws IOException{
      return apply(file,id,Phase.RESERVED,qty,price,false);
    }
    static Order reserveExisting(Path file,String id,int qty,int price)throws IOException{
      return apply(file,id,Phase.RESERVED,qty,price,true);
    }
    static Optional<Order> lookup(Path file,String id)throws IOException{
      check(valid(id));
      return Optional.ofNullable(read(file,true).orders.get(id));
    }
    static Order ship(Path file,String id)throws IOException{return apply(file,id,Phase.TRANSIT,0,0,true);}
    static Order finish(Path file,String id,boolean present)throws IOException{
      return apply(file,id,present?Phase.DELIVERED:Phase.CANCELLED,0,0,true);
    }
    private static synchronized Order apply(Path file,String id,Phase action,int qty,int price,boolean required)throws IOException{
      check(valid(id));
      Path path=file.toAbsolutePath().normalize();
      try(var channel=java.nio.channels.FileChannel.open(Path.of(path+".lock"),
          StandardOpenOption.CREATE,StandardOpenOption.WRITE);var lock=channel.lock()){
        Book b=read(path,required);
        Path tmp=prepare(path);
        if(Files.exists(path))markCommitted(path);
        Order old=b.orders.get(id), next;
        if(action==Phase.RESERVED){
          if(old!=null){check(old.qty==qty && old.price==price);return old;}
          next=new Order(qty,price,Phase.RESERVED);
        }else{
          check(old!=null);
          if(old.phase==Phase.DELIVERED || old.phase==Phase.CANCELLED || old.phase==action)return old;
          if(action==Phase.DELIVERED){
            check(old.phase==Phase.TRANSIT);
            if(old.qty>CAPACITY-b.balances().received)action=Phase.CANCELLED;
          }
          next=new Order(old.qty,old.price,action);
        }
        b.orders.put(id,next);b.balances();
        if(!required)initialize(path,tmp);
        else if(!Files.isRegularFile(path))throw new IOException("missing registered book");
        b.write(path,tmp);
        return next;
      }
    }
  }
  static void testBook(Path dir)throws Exception{
    Path registered=dir.resolve("registered");
    Book.create(registered);Book.reserveExisting(registered,"one",120,2);
    check(Book.inspectExisting(registered).free()==30);
    Path saved=dir.resolve("saved-book"),savedWork=dir.resolve("saved-work");
    Files.move(registered,saved);Files.move(Book.workspace(registered),savedWork);
    try{Book.reserveExisting(registered,"one",120,2);throw new AssertionError();}catch(NoSuchFileException expected){}
    try{Book.ship(registered,"one");throw new AssertionError();}catch(NoSuchFileException expected){}
    try{Book.finish(registered,"one",true);throw new AssertionError();}catch(NoSuchFileException expected){}
    try{Book.lookup(registered,"one");throw new AssertionError();}catch(NoSuchFileException expected){}
    check(Files.notExists(registered) && Files.notExists(Book.workspace(registered)));
    Files.move(saved,registered);Files.move(savedWork,Book.workspace(registered));
    byte[] before=Files.readAllBytes(registered);
    check(Book.lookup(registered,"one").orElseThrow().phase()==Phase.RESERVED);
    check(Book.lookup(registered,"unknown").isEmpty());
    Book.reserveExisting(registered,"one",120,2);
    check(Arrays.equals(before,Files.readAllBytes(registered)) && Book.inspectExisting(registered).escrow()==240);
    Path fresh=dir.resolve("fresh");
    try{Book.inspectExisting(fresh);throw new AssertionError();}catch(IOException expected){}
    Book.create(fresh);check(Book.inspectExisting(fresh).free()==150);
    try{Book.create(fresh);throw new AssertionError();}catch(FileAlreadyExistsException expected){}
    Book.reserve(fresh,"one",120,2);
    check(Book.inspectExisting(fresh).escrow()==240);
    Files.move(fresh,dir.resolve("fresh.backup"));
    try{Book.create(fresh);throw new AssertionError();}catch(IOException expected){}
    check(Files.notExists(fresh));
    Path transit=dir.resolve("transit"),completed=dir.resolve("completed");
    for(Path p:List.of(transit,completed)){
      Book.reserve(p,"trip",120,2);Book.ship(p,"trip");
    }
    Book.finish(completed,"trip",true);
    Path pending=Book.workspace(transit).resolve("pending.tmp");
    Path other=Book.workspace(completed).resolve("pending.tmp");
    Files.copy(completed,pending);Files.writeString(other,"partial");
    Path unrelated=Files.writeString(pending.resolveSibling("other.tmp"),"keep");
    byte[] original=Files.readAllBytes(transit);
    check(Book.inspect(transit).cargo()==120 && Files.exists(pending));
    check(Book.ship(transit,"trip").phase()==Phase.TRANSIT);
    check(Arrays.equals(original,Files.readAllBytes(transit)) && Files.notExists(pending));
    check(Files.readString(other).equals("partial") && Files.readString(unrelated).equals("keep"));
    check(Book.finish(completed,"trip",false).phase()==Phase.DELIVERED && Files.notExists(other));
    Files.move(transit,dir.resolve("transit.backup"));
    try{Book.inspect(transit);throw new AssertionError();}catch(IOException expected){}
    try{Book.reserve(transit,"trip",120,2);throw new AssertionError();}catch(IOException expected){}
    check(Files.notExists(transit));
    Path file=dir.resolve("orders");
    Book.reserve(file,"a",80,2);Book.reserve(file,"b",70,2);
    check(Book.inspect(file).equals(new Book.Balances(500,0,0,0,0,300,0)));
    byte[] base=Files.readAllBytes(file);
    for(int[] pair:new int[][]{{1,1},{0,1},{-1,1},{1,Integer.MAX_VALUE}}){
      try{Book.reserve(file,"c",pair[0],pair[1]);throw new AssertionError();}
      catch(IllegalStateException expected){}
    }
    try{Book.reserve(file,"a",79,2);throw new AssertionError();}catch(IllegalStateException expected){}
    check(Arrays.equals(base,Files.readAllBytes(file)));
    Book.ship(file,"a");Book.ship(file,"b");
    check(Book.inspect(file).equals(new Book.Balances(350,0,150,0,0,300,0)));
    try(var pool=java.util.concurrent.Executors.newFixedThreadPool(2)){
      var a=pool.submit(()->Book.finish(file,"a",true));
      var b=pool.submit(()->Book.finish(file,"b",true));
      boolean first=a.get().phase()==Phase.DELIVERED;
      check(first!=(b.get().phase()==Phase.DELIVERED));
      int n=first?80:70;
      Book.finish(file,"a",false);Book.finish(file,"b",true);
      Book.reserve(file,"a",80,2);Book.ship(file,"b");
      check(Book.inspect(file).equals(new Book.Balances(500-n,150-n,0,n,300-2*n,0,2*n)));
      for(int i=0;i<20;i++){
        Path race=dir.resolve("race"+i);
        Book.create(race);
        var results=new ArrayList<java.util.concurrent.Future<Boolean>>();
        for(String id:List.of("x","y"))results.add(pool.submit(()->{
          try{Book.reserveExisting(race,id,120,2);return true;}catch(IllegalStateException e){return false;}
        }));
        boolean x=results.getFirst().get();check(x!=results.getLast().get());
        check(Book.inspect(race).free()==30);
        Book.finish(race,x?"x":"y",false);
        check(Book.inspect(race).equals(new Book.Balances(500,150,0,0,300,0,0)));
      }
    }
    Path funds=dir.resolve("funds");
    Book.reserve(funds,"a",50,6);
    try{Book.reserve(funds,"b",1,1);throw new AssertionError();}catch(IllegalStateException expected){}
    Book.ship(funds,"a");Book.finish(funds,"a",false);
    check(Book.inspect(funds).cash()==300 && Book.inspect(funds).free()==150);
    byte[] bad=Files.readAllBytes(file);bad[bad.length-1]^=1;
    Files.write(file,bad);
    try{Book.reserve(file,"extra",1,1);throw new AssertionError();}catch(IOException expected){}
    check(Arrays.equals(bad,Files.readAllBytes(file)));
  }
  public static void main(String[] args)throws Exception{
    Path dir=Files.createTempDirectory("shipment");
    var original=new Supply();
    original.site.receive(320);original.site.stage();
    Path clean=dir.resolve("clean"),copy=dir.resolve("copy");
    original.save(clean);
    byte[] bytes=Files.readAllBytes(clean);
    for(int bit=0;bit<bytes.length*8;bit++){
      byte[] bad=bytes.clone();
      bad[bit/8]^=1<<(bit%8);
      Files.write(copy,bad);
      try{open(copy);throw new AssertionError(bit);}catch(IOException expected){}
    }
    byte[] legacy=Arrays.copyOf(bytes,bytes.length-4);
    legacy[3]=2;Files.write(copy,legacy);
    check(open(copy).restart(copy).site.staged==200);
    legacy[legacy.length-1]^=1;Files.write(copy,legacy);
    try{open(copy);throw new AssertionError("W44");}catch(IOException expected){}
    check(open(clean).site.staged==200);
    for(int scenario=0;scenario<4;scenario++){
      Path file=dir.resolve("order"+scenario);
      var s=new Supply().restart(file);s.reserve(120,2);s=s.restart(file);
      check(s.free()==30 && s.escrow==240);
      if(scenario!=1){s.ship();s=s.restart(file);}
      s.finish(scenario!=2,scenario==3?119:120);
      s=s.restart(file);s.finish(false,0);s.finish(true,120);s.invariant();
      if(scenario==0)check(s.seller==380 && s.free()==30 && s.buyer==120 && s.revenue==240 && s.cash==60);
      else check(s.seller==500 && s.free()==150 && s.buyer==0 && s.revenue==0 && s.cash==300);
      check(s.escrow==0 && s.cargo==0 && s.reserved==0);
    }
    for(boolean cancel:List.of(false,true)){
      Site site=new Site();site.receive(320);site.stage();check(site.staged==200 && site.stock==120);
      site.receive(130);site.stage();check(site.staged==330);
      site.receive(200);
      if(cancel){
        site.cancel();site.cancel();check(site.returns==330 && site.stock==320);
        site.sell(200);site.refund();site.sell(130);site.refund();site.refund();
        check(site.stock==320 && site.returns==0 && site.sold==330);
      }else{site.build();site.build();check(site.built==1 && site.stock==320);}
    }
    Path order=dir.resolve("conflict");
    Supply x=new Supply();x.reserve(120,2);x.ship();
    Supply y=x.restart(order);y.finish(true,120);y.save(order);
    x.finish(false,0);
    try{x.save(order);throw new AssertionError("lost delivery");}
    catch(IOException expected){check("stale shipment".equals(expected.getMessage()));}
    Supply delivered=open(order);
    check(delivered.phase==Phase.DELIVERED && delivered.revenue==240 && delivered.buyer==120);
    for(int fill:List.of(319,320)){
      Site t=new Site();t.receive(fill);
      int sender=321-fill; sender-=t.receive(sender);
      check(sender==1 && t.stock==320 && sender+t.stock==321);
    }
    Supply project=new Supply();
    Path build=dir.resolve("site");
    project.site.receive(320);project.site.stage();project=project.restart(build);
    project.site.receive(200);project.site.stage();project.site.receive(130);
    project.site.cancel();project=project.restart(build);
    check(project.site.returns==330 && project.site.stock==320);
    project.site.cancel();project.site.sell(80);project.site.refund();project=project.restart(build);
    project.site.refund();
    check(project.site.stock==320 && project.site.returns==250 && project.site.sold==80);
    testBook(dir);
    System.out.println("PASS W01 W06 W07 W32 W41 W42 W43 W44 Book");
  }
}
