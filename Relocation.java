import java.util.*;

/** Settlement housing and recovery points. Only committed events belong in the world log. */
public final class Relocation {
  record Move(String request,String trip,String npc,String from,String to){
    Move{
      for(String id:List.of(request,trip,npc,from,to))if(id.isBlank())throw new IllegalArgumentException();
      if(from.equals(to))throw new IllegalArgumentException();
    }
  }
  enum Action { BOOK, RESERVE, PLACE, CANCEL, EXIT, ARRIVE }
  record Event(Action action,Move move,String location,long revision){}
  record Point(String owner,long revision,boolean placed){}
  private final Map<String,String> homes;
  private final Set<String> slots;
  private final Map<String,Point> points=new HashMap<>();
  private final Map<String,Move> active=new HashMap<>();
  private final Set<String> requests=new HashSet<>();
  private final Map<String,Move> bookings=new HashMap<>();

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
    Move m=e.move;
    Point p=points.get(e.location);
    if(e.action==Action.EXIT){
      // A cancelled traveller still occupies the point until the matching exit.
      if(p==null || !p.placed || !m.trip.equals(p.owner) || p.revision!=e.revision
          || !m.equals(bookings.get(m.trip)))return false;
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
      case CANCEL -> {
        active.remove(m.request);
        points.replaceAll((id,q)->m.trip.equals(q.owner)&&!q.placed?new Point(null,q.revision+1,false):q);
      }
      case RESERVE -> {
        if(p==null || p.owner!=null || p.revision!=e.revision || holds(m.trip))return false;
        points.put(e.location,new Point(m.trip,p.revision+1,false));
      }
      case PLACE -> {
        if(p==null || p.placed || p.revision!=e.revision || !m.trip.equals(p.owner))return false;
        points.put(e.location,new Point(m.trip,p.revision,true));
      }
      case ARRIVE -> {
        if(!m.to.equals(e.location) || holds(m.trip) || homes.containsValue(m.to))return false;
        homes.put(m.npc,m.to);active.remove(m.request);
      }
      default -> throw new AssertionError();
    }
    return true;
  }
  private static void check(boolean ok){if(!ok)throw new AssertionError();}
  public static void main(String[] args){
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
        new Event(Action.CANCEL,a,"",0),new Event(Action.BOOK,b,"",0));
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
    Event exit=new Event(Action.EXIT,a,"E1",1);
    check(state.apply(exit) && state.apply(new Event(Action.RESERVE,b,"E1",2)));
    check(!state.apply(exit) && !state.apply(new Event(Action.CANCEL,a,"",0)));
    Event place=new Event(Action.PLACE,b,"E1",3);
    check(state.apply(place) && !state.apply(place));
    Event arrival=new Event(Action.ARRIVE,b,target,0);
    check(!state.apply(arrival) && state.apply(new Event(Action.EXIT,b,"E1",3)));
    check(!state.apply(new Event(Action.ARRIVE,new Move(b.request,a.trip,b.npc,b.from,target),target,0)));
    check(!state.apply(new Event(Action.ARRIVE,b,"E1",0)));
    check(state.apply(arrival) && !state.apply(arrival));
    initial.put(b.npc,target);
    check(state.homes().equals(initial) && new HashSet<>(state.homes().values()).size()==63);
    check(state.point("E2").equals(new Point(third.trip,1,true)));
    System.out.println("PASS relocation cancellation, point handoff and one arrival");
  }
}
