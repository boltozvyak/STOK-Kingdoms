package ru.stok.kingdoms.core;

import java.util.*;
import java.io.*;
import java.nio.file.*;
import java.util.zip.CRC32;

/** Settlement housing and recovery points. Only committed events belong in the world log. */
public final class Relocation {
  record Move(String request,String trip,String npc,String from,String to){
    Move{
      for(String id:List.of(request,trip,npc,from,to))if(id.isBlank())throw new IllegalArgumentException();
      if(from.equals(to))throw new IllegalArgumentException();
    }
  }
  enum Action { BOOK, RESERVE, PLACE, CANCEL, EXIT, ARRIVE, EAST_EXIT, WAIT_EAST }
  record Cell(int x,int y,int z){}
  record Event(Action action,Move move,String location,long revision,Cell confirmed,String nextTrip){
    Event(Action action,Move move,String location,long revision){this(action,move,location,revision,null,"");}
    Event{
      Objects.requireNonNull(nextTrip);
      if(action==Action.EAST_EXIT)Objects.requireNonNull(confirmed);
      else if(confirmed!=null || !nextTrip.isEmpty())throw new IllegalArgumentException();
    }
  }
  record Point(String owner,long revision,boolean placed){}
  private final Map<String,String> homes;
  private final Set<String> slots;
  private final Map<String,Point> points=new HashMap<>();
  private final Map<String,Move> active=new HashMap<>();
  private final Set<String> requests=new HashSet<>();
  private final Map<String,Move> bookings=new HashMap<>();
  private String eastWaiter;

  Relocation(Map<String,String> residents,Set<String> slots,Set<String> locations){
    this.slots=Set.copyOf(slots);
    homes=new HashMap<>(Map.copyOf(residents));
    if(!slots.containsAll(homes.values()) || new HashSet<>(homes.values()).size()!=homes.size()
        || !Collections.disjoint(slots,locations))throw new IllegalArgumentException();
    for(String location:Set.copyOf(locations))points.put(location,new Point(null,0,false));
  }
  synchronized Map<String,String> homes(){return Map.copyOf(homes);}
  synchronized Point point(String id){return points.get(id);}
  private boolean holds(String trip){return points.values().stream().anyMatch(p->trip.equals(p.owner));}

