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
    System.out.println("PASS W01 W06 W07 W32 W41 W42 W43 W44");
  }
}
