import java.util.*;

/** Single settlement. All externally visible stock views are immutable. */
public final class Warehouse {
  enum Group { FOOD, BUILDING, ORE, QUEST }
  enum Use { CONSUMPTION, CONSTRUCTION, TRADE }
  record Rule(Group group,Use use){
    Rule{Objects.requireNonNull(group);Objects.requireNonNull(use);}
  }
  enum Action { RECEIVE, TAKE, RETURN }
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
  private Snapshot state;
  private static void require(boolean ok){if(!ok)throw new IllegalArgumentException();}
  private static void itemId(String id){
    require(id!=null && id.matches("[a-z0-9_.-]+:[a-z0-9_./-]+"));
  }
  Warehouse(Map<String,Rule> allowed,Map<Group,Integer> quotas,int blocksPerShift,int ordered,
            Map<String,Integer> existing){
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
    state=new Snapshot(stock,held,Map.of());
  }
  static Warehouse restore(Map<String,Rule> allowed,Map<Group,Integer> quotas,int blocksPerShift,
                           int ordered,Map<String,Integer> initial,Snapshot saved){
    var result=new Warehouse(allowed,quotas,blocksPerShift,ordered,initial);
    saved.receipts.forEach((id,t)->result.apply(id,t.action,t.item,t.quantity));
    require(result.snapshot().equals(saved));
    return result;
  }
  synchronized Snapshot snapshot(){return state;}
  synchronized int room(String item){
    Rule rule=rules.get(item);
    if(rule==null)return 0;
    long left=limits.get(rule.group);
    for(var e:state.available.entrySet())
      if(rules.get(e.getKey()).group==rule.group)left-=e.getValue();
    if(STONE.equals(item))left=Math.min(left,(long)stoneLimit-state.available.getOrDefault(item,0));
    return (int)Math.max(0,left);
  }
  // A replay acknowledges the previous transfer but authorizes no new movement.
  synchronized boolean apply(String id,Action action,String item,int quantity){
    require(id!=null && !id.isBlank() && action!=null && item!=null && quantity>0);
    Transfer requested=new Transfer(action,item,quantity);
    Transfer prior=state.receipts.get(id);
    if(prior!=null){require(prior.equals(requested));return false;}
    boolean held=action==Action.RETURN;
    if(!held)require(rules.containsKey(item));
    var balances=new HashMap<>(held?state.quarantine:state.available);
    int before=balances.getOrDefault(item,0);
    if(action==Action.RECEIVE){
      require(quantity<=room(item));
      balances.put(item,Math.addExact(before,quantity));
    }else{
      require(quantity<=before);
      if(quantity==before)balances.remove(item);else balances.put(item,before-quantity);
    }
    var receipts=new LinkedHashMap<>(state.receipts);receipts.put(id,requested);
    state=new Snapshot(held?state.available:balances,held?balances:state.quarantine,receipts);
    return true;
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
    System.out.println("PASS warehouse quotas, quarantine, replay, concurrent deliveries");
  }
}