  synchronized boolean apply(Event e){
    return apply(e,false);
  }
  private boolean apply(Event e,boolean replay){
    Move m=e.move;
    Point p=points.get(e.location);
    if(e.action==Action.EXIT || e.action==Action.EAST_EXIT){
      // A cancelled traveller still occupies the point until the matching exit.
      if(p==null || !p.placed || !m.trip.equals(p.owner) || p.revision!=e.revision
          || !m.equals(bookings.get(m.trip)))return false;
      if(e.action==Action.EAST_EXIT){
        if(!"E1".equals(e.location) || !new Cell(630,80,180).equals(e.confirmed))return false;
        if(!Objects.equals(eastWaiter,e.nextTrip.isEmpty()?null:e.nextTrip))return false;
        if(!e.nextTrip.isEmpty()){
          Move next=bookings.get(e.nextTrip);
          if(next==null || !next.equals(active.get(next.request)) || holds(next.trip)
              || !next.from.equals(homes.get(next.npc)))return false;
          points.put(e.location,new Point(next.trip,p.revision+1,false));
          eastWaiter=null;
          return true;
        }
      }else if("E1".equals(e.location) && (!replay || eastWaiter!=null)){
        // Only legacy journals may contain an unconfirmed exit from E1.
        return false;
      }
      points.put(e.location,new Point(null,p.revision+1,false));
      return true;
    }
    if(!m.from.equals(homes.get(m.npc)))return false;
    if(e.action==Action.BOOK){
      if(requests.contains(m.request) || bookings.containsKey(m.trip) || !slots.contains(m.to)
          || homes.containsValue(m.to) || active.values().stream().anyMatch(a->a.npc.equals(m.npc)||a.to.equals(m.to))
          || points.values().stream().anyMatch(q->q.owner!=null&&bookings.get(q.owner).npc.equals(m.npc)))return false;
      requests.add(m.request);
      bookings.put(m.trip,m);active.put(m.request,m);
      return true;
    }
    if(!m.equals(active.get(m.request)))return false;
    switch(e.action){
      case WAIT_EAST -> {
        if(!"E1".equals(e.location) || p==null || !p.placed || p.revision!=e.revision
            || eastWaiter!=null || holds(m.trip))return false;
        eastWaiter=m.trip;
      }
      case CANCEL -> {
        if(m.trip.equals(eastWaiter))eastWaiter=null;
        active.remove(m.request);
        points.replaceAll((id,q)->m.trip.equals(q.owner)&&!q.placed?new Point(null,q.revision+1,false):q);
      }
      case RESERVE -> {
        if(p==null || p.owner!=null || p.revision!=e.revision || holds(m.trip) || m.trip.equals(eastWaiter))return false;
        points.put(e.location,new Point(m.trip,p.revision+1,false));
      }
      case PLACE -> {
        if(p==null || p.placed || p.revision!=e.revision || !m.trip.equals(p.owner))return false;
        points.put(e.location,new Point(m.trip,p.revision,true));
      }
      case ARRIVE -> {
        if(!m.to.equals(e.location) || holds(m.trip) || m.trip.equals(eastWaiter) || homes.containsValue(m.to))return false;
        homes.put(m.npc,m.to);active.remove(m.request);
      }
      default -> throw new AssertionError();
    }
    return true;
  }
  private static void check(boolean ok){if(!ok)throw new AssertionError();}
  // Persist the initial map and accepted events together. Replay rebuilds all indexes.
  private static final int FORMAT=0x524c4f31;
  private static void write(Path path,byte[] body)throws IOException{
    CRC32 crc=new CRC32();crc.update(body);
    Path tmp=Files.createTempFile(path.toAbsolutePath().getParent(),"relocation-",".tmp");
    try{
      try(var out=new DataOutputStream(Files.newOutputStream(tmp,StandardOpenOption.WRITE,StandardOpenOption.SYNC))){
        out.write(body);out.writeInt((int)crc.getValue());
      }
      Files.move(tmp,path,StandardCopyOption.ATOMIC_MOVE,StandardCopyOption.REPLACE_EXISTING);
    }finally{Files.deleteIfExists(tmp);}
  }
  private interface Operation {boolean run()throws IOException;}
  private static synchronized boolean locked(Path path,Operation operation)throws IOException{
    try(var ch=java.nio.channels.FileChannel.open(Path.of(path+".lock"),StandardOpenOption.CREATE,
        StandardOpenOption.WRITE);var lock=ch.lock()){
      return operation.run();
    }
  }
  static void create(Path path,Map<String,String> residents,Set<String> slots,Set<String> locations)throws IOException{
    var start=new Relocation(residents,slots,locations);
    var bytes=new ByteArrayOutputStream();
    try(var out=new DataOutputStream(bytes)){
      out.writeInt(FORMAT);
      out.writeInt(start.homes.size());
      for(var row:new TreeMap<>(start.homes).entrySet()){
        out.writeUTF(row.getKey());out.writeUTF(row.getValue());
      }
      for(var ids:List.of(start.slots,start.points.keySet())){
        out.writeInt(ids.size());
        for(String id:new TreeSet<>(ids))out.writeUTF(id);
      }
    }
    locked(path,()->{
      if(!Files.notExists(path))throw new FileAlreadyExistsException(path.toString());
      write(path,bytes.toByteArray());return true;
    });
  }
  private static int count(DataInputStream in)throws IOException{
    int n=in.readInt();
    if(n<0 || n>in.available()/2)throw new IOException("invalid count");
    return n;
  }
  private static Set<String> ids(DataInputStream in)throws IOException{
    Set<String> result=new HashSet<>();
    for(int i=count(in);i>0;i--)if(!result.add(in.readUTF()))throw new IOException("duplicate location");
    return result;
  }
  private static Relocation decode(byte[] data)throws IOException{
    if(data.length<8)throw new IOException("short relocation log");
    CRC32 crc=new CRC32();crc.update(data,0,data.length-4);
    if((int)crc.getValue()!=java.nio.ByteBuffer.wrap(data).getInt(data.length-4))throw new IOException("relocation checksum");
    try(var in=new DataInputStream(new ByteArrayInputStream(data,0,data.length-4))){
      if(in.readInt()!=FORMAT)throw new IOException("relocation format");
      var start=new HashMap<String,String>();
      for(int i=count(in);i>0;i--)if(start.put(in.readUTF(),in.readUTF())!=null)throw new IOException("duplicate NPC");
      var state=new Relocation(start,ids(in),ids(in));
      while(in.available()>0){
        Action action=Action.valueOf(in.readUTF());
        Move move=new Move(in.readUTF(),in.readUTF(),in.readUTF(),in.readUTF(),in.readUTF());
        String location=in.readUTF();long revision=in.readLong();
        Event event=action==Action.EAST_EXIT
            ?new Event(action,move,location,revision,new Cell(in.readInt(),in.readInt(),in.readInt()),in.readUTF())
            :new Event(action,move,location,revision);
        if(!state.apply(event,true))throw new IOException("invalid relocation sequence");
      }
      return state;
    }catch(IllegalArgumentException e){throw new IOException("invalid relocation record",e);}
  }
  static Relocation open(Path path)throws IOException{return decode(Files.readAllBytes(path));}
  static boolean commit(Path path,Event event)throws IOException{
    return locked(path,()->{
      byte[] data=Files.readAllBytes(path);
      if(!decode(data).apply(event))return false;
      var bytes=new ByteArrayOutputStream();
      bytes.write(data,0,data.length-4);
      try(var out=new DataOutputStream(bytes)){
        Move m=event.move;
        for(String field:List.of(event.action.name(),m.request,m.trip,m.npc,m.from,m.to,event.location))out.writeUTF(field);
        out.writeLong(event.revision);
        if(event.action==Action.EAST_EXIT){
          out.writeInt(event.confirmed.x);out.writeInt(event.confirmed.y);out.writeInt(event.confirmed.z);
          out.writeUTF(event.nextTrip);
        }
      }
      write(path,bytes.toByteArray());return true;
    });
  }
  public static void main(String[] args)throws Exception{
    String target="house_a_02/0";
    Move a=new Move("M29","T29","B.npc.29","house_b_08/1",target);
    Move b=new Move("M28","T28","B.npc.28","house_b_08/0",target);
    Move third=new Move("M3","T3","third","src","dst");
    var initial=new HashMap<>(Map.of(a.npc,a.from,b.npc,b.from,third.npc,third.from));
    for(int i=0;i<60;i++)initial.put("npc"+i,"slot"+i);
    var slots=new HashSet<>(initial.values());slots.add(target);slots.add(third.to);
    var prefix=List.of(new Event(Action.BOOK,third,"",0),new Event(Action.RESERVE,third,"E2",0),
        new Event(Action.PLACE,third,"E2",1),new Event(Action.BOOK,a,"",0),
        new Event(Action.RESERVE,a,"E1",0),new Event(Action.PLACE,a,"E1",1),
        new Event(Action.CANCEL,a,"",0),new Event(Action.BOOK,b,"",0),new Event(Action.WAIT_EAST,b,"E1",1));
    var west=new Relocation(initial,slots,Set.of("W1"));
    check(west.apply(new Event(Action.BOOK,a,"",0)));
    check(west.apply(new Event(Action.RESERVE,a,"W1",0)));
    check(west.apply(new Event(Action.CANCEL,a,"",0)));
    check(west.apply(new Event(Action.BOOK,b,"",0)));
    check(west.apply(new Event(Action.RESERVE,b,"W1",2)));
    check(!west.apply(new Event(Action.PLACE,a,"W1",1)));
    check(west.point("W1").equals(new Point(b.trip,3,false)));
    var state=new Relocation(initial,slots,Set.of("E1","E2"));
    for(Event e:prefix)check(state.apply(e));
    check(!state.apply(new Event(Action.RESERVE,b,"E1",1)));
    check(!state.apply(new Event(Action.ARRIVE,a,target,0)));
    Event exit=new Event(Action.EAST_EXIT,a,"E1",1,new Cell(630,80,180),b.trip);
    check(state.apply(exit) && state.point("E1").equals(new Point(b.trip,2,false)));
    check(!state.apply(exit) && !state.apply(new Event(Action.CANCEL,a,"",0)));
    Event place=new Event(Action.PLACE,b,"E1",2);
    check(state.apply(place) && !state.apply(place));
    Event arrival=new Event(Action.ARRIVE,b,target,0);
    Path file=Files.createTempDirectory("relocation-test").resolve("moves");
    create(file,initial,slots,Set.of("E1","E2"));
    for(Event e:prefix)check(commit(file,e));
    check(open(file).point("E1").equals(new Point(a.trip,1,true)));
    byte[] before=Files.readAllBytes(file);
    check(!commit(file,new Event(Action.RESERVE,b,"E1",1)));
    check(!commit(file,new Event(Action.ARRIVE,a,target,0)));
    check(!commit(file,new Event(Action.EXIT,a,"E1",1)));
    check(!commit(file,arrival));
    check(!commit(file,new Event(Action.EAST_EXIT,a,"E1",1,exit.confirmed,"")));
    Path cancelled=Files.copy(file,file.resolveSibling("cancel-waiter"));
    check(commit(cancelled,new Event(Action.CANCEL,b,"",0)) && !commit(cancelled,exit));
    check(commit(cancelled,new Event(Action.EAST_EXIT,a,"E1",1,exit.confirmed,"")));
    check(open(cancelled).point("E1").equals(new Point(null,2,false)));
    for(int z=184;z>=181;z--)
      check(!commit(file,new Event(Action.EAST_EXIT,a,"E1",1,new Cell(630,80,z),b.trip)));
    check(!commit(file,new Event(Action.EAST_EXIT,a,"E1",1,exit.confirmed,third.trip)));
    check(!commit(file,new Event(Action.EAST_EXIT,a,"E1",0,exit.confirmed,b.trip)));
    check(Arrays.equals(before,Files.readAllBytes(file)));
    check(commit(file,exit) && !commit(file,exit));
    check(open(file).point("E1").equals(new Point(b.trip,2,false)));
    check(commit(file,place) && !commit(file,exit) && !commit(file,arrival));
    byte[] occupied=Files.readAllBytes(file);
    Event unchecked=new Event(Action.EXIT,b,"E1",2);
    check(!commit(file,unchecked));
    for(int z=184;z>=181;z--)
      check(!commit(file,new Event(Action.EAST_EXIT,b,"E1",2,new Cell(630,80,z),"")));
    check(Arrays.equals(occupied,Files.readAllBytes(file)));
    Event confirmedExit=new Event(Action.EAST_EXIT,b,"E1",2,exit.confirmed,"");
    check(commit(file,confirmedExit) && !commit(file,confirmedExit));
    check(open(file).point("E1").equals(new Point(null,3,false)));
    check(open(file).apply(new Event(Action.EXIT,third,"E2",1)));
    try(var pool=java.util.concurrent.Executors.newFixedThreadPool(2)){
      var first=pool.submit(()->commit(file,arrival));
      var second=pool.submit(()->commit(file,arrival));
      check(first.get()!=second.get());
    }
    byte[] complete=Files.readAllBytes(file);
    check(!commit(file,arrival) && Arrays.equals(complete,Files.readAllBytes(file)));
    Path bad=file.resolveSibling("bad");
    Files.write(bad,Arrays.copyOf(complete,complete.length-1));
    try{commit(bad,arrival);throw new AssertionError();}catch(IOException expected){}
    check(!state.apply(arrival) && !state.apply(unchecked) && state.apply(confirmedExit));
    check(!state.apply(new Event(Action.ARRIVE,new Move(b.request,a.trip,b.npc,b.from,target),target,0)));
    check(!state.apply(new Event(Action.ARRIVE,b,"E1",0)));
    check(state.apply(arrival) && !state.apply(arrival));
    initial.put(b.npc,target);
    check(open(file).homes().equals(initial) && open(file).point("E2").equals(new Point(third.trip,1,true)));
    check(state.homes().equals(initial) && new HashSet<>(state.homes().values()).size()==63);
    check(state.point("E2").equals(new Point(third.trip,1,true)));
    System.out.println("PASS relocation cancellation, point handoff and one arrival");
  }
}
