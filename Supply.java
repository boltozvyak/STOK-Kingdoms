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
  Supply restart(Path path)throws IOException{
    Path tmp=Path.of(path+".tmp");
    try(var d=new DataOutputStream(Files.newOutputStream(tmp))){
      d.writeInt(1); d.writeUTF(phase.name());
      for(int n:new int[]{seller,buyer,cash,escrow,revenue,cargo,reserved})d.writeInt(n);
    }
    Files.move(tmp,path,ATOMIC_MOVE,REPLACE_EXISTING);
    var r=new Supply();
    try(var d=new DataInputStream(Files.newInputStream(path))){
      check(d.readInt()==1);r.phase=Phase.valueOf(d.readUTF());
      r.seller=d.readInt();r.buyer=d.readInt();r.cash=d.readInt();r.escrow=d.readInt();
      r.revenue=d.readInt();r.cargo=d.readInt();r.reserved=d.readInt();
    }
    r.invariant();return r;
  }
  static class Site {
    final int cap=320, floor=120, need=330;
    int stock, staged, returns, built, mined, sold;
    boolean cancelled;
    void audit(){
      check(stock>=0 && stock<=cap && staged>=0 && staged<=need && returns>=0);
      check(mined==stock+staged+returns+built*need+sold);
    }
    void receive(int n){
      check(n>=0);int accepted=Math.min(n,cap-stock);
      stock+=accepted; mined+=accepted; audit();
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
    Path file=Files.createTempFile("shipment",".save");
    for(int scenario=0;scenario<4;scenario++){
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
    System.out.println("PASS W01 W06 W07 W32");
  }
}
