package ru.stok.kingdoms.core;

import java.io.*;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.zip.CRC32;
import static java.nio.file.StandardCopyOption.*;

public class Mill {
  static final Path script=Path.of("data/mill.txt");
  static final Properties rules=new Properties();
  static Properties messages(Path source)throws IOException{
    Properties text=new Properties();
    try(var reader=new StringReader(CoreData.text(source))){text.load(reader);}
    var arity=Map.of("opening",3,"terms",2,"evidence",2,"forged",0,"legal",0,"choice",3,"receipt",4);
    for(String key:arity.keySet()){
      if(text.getProperty(key,"").isBlank())throw new IOException(source+" missing "+key);
      try{
        var format=new java.text.MessageFormat(text.getProperty(key),Locale.ROOT);
        int count=arity.get(key);
        if(format.getFormatsByArgumentIndex().length!=count)throw new IOException("argument count "+key);
        String[] markers=new String[count];
        for(int i=0;i<count;i++)markers[i]="__arg_"+i+"__";
        String sample=format.format(markers);
        for(String marker:markers)if(!sample.contains(marker))throw new IOException("missing argument "+key);
      }
      catch(IllegalArgumentException ex){throw new IOException(source+" invalid "+key,ex);}
    }
    return text;
  }
  static String message(Properties text,String key,Object... args){
    return new java.text.MessageFormat(text.getProperty(key),Locale.ROOT)
        .format(Arrays.stream(args).map(String::valueOf).toArray());
  }
  static int rule(String key){return Integer.parseInt(rules.getProperty(key));}
  record Edge(String from,String condition,String text,String label,int cost,String effect,String to,String reward,String log){}
  static List<Edge> read(Path file) throws IOException {
    return parse(file,CoreData.text(file));
  }
  record Chain(String id,String scope){
    boolean visible(String country){return scope.equals("local") || scope.equals("country:"+country);}
  }
  static Chain header(Path file,String source)throws IOException{
    var parts=source.lines().findFirst().orElse("").split("[|]",-1);
    if(parts.length!=3 || !parts[0].equals("1") || !parts[1].matches("[a-z][a-z0-9_]{0,47}")
        || !parts[2].matches("local|country:[A-Z][A-Z0-9_]*"))throw new IOException(file+" header");
    return new Chain(parts[1],parts[2]);
  }
  static List<Edge> parse(Path file,String source)throws IOException{
    var lines=new ArrayList<>(source.lines().toList());
    Chain definition=header(file,source);lines.removeFirst();
    var edges=new ArrayList<Edge>();
    var ids=new HashSet<String>();
    for(String line:lines){
      String[] a=line.split("[|]",-1);
      try{
        if(a.length!=9 || !ids.add(a[0]+":"+a[5]) || !Set.of("always","evidence").contains(a[1])
          || !Set.of("inspect","publish","hide","peace","battle","retreat").contains(a[5])
          || !(a[6].equals("end")?definition.id:"-").equals(a[7])
          || Integer.parseInt(a[4])<0 || a[0].equals("end")) throw new IllegalArgumentException();
        boolean resolution=Set.of("peace","battle","retreat").contains(a[5]);
        if(resolution!=a[6].equals("end") || resolution!=a[0].equals("talk"))
          throw new IllegalArgumentException("invalid resolution edge");
        edges.add(new Edge(a[0],a[1],a[2],a[3],Integer.parseInt(a[4]),a[5],a[6],a[7],a[8]));
      }catch(RuntimeException ex){throw new IOException(file+" node "+a[0],ex);}
    }
    record State(String node,boolean evidence){}
    var outgoing=new HashMap<String,List<Edge>>();
    for(var e:edges) outgoing.computeIfAbsent(e.from,k->new ArrayList<>()).add(e);
    var previous=new HashMap<State,List<State>>();
    var reachable=new LinkedHashSet<State>();
    var pending=new ArrayDeque<State>();
    var start=new State("start",false);
    reachable.add(start);
    pending.add(start);
    while(!pending.isEmpty()){
      State here=pending.remove();
      for(var e:outgoing.getOrDefault(here.node,List.of())){
        if(!enabled(e,here.evidence)) continue;
        var next=new State(e.to,here.evidence || e.effect.equals("inspect"));
        previous.computeIfAbsent(next,k->new ArrayList<>()).add(here);
        if(reachable.add(next)) pending.add(next);
      }
    }
    // A route out of a node with evidence cannot rescue the same node without it.
    var viable=new HashSet<State>();
    for(var state:reachable) if(state.node.equals("end")){
      viable.add(state);
      pending.add(state);
    }
    while(!pending.isEmpty()){
      for(var parent:previous.getOrDefault(pending.remove(),List.of()))
        if(viable.add(parent)) pending.add(parent);
    }
    for(var state:reachable) if(!viable.contains(state))
      throw new IOException(file+" node "+state.node+" evidence="+state.evidence+" cannot reach end");
    for(var e:edges){
      if(!reachable.contains(new State(e.from,true)) && !reachable.contains(new State(e.from,false)))
        throw new IOException(file+" node "+e.from+" unreachable");
      if(!e.to.equals("end") && !outgoing.containsKey(e.to))
        throw new IOException(file+" node "+e.from+" -> "+e.to);
    }
    return edges;
  }
  static boolean enabled(Edge edge,boolean evidence){
    return edge.condition.equals("always") || evidence;
  }
  Properties s=new Properties();
  final Path path;
  List<Edge> edges;
  Chain chain;
  private static boolean participant(String id){
    return "p1".equals(id) || "p2".equals(id);
  }
  private boolean audience(String country){
    return country!=null && chain.visible(country) &&
        (country.equals(get("p1.side")) || country.equals(get("p2.side")));
  }
  synchronized Optional<String> journal(String country){
    return audience(country)?Optional.of(get("log")):Optional.empty();
  }
  // Internal lookup. An adapter must supply the authenticated viewer to the overload below.
  synchronized Optional<String> achievement(String country,String player){
    if(!participant(player) || !audience(country)
        || !country.equals(get(player+".side")))return Optional.empty();
    return Optional.ofNullable(get("reward."+chain.id+"."+player)).map(id->chain.id);
  }
  synchronized Optional<String> achievement(String country,String viewer,String target){
    if(!participant(viewer) || !viewer.equals(target))return Optional.empty();
    return achievement(country,target);
  }
  // Only the public outcome label, never evidence, wallet data or private history.
  synchronized Optional<String> rumor(String viewer){
    if(!participant(viewer) || !audience(get(viewer+".side")) || !"end".equals(get("node")))
      return Optional.empty();
    return edges.stream().filter(e->"end".equals(e.to) && e.effect.equals(get("decision")))
        .map(Edge::log).findFirst();
  }
  void loadChain(Path source)throws IOException{
    chain=header(source,get("scenario"));
    if(!chain.visible(get("p1.side")) || (get("p2.side")!=null && !chain.visible(get("p2.side"))))
      throw new IOException("participant outside scenario scope");
    edges=parse(source,get("scenario"));
  }
  Mill(Path path,Properties state){this.path=path;this.s=state;}
  int cfg(String k){return num("cfg."+k);}
  Mill(Path path,long seed) throws IOException {
    this(path,seed,script);
  }
  Mill(Path path,long seed,Path source)throws IOException{
    this(path,new Properties());
    put("scenario",CoreData.text(source));
    for(String k: rules.stringPropertyNames()) put("cfg."+k,rules.getProperty(k));
    var r=new Random(seed);
    put("truth",r.nextInt(2)); put("modifier",r.nextInt(21)-10);
    put("node","start"); put("version",7);put("instance",UUID.randomUUID()); put("rev",0); put("log","");
    put("payer","p1"); put("historic","B"); put("owner","B");
    int x=0;
    for(String c:rules.getProperty("countries").split(",")){
      put(c+".x",x); x+=1200;
      for(int i=0;i<32;i++) put(c+".npc."+i,c+"/house"+i/4+"/family"+i/4+"/farmer/alive");
    }
    for(String p:List.of("p1","p2")){
      put(p,cfg("cash")); if(p.equals("p1"))put(p+".side","A"); put(p+".respect",6); put(p+".work",0); put(p+".influence",0);
    }
    put("p1.role","subject"); put("p2.role","mercenary");
    loadChain(source);
  }
  void put(String k,Object v){s.setProperty(k,v.toString());}
  String get(String k){return s.getProperty(k);}
  int num(String k){return Integer.parseInt(get(k));}
  static void require(boolean ok){if(!ok)throw new IllegalArgumentException();}
  synchronized void sign(String side){
    require("start".equals(get("node")) && get("p2.side")==null && Set.of("A","B").contains(side) && chain.visible(side));
    put("p2.side",side);
  }
  synchronized void contribute(String player,String task){
    require(Set.of("p1","p2").contains(player) && get(player+".side")!=null &&
      Set.of("aid","supply","talk").contains(task) && !"end".equals(get("node")));
    String key=player+".task."+task;
    if(get(key)==null){
      put(player+".work",Math.addExact(num(player+".work"),1));
      put(key,true);
    }
  }
  void prepare(){
    sign("A");
    for(String p:List.of("p1","p2")){
      contribute(p,"aid"); contribute(p,"supply");
    }
  }
  static String payer(String a,String b){
    return "peace".equals(b) && !"peace".equals(a)?"p2":"p1";
  }
  // A trusted scenario supplies documented losses, never a price from a vote.
  synchronized void assessLoss(String proof,int grain,int repair){
    require("talk".equals(get("node")) && "publish".equals(get("disclosure")) &&
        get("evidence")!=null && proof!=null && !proof.isBlank() &&
        grain>=0 && repair>=0 && (long)grain+repair<=Integer.MAX_VALUE);
    if(get("loss.proof")!=null){
      require(proof.equals(get("loss.proof")) && grain==num("loss.grain") && repair==num("loss.repair"));
      return;
    }
    require(get("p1.vote")==null && get("p2.vote")==null);
    put("loss.proof",proof);put("loss.grain",grain);put("loss.repair",repair);
    put("loss.evidence",get("evidence"));
  }
  synchronized void acceptLoss(String side,String proof,int total){
    require("talk".equals(get("node")) && Set.of("A","B").contains(side) &&
        proof!=null && proof.equals(get("loss.proof")) && total==lossTotal());
    put("loss.accept."+side,true);
  }
  int lossTotal(){return Math.addExact(num("loss.grain"),num("loss.repair"));}
  synchronized void withdraw(String p){
    require(Set.of("p1","p2").contains(p) && "talk".equals(get("node")) && get(p+".vote")!=null);
    s.remove(p+".vote");put(p+".held",0);put("payer",payer(get("p1.vote"),get("p2.vote")));
  }
  synchronized void vote(String p,String side,String choice){
    require("talk".equals(get("node")) && "A".equals(side) && side.equals(get(p+".side")) &&
      num(p+".respect")>=cfg("respect") && num(p+".work")>=cfg("work") &&
      get(p+".vote")==null && num(p)>=cfg("deposit") && cfg("deposit")>=0 &&
      edges.stream().anyMatch(e->e.from.equals("talk")&&e.effect.equals(choice)&&enabled(e,get("evidence")!=null)));
    String a=p.equals("p1")?choice:get("p1.vote");
    String b=p.equals("p2")?choice:get("p2.vote");
    String who=payer(a,b);
    if(a!=null && (b!=null || "B".equals(get("p2.side")))){
      String winner=b==null||a.equals(b)?a:"peace";
      int price=edges.stream().filter(e->e.from.equals("talk")&&e.effect.equals(winner)&&enabled(e,get("evidence")!=null))
        .findFirst().orElseThrow(IllegalArgumentException::new).cost;
      if(winner.equals("peace") && get("loss.proof")!=null)price=0;
      require((long)price+(winner.equals(who.equals("p1")?a:b)?cfg("deposit"):0)<=num(who));
    }
    put(p+".vote",choice);put("payer",who);put(p+".held",cfg("deposit"));
  }
  synchronized void act(String id,String p,String effect,int rev){
    resolve(id,p,effect,rev,false);
  }
  synchronized void resolve(String id,String p,String effect,int rev,boolean defer){
    require(!defer || effect.equals("peace"));
    require(Set.of("p1","p2").contains(p) && get(p+".side")!=null && !id.isBlank());
    String signature=p+"/"+effect+"/"+rev+(defer?"/defer":"");
    if(get("op."+id)!=null){require(signature.equals(get("op."+id)));return;}
    require(rev==num("rev") && rev<Integer.MAX_VALUE);
    if(effect.equals("claim")){
      require((get("peace.event")==null || (num("peace.due")==0 && num("cartsReturned")==3)) && "end".equals(get("node")) && get(p+".paid")==null && cfg("reward")>=0);
      require(get(p+".side")!=null && num(p+".work")>=cfg("work"));
      String rewardKey=rewardKey(p);
      require(get(rewardKey)==null);
      boolean subject="subject".equals(get(p+".role"));
      int award=claimAmount(p);
      int cash=Math.addExact(num(p),award);
      int delta=subject?1:0;
      int respect=Math.addExact(num(p+".respect"),delta);
      int influence=Math.addExact(num(p+".influence"),delta);
      put(p+".respectBefore",num(p+".respect"));put(p+".influenceBefore",num(p+".influence"));
      put(p+".respect",respect);put(p+".influence",influence);
      put(p+".claimBefore",num(p));put(p+".claimAmount",award);
      put(p,cash); put(p+".paid",true);put(p+".claimInstance",get("instance"));put(rewardKey,id);put("claimOrder."+rev,id);
    }else{
      var e=edges.stream().filter(t->t.from.equals(get("node")) && t.effect.equals(effect))
        .findFirst().orElseThrow(IllegalArgumentException::new);
      require(enabled(e,get("evidence")!=null));
      String payer=e.to.equals("end")?get("payer"):p;
      int cost=e.cost;
      if(e.to.equals("end")){
        require("A".equals(get(p+".side")));
        String a=get("p1.vote"),b=get("p2.vote");
        require(payer(a,b).equals(payer));
        if("A".equals(get("p2.side"))) require(a!=null && b!=null && effect.equals(a.equals(b)?a:"peace"));
        else require(a!=null && effect.equals(a));
        boolean assessed=effect.equals("peace") && get("loss.proof")!=null;
        if(assessed){
          require("true".equals(get("loss.accept.A")) && "true".equals(get("loss.accept.B")));
          cost=lossTotal();
        }
        for(String voter:List.of("p1","p2")){
          long due=voter.equals(payer) && !(assessed && defer)?cost:0L;
          if(effect.equals(get(voter+".vote"))) due+=num(voter+".held");
          require(num(voter)>=due);
        }
        for(String voter:List.of("p1","p2")){
          if(effect.equals(get(voter+".vote"))) put(voter,num(voter)-num(voter+".held"));
          put(voter+".held",0);
        }
        if(effect.equals("battle")) put("owner","A");
        put("resolution",effect);
        if(effect.equals("peace")){
          put("peace.opening",num(payer));put("peace.income",0);
          put("peace.event",id);put("peace.payer",payer);
          put("peace.total",cost);put("peace.due",defer?cost:0);
          put("peace.received",defer?0:cost);
          put("cartsReturned",defer?0:3);
          if(defer)cost=0;
        }
      }else require(num(p)>=cost);
      put(payer,num(payer)-cost);
      if(effect.equals("publish")||effect.equals("hide"))put("disclosure",effect);
      if(effect.equals("inspect")) put("evidence",get("truth"));
      put("node",e.to); put("log",get("log")+" / "+e.log); put("decision",effect);
    }
    put("op."+id,signature); put("rev",rev+1);
  }
  // Trusted receipt from outside this demo. Only cover the outstanding shortfall.
  synchronized void creditShortfall(String event,String receipt,String player,int amount){
    require(event!=null && event.equals(get("peace.event")) && receipt!=null && !receipt.isBlank()
        && get("peace.payer").equals(player) && amount>0);
    String key="op."+receipt, signature="income/"+player+"/"+amount;
    if(get(key)!=null){require(signature.equals(get(key)));return;}
    int cash=num(player),rev=num("rev");
    require(cash>=0 && (long)cash+amount<=num("peace.due") && rev<Integer.MAX_VALUE);
    require(get("receipt."+receipt)==null);
    int income=Math.addExact(num("peace.income"),amount);
    put("peace.income",income);put("receipt."+receipt,amount);
    put(player,cash+amount);put(key,signature);put("rev",rev+1);
  }
  synchronized void settle(String event,String id,String player,int amount,boolean carts){
    require(event.equals(get("peace.event")) && player.equals(get("peace.payer")) && !id.isBlank());
    String signature="settle/"+player+"/"+amount+"/"+carts;
    if(get("op."+id)!=null){require(signature.equals(get("op."+id)));return;}
    int due=num("peace.due"),rev=num("rev");
    require(rev<Integer.MAX_VALUE && (carts ? amount==0 && num("cartsReturned")==0 :
        amount>0 && amount<=due && amount<=num(player)));
    int received=Math.addExact(num("peace.received"),amount);
    if(carts)put("cartsReturned",3);
    put(player,num(player)-amount);put("peace.due",due-amount);put("peace.received",received);
    put("op."+id,signature);put("rev",rev+1);
  }
  record ClaimKey(String scenario,UUID instance,String stage,String player){}
  record Receipt(ClaimKey key,int amount){}
  enum Channel { NPC, BOOK }
  private ClaimKey claimKey(String player){
    require(participant(player) && "end".equals(get("node")));
    return new ClaimKey(chain.id,UUID.fromString(get("instance")),"end",player);
  }
  // Publish the identity only after the snapshot containing it is durable.
  static synchronized ClaimKey register(Path file,String player)throws IOException{
    Mill w=open(file);
    ClaimKey key=w.claimKey(player);
    if(w.needsRegistration)w.save();
    else if(key.instance.version()==3)w.save(true);
    return key;
  }
  static synchronized Receipt claim(Path file,ClaimKey expected,Channel channel)throws IOException{
    require(expected!=null && channel!=null);
    Mill w=open(file);
    String p=expected.player;
    require(!w.needsRegistration && expected.equals(w.claimKey(p)));
    if(w.get(p+".paid")==null){
      w.act("claim:"+expected.instance+":"+expected.stage+":"+p,p,"claim",w.num("rev"));
      w.save();
    }
    return new Receipt(expected,w.num(p+".claimAmount"));
  }
  // Read model of payouts already credited in quest snapshots. Never pay twice
  // by adding this total to a character balance.
  static final class RewardHistory {
    private static final int MAGIC=0x52574831;
    private final Map<ClaimKey,Integer> entries=new LinkedHashMap<>();
    int size(){return entries.size();}
    long earned(String player){
      require(participant(player));
      return entries.entrySet().stream().filter(e->e.getKey().player.equals(player))
          .mapToLong(Map.Entry::getValue).sum();
    }
    private boolean add(Receipt receipt)throws IOException{
      ClaimKey key=receipt.key;
      if(!key.scenario.matches("[a-z][a-z0-9_]{0,47}") || !"end".equals(key.stage)
          || !participant(key.player) || receipt.amount<0)throw new IOException("invalid reward");
      Integer old=entries.putIfAbsent(key,receipt.amount);
      if(old!=null && old!=receipt.amount)throw new IOException("conflicting reward");
      return old==null;
    }
    static RewardHistory read(Path path)throws IOException{
      byte[] bytes=Files.readAllBytes(path);
      if(bytes.length<12)throw new IOException("short reward history");
      var crc=new CRC32();crc.update(bytes,0,bytes.length-4);
      if(java.nio.ByteBuffer.wrap(bytes).getInt(bytes.length-4)!=(int)crc.getValue())
        throw new IOException("reward checksum");
      var history=new RewardHistory();
      try(var in=new DataInputStream(new ByteArrayInputStream(bytes,0,bytes.length-4))){
        if(in.readInt()!=MAGIC)throw new IOException("reward version");
        int count=in.readInt();
        if(count<0 || count>in.available()/26)throw new IOException("reward count");
        for(int i=0;i<count;i++){
          var key=new ClaimKey(in.readUTF(),new UUID(in.readLong(),in.readLong()),in.readUTF(),in.readUTF());
          if(!history.add(new Receipt(key,in.readInt())))throw new IOException("duplicate receipt");
        }
        if(in.read()!=-1)throw new IOException("extra reward data");
      }
      return history;
    }
    private void write(Path path)throws IOException{
      var bytes=new ByteArrayOutputStream();
      try(var out=new DataOutputStream(bytes)){
        out.writeInt(MAGIC);out.writeInt(entries.size());
        for(var entry:entries.entrySet()){
          ClaimKey k=entry.getKey();out.writeUTF(k.scenario);
          out.writeLong(k.instance.getMostSignificantBits());out.writeLong(k.instance.getLeastSignificantBits());
          out.writeUTF(k.stage);out.writeUTF(k.player);out.writeInt(entry.getValue());
        }
        var crc=new CRC32();crc.update(bytes.toByteArray());out.writeInt((int)crc.getValue());
      }
      Path tmp=Files.createTempFile(path.toAbsolutePath().getParent(),"rewards-",".tmp");
      try{
        try(var out=java.nio.channels.FileChannel.open(tmp,StandardOpenOption.WRITE)){
          var buf=java.nio.ByteBuffer.wrap(bytes.toByteArray());
          while(buf.hasRemaining())out.write(buf);
          out.force(true);
        }
        Files.move(tmp,path,ATOMIC_MOVE,REPLACE_EXISTING);
      }finally{Files.deleteIfExists(tmp);}
    }
    static synchronized void create(Path history)throws IOException{
      try(var ch=java.nio.channels.FileChannel.open(Path.of(history+".lock"),StandardOpenOption.CREATE,
          StandardOpenOption.WRITE);var lock=ch.lock()){
        if(!Files.notExists(history))throw new FileAlreadyExistsException(history.toString());
        new RewardHistory().write(history);
      }
    }
    // Recover a missed notification by reading the persisted award, without invoking claim.
    static synchronized boolean collect(Path history,Path quest,ClaimKey key)throws IOException{
      Mill game=open(quest);
      require(key!=null && !game.needsRegistration && key.equals(game.claimKey(key.player))
          && "true".equals(game.get(key.player+".paid")));
      return append(history,List.of(new Receipt(key,game.num(key.player+".claimAmount"))),Set.of())==1;
    }
    // Only caller-registered live snapshots participate. Never scan backup files.
    static synchronized int reconcile(Path history,Map<UUID,Path> registered)throws IOException{
      var receipts=new ArrayList<Receipt>();
      var sources=Map.copyOf(registered);
      for(var entry:sources.entrySet()){
        Mill game=open(entry.getValue());
        if(game.needsRegistration || !entry.getKey().toString().equals(game.get("instance")))
          throw new IOException("unregistered quest instance");
        for(String player:List.of("p1","p2")){
          if("true".equals(game.get(player+".paid")))
            receipts.add(new Receipt(game.claimKey(player),game.num(player+".claimAmount")));
        }
      }
      return append(history,receipts,sources.keySet());
    }
    private static int append(Path history,List<Receipt> receipts,Set<UUID> checked)throws IOException{
      try(var ch=java.nio.channels.FileChannel.open(Path.of(history+".lock"),StandardOpenOption.CREATE,
          StandardOpenOption.WRITE);var lock=ch.lock()){
        var h=read(history);
        var confirmed=new HashSet<ClaimKey>();
        for(Receipt receipt:receipts)confirmed.add(receipt.key);
        for(ClaimKey existing:h.entries.keySet())
          if(checked.contains(existing.instance) && !confirmed.contains(existing))
            throw new IOException("quest snapshot missing recorded payout");
        int added=0;
        for(Receipt receipt:receipts)if(h.add(receipt))added++;
        if(added!=0)h.write(history);
        return added;
      }
    }
  }
  private boolean needsRegistration;
  private Path slotFile()throws IOException{
    Path real=path.toRealPath();
    return real.resolveSibling(real.getFileName()+".legacy-id");
  }
  private static String slotRecord(Path file,UUID id){
    String name=file.getFileName().toString();
    if(File.separatorChar==92)name=name.toLowerCase(Locale.ROOT);
    var crc=new CRC32();
    crc.update((name+"\0"+id).getBytes(java.nio.charset.StandardCharsets.UTF_8));
    return id+" "+crc.getValue();
  }
  private UUID legacySlot()throws IOException{
    Path file=slotFile();
    if(Files.notExists(file)){
      // Preserve the original v7 mapping on the first upgrade in place.
      String slot=path.toRealPath().toString();
      if(File.separatorChar==92)slot=slot.toLowerCase(Locale.ROOT);
      return UUID.nameUUIDFromBytes(("STOK/legacy-slot/v1/"+slot)
          .getBytes(java.nio.charset.StandardCharsets.UTF_8));
    }
    String record=Files.readString(file);
    try{
      UUID id=UUID.fromString(record.split(" ",2)[0]);
      if(id.version()!=3 || !record.equals(slotRecord(file,id)))throw new IOException("invalid legacy mapping");
      return id;
    }catch(IllegalArgumentException e){throw new IOException("invalid legacy mapping",e);}
  }
  private void persistSlot()throws IOException{
    UUID id=UUID.fromString(get("instance"));
    if(id.version()!=3)return;
    Path file=slotFile();
    if(!Files.notExists(file)){
      if(!legacySlot().equals(id))throw new IOException("legacy slot conflict");
      return;
    }
    Path tmp=Files.createTempFile(file.getParent(),"slot-",".tmp");
    try{
      Files.writeString(tmp,slotRecord(file,id),StandardOpenOption.WRITE,StandardOpenOption.SYNC);
      Files.move(tmp,file,ATOMIC_MOVE);
    }finally{Files.deleteIfExists(tmp);}
  }
  private void validateIdentity(boolean migrate)throws IOException{
    boolean old=migrate && !"7".equals(get("version"));
    if(old){
      if(get("instance")!=null)throw new IOException("mixed instance format");
      put("instance",legacySlot());
      needsRegistration=true;
    }
    try{
      String id=s.getProperty("instance","");
      if(!UUID.fromString(id).toString().equals(id))throw new IOException("instance");
    }catch(IllegalArgumentException ex){throw new IOException("instance",ex);}
    for(String p:List.of("p1","p2")){
      String field=p+".claimInstance";
      if(old && get(field)!=null)throw new IOException("mixed claim identity");
      if(old && get(p+".paid")!=null)put(field,get("instance"));
      if(!Objects.equals(get(field),get(p+".paid")==null?null:get("instance")))
        throw new IOException("claim instance");
    }
  }
  String rewardKey(String player){
    Edge terminal=edges.stream().filter(e->"end".equals(e.to) && e.effect.equals(get("decision")))
        .findFirst().orElseThrow(IllegalArgumentException::new);
    return "reward."+terminal.reward+"."+player;
  }
  static int revision(String raw)throws IOException{
    try{
      int value=Integer.parseInt(raw);
      if(value<0 || !Integer.toString(value).equals(raw))throw new IOException("noncanonical revision");
      return value;
    }catch(NumberFormatException e){throw new IOException("invalid revision",e);}
  }
  private int claimAmount(String p){
    int fee="subject".equals(get(p+".role"))?0:cfg("fee");
    require(fee>=0 && cfg("reward")>=0);
    boolean lost=("A".equals(get(p+".side"))?"retreat":"battle").equals(get("decision"));
    return Math.addExact(fee,lost?0:cfg("reward"));
  }
  private void validateAward(String p,boolean paid,boolean migrate)throws IOException{
    String before=p+".claimBefore",amount=p+".claimAmount";
    boolean old=migrate && Set.of("2","3","4").contains(get("version"));
    if((old || !paid) && (get(before)!=null || get(amount)!=null))throw new IOException("unexpected award");
    boolean oldStats=migrate && Set.of("2","3","4","5").contains(get("version"));
    if((oldStats || !paid) && (get(p+".respectBefore")!=null || get(p+".influenceBefore")!=null))
      throw new IOException("unexpected claim stats");
    if(!paid)return;
    try{
      if(oldStats){
        // Earlier demo versions initialized both roles at 6/0; only claim changed them.
        put(p+".respectBefore",6);put(p+".influenceBefore",0);
      }
      int delta="subject".equals(get(p+".role"))?1:0;
      for(String stat:List.of("respect","influence")){
        String key=p+"."+stat;
        if((long)num(key+"Before")+delta!=num(key))throw new IOException("claim "+key);
      }
      int expected=claimAmount(p),balance=num(p);
      if(balance<expected)throw new IOException("negative opening balance");
      if(old){put(before,balance-expected);put(amount,expected);}
      if(num(before)<0 || num(amount)!=expected || (long)num(before)+expected!=balance)
        throw new IOException("award balance "+p);
    }catch(ArithmeticException|IllegalArgumentException ex){throw new IOException("invalid award "+p,ex);}
  }
  void validateClaims(boolean migrate)throws IOException{
    for(String key:s.stringPropertyNames())
      if(key.startsWith("reward.") && !key.equals("reward."+chain.id+".p1") &&
          !key.equals("reward."+chain.id+".p2"))throw new IOException("foreign reward");
    int current=revision(get("rev"));
    Set<Integer> claims=new HashSet<>();
    boolean legacy=migrate && Set.of("2","3").contains(get("version"));
    long indexed=s.stringPropertyNames().stream().filter(k->k.startsWith("claimOrder.")).count();
    if(legacy && indexed!=0)throw new IOException("mixed claim format");
    for(String p:List.of("p1","p2")){
      String payment=null;
      for(String key:s.stringPropertyNames()){
        if(!key.startsWith("op.") || !get(key).startsWith(p+"/claim/"))continue;
        if(payment!=null || key.substring(3).isBlank())throw new IOException("duplicate claim");
        int command=revision(get(key).substring((p+"/claim/").length()));
        if(command>=current || !claims.add(command))throw new IOException("claim revision");
        payment=key.substring(3);
        String slot="claimOrder."+command;
        if(legacy)put(slot,payment);
        else if(!payment.equals(get(slot)))throw new IOException("claim order");
      }
      String receiptKey="reward."+chain.id+"."+p;
      String receipt=get(receiptKey);
      if(payment!=null && receipt==null && legacy){
        receipt=payment;put(receiptKey,payment);
      }
      if(!Objects.equals(receipt,payment) || (payment==null)!=(get(p+".paid")==null)
          || (payment!=null && (!"end".equals(get("node")) || !"true".equals(get(p+".paid")))))
        throw new IOException("claim mismatch");
      validateAward(p,payment!=null,migrate);
    }
    if(!legacy && indexed!=claims.size())throw new IOException("orphan claim order");
    // In mill v1 no further actions are legal after claims except the other claim.
    for(int rev:claims)if(rev<current-claims.size())throw new IOException("claim sequence");
  }
  byte[] baseline;
  private void reconcileIncome(boolean migrate) throws IOException {
    String payer=get("peace.payer");
    boolean legacy=migrate && get("peace.opening")==null && get("peace.income")==null;
    long sum=0;
    for(String key:s.stringPropertyNames()){
      if(!key.startsWith("op.") || !get(key).startsWith("income/"))continue;
      String[] entry=get(key).split("/",-1);
      if(entry.length!=3 || !entry[1].equals(payer) || key.substring(3).isBlank())
        throw new IOException("income payer");
      int amount=Integer.parseInt(entry[2]);
      if(amount<=0)throw new IOException("income amount");
      sum+=amount;
      if(legacy)put("receipt."+key.substring(3),amount);
    }
    for(String key:s.stringPropertyNames()){
      if(key.startsWith("receipt.") && !("income/"+payer+"/"+get(key)).equals(get("op."+key.substring(8))))
        throw new IOException("missing income operation");
      if(key.startsWith("op.") && get(key).startsWith("income/") &&
          !get(key).equals("income/"+payer+"/"+get("receipt."+key.substring(3))))
        throw new IOException("missing receipt");
    }
    long award=get(payer+".paid")==null?0L:(long)cfg("reward")+
        ("subject".equals(get(payer+".role"))?0:cfg("fee"));
    long opening=(long)num(payer)+num("peace.received")-sum-award;
    if(sum>num("peace.total") || opening<0 || opening>Integer.MAX_VALUE || num(payer)<0)
      throw new IOException("income range");
    if(legacy){put("peace.opening",opening);put("peace.income",sum);}
    if(num("peace.income")!=sum || opening!=num("peace.opening"))
      throw new IOException("income balance");
  }
  private void validatePeace() throws IOException {validatePeace(false);}
  private void validatePeace(boolean migrate) throws IOException {
    boolean old="2".equals(get("version"));
    if(!"7".equals(get("version")) && !(migrate && Set.of("2","3","4","5","6").contains(get("version"))))throw new IOException("version");
    boolean opening=get("peace.opening")!=null, income=get("peace.income")!=null;
    boolean receipts=s.stringPropertyNames().stream().anyMatch(k->k.startsWith("receipt."));
    boolean legacy=old && !opening && !income && !receipts;
    if(get("peace.event")!=null){
      if(!legacy && !(opening && income))throw new IOException("mixed income format");
    }else if(receipts || s.stringPropertyNames().stream().anyMatch(k->
        k.startsWith("op.") && get(k).startsWith("income/")))throw new IOException("orphan income");
    if(get("loss.proof")==null && s.stringPropertyNames().stream().anyMatch(k->k.startsWith("loss.")))
      throw new IOException("missing proof");
    if(get("loss.proof")!=null){
      try{
        if(get("loss.proof").isBlank() || !"publish".equals(get("disclosure")) ||
            get("evidence")==null || !get("evidence").equals(get("loss.evidence")) ||
            num("loss.grain")<0 || num("loss.repair")<0 || lossTotal()<0 ||
            ("peace".equals(get("resolution")) && (!"true".equals(get("loss.accept.A")) ||
            !"true".equals(get("loss.accept.B")) || num("peace.total")!=lossTotal())))
          throw new IOException("invalid loss assessment");
      }catch(NumberFormatException | ArithmeticException ex){throw new IOException("loss amount",ex);}
    }
    if(get("peace.event")==null){
      if(s.stringPropertyNames().stream().anyMatch(k->k.startsWith("peace.")))
        throw new IOException("missing peace event");
      return;
    }
    try{
      int due=num("peace.due"),received=num("peace.received"),carts=num("cartsReturned");
      if(!"peace".equals(get("resolution")) || !"end".equals(get("node")) ||
          !get("payer").equals(get("peace.payer")) || get("op."+get("peace.event"))==null ||
          due<0 || received<0 || (long)due+received!=num("peace.total") ||
          (carts!=0 && carts!=3) || ((due>0 || carts==0) &&
          (get("p1.paid")!=null || get("p2.paid")!=null)))
        throw new IOException("invalid peace balance");
      reconcileIncome(legacy);
      String decision=get("op."+get("peace.event"));
      if(!decision.matches("p[12]/peace/[0-9]+(/defer)?"))throw new IOException("peace decision");
      boolean deferred=decision.endsWith("/defer");
      long credited=deferred?0:num("peace.total");
      int returned=deferred?0:3;
      for(String key:s.stringPropertyNames()){
        if(!key.startsWith("op.") || !get(key).startsWith("settle/"))continue;
        String[] op=get(key).split("/",-1);
        if(op.length!=4 || !op[1].equals(get("peace.payer")))throw new IOException("settlement payer");
        int value=Integer.parseInt(op[2]);
        if("true".equals(op[3]) && value==0)returned+=3;
        else if("false".equals(op[3]) && value>0)credited+=value;
        else throw new IOException("settlement entry");
      }
      if(credited!=received || returned!=carts)throw new IOException("settlement ledger");
    }catch(NumberFormatException e){throw new IOException("invalid peace amount",e);}
  }
  synchronized void save() throws IOException {
    save(false);
  }
  private synchronized void save(boolean mappingOnly) throws IOException {
    if(chain==null)loadChain(script);
    if(!chain.equals(header(script,get("scenario"))) || !chain.visible(get("p1.side"))
        || (get("p2.side")!=null && !chain.visible(get("p2.side"))))throw new IOException("chain mismatch");
    validateIdentity(false);
    validateClaims(false);
    validatePeace();
    synchronized(Mill.class){
      try(var channel=java.nio.channels.FileChannel.open(Path.of(path+".lock"),
          StandardOpenOption.CREATE,StandardOpenOption.WRITE);var lock=channel.lock()){
        byte[] disk=Files.exists(path)?Files.readAllBytes(path):null;
        if(!Arrays.equals(disk,baseline)) throw new IOException("stale snapshot");
        persistSlot();
        if(mappingOnly)return;
        writeLocked();
        baseline=Files.readAllBytes(path);
      }
    }
  }
  private void writeLocked() throws IOException {
    var buf=new ByteArrayOutputStream(); s.store(buf,null);
    byte[] bytes=buf.toByteArray(); var crc=new CRC32(); crc.update(bytes);
    Path tmp=Path.of(path+".tmp");
    try(var out=new DataOutputStream(Files.newOutputStream(tmp))){
      out.writeLong(crc.getValue()); out.write(bytes);
    }
    if(Files.exists(path)) Files.copy(path,Path.of(path+".bak"),REPLACE_EXISTING);
    Files.move(tmp,path,ATOMIC_MOVE,REPLACE_EXISTING);
  }
  static Mill open(Path path) throws IOException {
    var w=new Mill(path,new Properties());
    try(var in=new DataInputStream(new ByteArrayInputStream(w.baseline=Files.readAllBytes(path)))){
      long expected=in.readLong(); byte[] bytes=in.readAllBytes();
      var crc=new CRC32(); crc.update(bytes);
      if(expected!=crc.getValue()) throw new IOException("CRC");
      w.s.load(new ByteArrayInputStream(bytes));
      if(!Set.of("2","3","4","5","6","7").contains(w.s.getProperty("version",""))) throw new IOException("version");
      if(w.get("scenario")==null)throw new IOException("legacy snapshot requires migration");
      w.loadChain(script);
      String expectedPayer=payer(w.get("p1.vote"),w.get("p2.vote"));
      if(w.get("payer")==null)w.put("payer",expectedPayer);
      if(!expectedPayer.equals(w.get("payer")))throw new IOException("payer");
    }
    w.validateIdentity(true);
    w.validateClaims(true);
    w.validatePeace(true);
    w.put("version",7);
    return w;
  }
  static void testInstances(Path dir)throws Exception{
    Path one=dir.resolve("one"),two=dir.resolve("two");
    for(Path path:List.of(one,two)){
      var game=new Mill(path,7,Path.of("data/crossing.txt"));game.prepare();
      game.act("inspect","p1","inspect",0);
      for(String player:List.of("p1","p2"))game.vote(player,"A","peace");
      game.act("resolve","p1","peace",1);game.save();
    }
    ClaimKey a=register(one,"p1"),b=register(two,"p1");
    require(!a.instance.equals(b.instance) && a.scenario.equals(b.scenario) &&
        a.stage.equals(b.stage) && a.player.equals(b.player));
    Map<ClaimKey,Integer> receipts=new HashMap<>();
    Path history=dir.resolve("rewards");
    RewardHistory.create(history);
    try{RewardHistory.collect(history,one,a);throw new AssertionError();}catch(IllegalArgumentException expected){}
    Path beforeClaim=Files.copy(one,dir.resolve("unpaid-copy"));
    Receipt first=claim(one,a,Channel.NPC);
    receipts.putIfAbsent(first.key,first.amount);
    byte[] untouched=Files.readAllBytes(two);
    try{claim(two,a,Channel.BOOK);throw new AssertionError();}catch(IllegalArgumentException expected){}
    require(Arrays.equals(untouched,Files.readAllBytes(two)) && open(two).get("p1.paid")==null);
    require(register(one,"p1").equals(a) && claim(one,a,Channel.BOOK).equals(first));
    try(var pool=Executors.newFixedThreadPool(2)){
      var npc=pool.submit(()->claim(two,b,Channel.NPC));
      var book=pool.submit(()->claim(two,b,Channel.BOOK));
      require(npc.get().equals(book.get()));
      for(Receipt r:List.of(npc.get(),book.get(),claim(one,a,Channel.BOOK)))
        receipts.putIfAbsent(r.key,r.amount);
    }
    require(RewardHistory.collect(history,two,b));
    try{RewardHistory.collect(history,two,a);throw new AssertionError();}catch(IllegalArgumentException expected){}
    require(RewardHistory.read(history).earned("p1")==25);
    try(var pool=Executors.newFixedThreadPool(2)){
      var x=pool.submit(()->RewardHistory.collect(history,one,a));
      var y=pool.submit(()->RewardHistory.collect(history,one,a));
      require(x.get()!=y.get());
    }
    byte[] stable=Files.readAllBytes(history);
    require(!RewardHistory.collect(history,two,b) && Arrays.equals(stable,Files.readAllBytes(history)));
    var recoveredHistory=RewardHistory.read(history);
    require(recoveredHistory.size()==2 && recoveredHistory.earned("p1")==50 && recoveredHistory.earned("p2")==0);
    try{recoveredHistory.add(new Receipt(a,24));throw new AssertionError();}catch(IOException expected){}
    stable[9]^=1;
    Path damagedHistory=dir.resolve("damaged-history");Files.write(damagedHistory,stable);
    try{RewardHistory.collect(damagedHistory,one,a);throw new AssertionError();}catch(IOException expected){}
    require(Arrays.equals(stable,Files.readAllBytes(damagedHistory)));
    require(receipts.size()==2 && receipts.values().stream().mapToInt(Integer::intValue).sum()==50);
    for(Path path:List.of(one,two)){
      var w=open(path);
      require(w.num("p1")==115 && w.num("rev")==3 && w.num("p1.respect")==7);
      w.put("instance",UUID.randomUUID());
      try{w.save();throw new AssertionError();}catch(IOException expected){}
    }
    Path rebuilt=dir.resolve("rebuilt");
    RewardHistory.create(rebuilt);
    var registry=Map.of(a.instance,one,b.instance,two);
    ClaimKey secondPlayer=register(two,"p2");
    claim(two,secondPlayer,Channel.BOOK);
    byte[] originalOne=Files.readAllBytes(one),originalTwo=Files.readAllBytes(two);
    byte[] emptyHistory=Files.readAllBytes(rebuilt);
    try{RewardHistory.reconcile(rebuilt,Map.of(a.instance,one,b.instance,one));throw new AssertionError();}
    catch(IOException expected){}
    require(Arrays.equals(emptyHistory,Files.readAllBytes(rebuilt)));
    require(RewardHistory.reconcile(rebuilt,registry)==3);
    byte[] complete=Files.readAllBytes(rebuilt);
    try{RewardHistory.reconcile(rebuilt,Map.of(a.instance,beforeClaim));throw new AssertionError();}
    catch(IOException expected){}
    require(Arrays.equals(complete,Files.readAllBytes(rebuilt)));
    require(RewardHistory.reconcile(rebuilt,Map.of(b.instance,two))==0);
    require(RewardHistory.reconcile(rebuilt,registry)==0 && Arrays.equals(complete,Files.readAllBytes(rebuilt)));
    require(RewardHistory.read(rebuilt).earned("p1")==50 && RewardHistory.read(rebuilt).earned("p2")==30);
    require(Arrays.equals(originalOne,Files.readAllBytes(one)) && Arrays.equals(originalTwo,Files.readAllBytes(two)));
    require(RewardHistory.reconcile(history,registry)==1 && RewardHistory.read(history).size()==3);
    Path world=Files.createDirectory(dir.resolve("legacy-world"));
    var old=new Mill(world.resolve("legacy-v6"),(Properties)open(one).s.clone());
    old.put("version",6);old.s.remove("instance");old.s.remove("p1.claimInstance");
    old.writeLocked();
    byte[] v6=Files.readAllBytes(old.path);
    ClaimKey migrated=register(old.path,"p1");
    byte[] firstUpgrade=Files.readAllBytes(old.path);
    Files.move(old.slotFile(),dir.resolve("saved-mapping"));
    require(register(old.path,"p1").equals(migrated) && open(old.path).num("version")==7);
    require(Files.mismatch(old.slotFile(),dir.resolve("saved-mapping"))==-1);
    require(Arrays.equals(firstUpgrade,Files.readAllBytes(old.path)));
    require(Arrays.equals(v6,Files.readAllBytes(Path.of(old.path+".bak"))));
    require(claim(old.path,migrated,Channel.BOOK).amount==25 && open(old.path).num("p1")==115);
    Path legacyHistory=world.resolve("legacy-history");
    RewardHistory.create(legacyHistory);
    require(RewardHistory.collect(legacyHistory,old.path,migrated));
    byte[] recorded=Files.readAllBytes(legacyHistory);
    Files.write(old.path,v6);
    ClaimKey same=register(world.resolve(".").resolve(old.path.getFileName()),"p1");
    require(same.equals(migrated) && !RewardHistory.collect(legacyHistory,old.path,same));
    require(Arrays.equals(recorded,Files.readAllBytes(legacyHistory)));
    require(RewardHistory.read(legacyHistory).size()==1 && RewardHistory.read(legacyHistory).earned("p1")==25);
    Path moved=Files.move(world,dir.resolve("relocated-world"));
    legacyHistory=moved.resolve("legacy-history");
    Path restored=Files.write(moved.resolve("legacy-v6"),v6);
    require(register(restored,"p1").equals(migrated));
    require(!RewardHistory.collect(legacyHistory,restored,migrated));
    require(Arrays.equals(recorded,Files.readAllBytes(legacyHistory)) && RewardHistory.read(legacyHistory).earned("p1")==25);
    Path independent=Files.write(moved.resolve("legacy-other"),v6);
    ClaimKey another=register(independent,"p1");
    require(!another.equals(same) && RewardHistory.collect(legacyHistory,independent,another));
    require(RewardHistory.read(legacyHistory).size()==2 && RewardHistory.read(legacyHistory).earned("p1")==50);
    Files.write(restored,v6);
    Files.writeString(restored.resolveSibling("legacy-v6.legacy-id"),"broken");
    try{register(restored,"p1");throw new AssertionError();}catch(IOException expected){}
    require(Arrays.equals(v6,Files.readAllBytes(restored)) && RewardHistory.read(legacyHistory).earned("p1")==50);
  }
  static void testAward(Path file,String player,String id,int rev)throws IOException{
    byte[] original=Files.readAllBytes(file);
    int balance=open(file).num(player);
    for(String key:List.of(player,player+".claimBefore",player+".claimAmount",
        player+".respect",player+".influence",player+".respectBefore",player+".influenceBefore")){
      Mill damaged=open(file);
      damaged.put(key,damaged.num(key)-1);
      try{damaged.save();throw new AssertionError(key);}catch(IOException expected){}
      require(Arrays.equals(original,Files.readAllBytes(file)));
      Mill raw=new Mill(Path.of(file+".invalid"),damaged.s);
      raw.writeLocked();
      try{open(raw.path);throw new AssertionError(key);}catch(IOException expected){}
    }
    Mill retry=open(file);
    retry.act(id,player,"claim",rev);require(retry.num(player)==balance);
    int delta=player.equals("p1")?1:0;
    require(retry.num(player+".respect")==6+delta && retry.num(player+".influence")==delta);
  }
  static void denied(Runnable r){
    try{r.run();throw new AssertionError();}catch(IllegalArgumentException expected){}
  }
  public static void main(String[] args)throws Exception{
    try(var in=CoreData.stream(Path.of("data/rules.properties"))){rules.load(in);}
    var text=messages(Path.of("data/messages_ru.properties"));
    boolean test=args.length>0;
    Path dir=Files.createTempDirectory("mill");
    if(test){
      testInstances(dir);
      var crossing=new Mill(dir.resolve("crossing.save"),7,Path.of("data/crossing.txt"));
      denied(()->crossing.sign("B"));crossing.prepare();
      require(crossing.rumor("p1").isEmpty());
      crossing.act("inspect","p1","inspect",0);
      for(String player:List.of("p1","p2"))crossing.vote(player,"A","peace");
      crossing.act("resolve","p1","peace",1);
      crossing.act("paid","p1","claim",2);crossing.save();
      testAward(crossing.path,"p1","paid",2);
      var local=open(crossing.path);local.act("paid","p1","claim",2);
      require(local.journal("A").orElseThrow().length()>0 && local.journal("B").isEmpty());
      require(local.achievement("A","p1").orElseThrow().equals("crossing")
          && local.achievement("B","p1").isEmpty() && local.achievement("A","p2").isEmpty()
          && local.get("reward.mill.p1")==null && local.num("p1")==115);
      for(String country:new String[]{"A","B","C","a","",null}){
        for(String player:new String[]{"p3","",null}){
          require(local.achievement(country,player).isEmpty());
          require(local.achievement(country,player,"p1").isEmpty());
          require(local.achievement(country,"p1",player).isEmpty());
          require(local.rumor(player).isEmpty());
        }
        require(local.achievement(country,"p2","p1").isEmpty());
        require(local.achievement(country,"p1","p1").isPresent()=="A".equals(country));
      }
      require(local.rumor("p1").orElseThrow().equals(local.edges.getLast().log));
      require(local.rumor("p2").equals(local.rumor("p1")));
      local.put("reward.mill.p1","paid");
      try{local.save();throw new AssertionError();}catch(IOException expected){}
      var assessedPath=dir.resolve("assessed");
      var m1=new Mill(assessedPath,4096);m1.prepare();
      denied(()->m1.assessLoss("proof",5,8));
      m1.act("i","p1","inspect",0);m1.act("p","p2","publish",1);
      denied(()->m1.assessLoss("proof",Integer.MAX_VALUE,1));
      denied(()->m1.assessLoss("proof",-1,8));
      m1.assessLoss("proof",5,8);m1.assessLoss("proof",5,8);
      denied(()->m1.assessLoss("proof",4,9));
      m1.acceptLoss("A","proof",13);
      denied(()->m1.acceptLoss("B","proof",12));
      m1.put("p1",15);m1.vote("p1","A","peace");m1.vote("p2","A","peace");
      denied(()->m1.resolve("deal","p1","peace",2,true));
      m1.save();var m2=open(assessedPath);
      m2.acceptLoss("B","proof",13);
      denied(()->m2.act("deal","p1","peace",2));
      m2.resolve("deal","p1","peace",2,true);
      var probe=new Mill(dir.resolve("income"),(Properties)m2.s.clone());
      probe.creditShortfall("deal","ext","p1",4);
      probe.settle("deal","nine","p1",9,false);probe.save();
      var control=open(probe.path);control.creditShortfall("deal","ext","p1",4);
      require(control.num("p1")==0 && control.num("peace.due")==4);
      for(String key:List.of("op.ext","receipt.ext","peace.income","peace.opening")){
        var corrupt=open(probe.path);corrupt.s.remove(key);
        try{corrupt.save();throw new AssertionError(key);}catch(IOException expected){}
      }
      control.put("p1",1);
      try{control.save();throw new AssertionError();}catch(IOException expected){}
      var legacy=new Mill(dir.resolve("old-income"),(Properties)probe.s.clone());
      for(String key:List.of("receipt.ext","peace.income","peace.opening"))legacy.s.remove(key);
      legacy.s.remove("instance");legacy.put("version",2);
      legacy.writeLocked();
      var migrated=open(legacy.path);migrated.save();
      var restored=open(legacy.path);restored.creditShortfall("deal","ext","p1",4);
      require(restored.num("peace.income")==4 && restored.num("p1")==0);
      require(restored.num("version")==7 && restored.num("peace.opening")==5);
      var previous=new Mill(dir.resolve("complete-v2"),(Properties)probe.s.clone());
      previous.s.remove("instance");previous.put("version",2);previous.writeLocked();
      require(open(previous.path).num("peace.opening")==5);
      for(int version:List.of(2,3)){
        var mixed=new Mill(dir.resolve("mixed"+version),(Properties)probe.s.clone());
        mixed.s.remove("instance");mixed.put("version",version);mixed.s.remove("peace.opening");mixed.s.remove("peace.income");
        mixed.put("p1",1);mixed.writeLocked();
        byte[] original=Files.readAllBytes(mixed.path);
        try{open(mixed.path);throw new AssertionError();}catch(IOException expected){}
        require(Arrays.equals(original,Files.readAllBytes(mixed.path)));
        if(version==3){
          mixed.s.remove("receipt.ext");mixed.writeLocked();
          try{open(mixed.path);throw new AssertionError();}catch(IOException expected){}
        }
      }
      probe.s.remove("op.ext");probe.writeLocked();
      try{open(probe.path);throw new AssertionError();}catch(IOException expected){}
      m2.settle("deal","first","p1",5,false);m2.save();
      var m3=open(assessedPath);
      require(m3.num("peace.due")==8 && m3.num("p1")==0 && m3.num("peace.received")==5);
      denied(()->m3.settle("deal","more","p1",1,false));
      m3.put("peace.received",6);m3.put("peace.due",7);
      try{m3.save();throw new AssertionError();}catch(IOException expected){}
      var intact=open(assessedPath);require(intact.num("peace.due")==8);
      intact.s.remove("loss.proof");
      try{intact.save();throw new AssertionError();}catch(IOException expected){}
      var damaged=open(assessedPath);
      damaged.creditShortfall("deal","ext","p1",4);
      damaged.settle("deal","second","p1",4,false);
      damaged.s.remove("op.ext");
      try{damaged.save();throw new AssertionError();}catch(IOException expected){}
      denied(()->damaged.creditShortfall("deal","ext","p1",4));
      require(damaged.num("p1")==0 && open(assessedPath).num("peace.due")==8);
      var funded=open(assessedPath);
      denied(()->funded.creditShortfall("deal","pay","p2",8));
      denied(()->funded.creditShortfall("deal","pay","p1",9));
      denied(()->funded.creditShortfall("deal","first","p1",8));
      denied(()->funded.creditShortfall("deal","pay","p1",0));
      funded.creditShortfall("deal","pay","p1",8);funded.save();
      var resumed=open(assessedPath);
      resumed.creditShortfall("deal","pay","p1",8);
      denied(()->resumed.creditShortfall("deal","pay","p1",7));
      denied(()->resumed.creditShortfall("deal","other","p1",1));
      require(resumed.num("p1")==8 && resumed.num("rev")==5);
      resumed.settle("deal","rest","p1",8,false);
      denied(()->resumed.act("early","p1","claim",6));
      resumed.settle("deal","return","p1",0,true);
      resumed.act("c1","p1","claim",7);resumed.act("c2","p2","claim",8);
      resumed.save();var paid=open(assessedPath);
      paid.creditShortfall("deal","pay","p1",8);
      paid.act("c1","p1","claim",7);paid.act("c2","p2","claim",8);
      for(String p:List.of("p1","p2"))denied(()->paid.act("again",p,"claim",9));
      require(paid.num("rev")==9 && paid.num("peace.received")==13 && paid.num("peace.due")==0
          && paid.num("p1")==25 && paid.num("p2")==120);
      require("c1".equals(paid.get("reward.mill.p1")));
      byte[] cleanClaims=Files.readAllBytes(assessedPath);
      var swapped=open(assessedPath);
      swapped.put("op.c1","p1/claim/8");swapped.put("op.c2","p2/claim/7");
      try{swapped.save();throw new AssertionError();}catch(IOException expected){}
      require(Arrays.equals(cleanClaims,Files.readAllBytes(assessedPath)));
      var wrongOrder=new Mill(dir.resolve("wrong-order"),swapped.s);
      wrongOrder.writeLocked();
      try{open(wrongOrder.path);throw new AssertionError();}catch(IOException expected){}
      for(String key:List.of("claimOrder.7","claimOrder.8","reward.mill.p1")){
        var missing=open(assessedPath);missing.s.remove(key);
        var raw=new Mill(dir.resolve("missing-order"),missing.s);raw.writeLocked();
        try{open(raw.path);throw new AssertionError();}catch(IOException expected){}
      }
      var prior=new Mill(dir.resolve("v3-paid"),(Properties)paid.s.clone());
      for(String p:List.of("p1","p2")){prior.s.remove(p+".claimBefore");prior.s.remove(p+".claimAmount");prior.s.remove(p+".respectBefore");prior.s.remove(p+".influenceBefore");}
      prior.s.remove("instance");prior.s.remove("p1.claimInstance");prior.s.remove("p2.claimInstance");
      prior.put("version",3);prior.s.remove("claimOrder.7");prior.s.remove("claimOrder.8");
      prior.writeLocked();var upgraded=open(prior.path);upgraded.save();
      var replay=open(prior.path);replay.act("c2","p2","claim",8);
      require(replay.num("version")==7 && "c2".equals(replay.get("claimOrder.8")) && replay.num("p2")==120);
      for(String bad:List.of("not-a-revision","","-1","+8","08"," 8","8/extra","2147483648","9","10","7","0")){
        var broken=open(assessedPath);broken.put("op.c2","p2/claim/"+bad);
        try{broken.save();throw new AssertionError(bad);}catch(IOException expected){}
        require(Arrays.equals(cleanClaims,Files.readAllBytes(assessedPath)));
        var raw=new Mill(dir.resolve("broken-claim"),(Properties)broken.s.clone());
        raw.writeLocked();
        try{open(raw.path);throw new AssertionError(bad);}catch(IOException expected){}
      }
      var retry=open(assessedPath);retry.act("c2","p2","claim",8);
      require(retry.num("rev")==9 && retry.num("p2")==120);
      paid.s.remove("p1.paid");
      denied(()->paid.act("duplicate","p1","claim",9));
      try{paid.save();throw new AssertionError();}catch(IOException expected){}
      var badText=dir.resolve("missing.properties");
      Files.writeString(badText,"opening=x");
      try{messages(badText);throw new AssertionError();}catch(IOException expected){}
      for(String template:List.of("{0} {1} {3}","{0} {1} {2} {4}","{0} {1} {2} {3,number}")){
        Properties bad=new Properties();bad.putAll(text);bad.setProperty("receipt",template);
        try(var writer=Files.newBufferedWriter(badText)){bad.store(writer,null);}
        try{messages(badText);throw new AssertionError(template);}catch(IOException expected){}
      }
      var maxPath=dir.resolve("max-loss");
      var maxLoss=new Mill(maxPath,4096);maxLoss.prepare();
      maxLoss.act("i","p1","inspect",0);maxLoss.act("p","p2","publish",1);
      maxLoss.assessLoss("D",Integer.MAX_VALUE,0);
      for(String side:List.of("A","B"))maxLoss.acceptLoss(side,"D",Integer.MAX_VALUE);
      for(String voter:List.of("p1","p2"))maxLoss.vote(voter,"A","peace");
      var before=maxLoss.s.clone();
      denied(()->maxLoss.act("deal","p1","peace",2));
      require(before.equals(maxLoss.s));
      maxLoss.resolve("deal","p1","peace",2,true);maxLoss.save();
      require(open(maxPath).num("peace.due")==Integer.MAX_VALUE);
      var path=dir.resolve("deferred");
      var a=new Mill(path,4096);a.prepare();
      a.act("1","p1","inspect",0);a.act("2","p2","publish",1);
      a.vote("p1","A","peace");a.vote("p2","A","peace");
      a.resolve("deal","p1","peace",2,true);
      require(a.num("cartsReturned")==0 && a.num("p1")==90);
      denied(()->a.act("early","p1","claim",3));
      a.settle("deal","carts","p1",0,true);
      for(int n:List.of(0,-1,11))denied(()->a.settle("deal","bad","p1",n,false));
      a.settle("deal","part","p1",4,false);a.save();
      var b=open(path);
      b.settle("deal","part","p1",4,false);
      denied(()->b.settle("deal","part","p1",5,false));
      denied(()->b.settle("deal","last","p2",6,false));
      denied(()->b.settle("other","last","p1",6,false));
      b.put("peace.due",7);
      try{b.save();throw new AssertionError();}catch(IOException expected){}
      b.put("peace.due",6);
      b.put("p1",5);denied(()->b.settle("deal","last","p1",6,false));b.put("p1",86);
      try(var pool=Executors.newFixedThreadPool(2)){
        var results=new ArrayList<Future<Boolean>>();
        for(String id:List.of("x","y"))results.add(pool.submit(()->{
          try{b.settle("deal",id,"p1",6,false);return true;}catch(IllegalArgumentException e){return false;}
        }));
        require(results.get(0).get() != results.get(1).get());
      }
      b.save();var c=open(path);
      require(c.num("peace.received")==10 && c.num("peace.due")==0 && c.num("p1")==80);
      c.act("claim","p1","claim",6);c.save();
      var d=open(path);denied(()->d.act("again","p1","claim",7));
    }
    for(String outcome:List.of("peace","retreat","battle")){
      var file=dir.resolve(outcome+".save");
      var w=new Mill(file,outcome.equals("peace")?4096:1);
      System.out.println(message(text,"opening",w.edges.getFirst().text,w.get("p1"),w.get("p2")));
      System.out.println(message(text,"terms",rule("fee"),rule("reward")));
      w.prepare();
      if(test){
        denied(()->w.sign("B"));
        w.contribute("p1","supply"); require(w.num("p1.work")==2);
      }
      w.act("1","p1","inspect",0);
      System.out.println(message(text,"evidence",text.getProperty(w.num("truth")==0?"forged":"legal"),100+w.num("modifier")));
      w.act("2","p2",outcome.equals("retreat")?"hide":"publish",1);
      if(test){
        w.put("p1.respect",5); denied(()->w.vote("p1","A",outcome)); w.put("p1.respect",6);
        w.put("p1.work",1); denied(()->w.vote("p1","A",outcome)); w.put("p1.work",2);
        denied(()->w.vote("p1","B",outcome));
      }
      w.vote("p1","A",outcome); w.vote("p2","A",outcome);
      var choice=w.edges.stream().filter(e->e.effect.equals(outcome)).findFirst().orElseThrow();
      System.out.println(message(text,"choice",choice.label,choice.cost,rule("deposit")));
      w.save();
      if(test){
        try(var pool=Executors.newFixedThreadPool(2)){
          var tasks=new ArrayList<Future<Boolean>>();
          for(String player:List.of("p1","p2")) tasks.add(pool.submit(()->{
            try{w.act(player,player,outcome,2);return true;}catch(IllegalArgumentException ex){return false;}
          }));
          require(tasks.get(0).get()!=tasks.get(1).get());
        }
      }else w.act("3","p1",outcome,2);
      w.save(); var next=open(file);
      require(next.get("owner").equals(outcome.equals("battle")?"A":"B"));
      next.act("4","p1","claim",3); next.save();
      Files.writeString(Path.of(file+".tmp"),"interrupted");
      var end=open(file); int balance=end.num("p1");
      end.act("4","p1","claim",3);
      denied(()->end.act("4","p2","claim",3)); denied(()->end.act("5","p1","claim",4));
      require(balance==end.num("p1") && end.num("rev")==4);
      require(end.get("disclosure")!=null && end.num("truth")==w.num("truth"));
      if(outcome.equals("peace"))require(end.num("cartsReturned")==3);
      int before=end.num("p2");
      end.act("6","p2","claim",4);
      require(end.num("p1.influence")==1 && end.num("p1.respect")==7);
      require(end.num("p2")-before==rule("fee")+(outcome.equals("retreat")?0:rule("reward")));
      System.out.println(message(text,"receipt",end.get("log"),balance,end.get("p2"),end.get("owner")));
      if(test){
        var audit=new Mill(dir.resolve(outcome+".audit"),(Properties)end.s.clone());
        audit.save();testAward(audit.path,"p1","4",3);testAward(audit.path,"p2","6",4);
        Files.writeString(file,"broken");
        try{open(file);throw new AssertionError();}catch(IOException expected){}
        require(open(Path.of(file+".bak")).num("rev")==3);
      }
    }
        if(test){
      for(String countries:List.of("A,B","A,B,C,D,E,F","A,B,C,D,E,F,G")){
        rules.setProperty("countries",countries);
        var t=new Mill(dir.resolve("tie.save"),42);
        require(t.s.stringPropertyNames().stream().filter(k->k.contains(".npc.")).count()==32L*countries.split(",").length);
        t.prepare();
        t.act("a","p1","inspect",0);
        t.act("b","p2","publish",1);
        t.vote("p1","A","battle"); t.vote("p2","A","peace");
        t.act("c","p2","peace",2);
        require(t.num("p1")==rule("cash") && t.num("p1.held")==0 && t.num("p2.held")==0);
        denied(()->t.act("d","p2","peace",3));
      }
      var rival=new Mill(dir.resolve("rival.save"),7);
      rival.sign("B"); rival.contribute("p2","aid"); rival.contribute("p2","talk");
      rival.act("letter","p1","inspect",0); rival.act("proof","p1","publish",1);
      denied(()->rival.vote("p2","A","peace"));
      rival.contribute("p1","talk"); rival.contribute("p1","aid");
      rival.vote("p1","A","battle"); denied(()->rival.act("enemy","p2","battle",2)); rival.act("win","p1","battle",2);
      rival.act("fee","p2","claim",3);
      require(rival.num("p2")==rule("cash")+rule("fee"));
      rival.save();
      testAward(rival.path,"p2","fee",3);
      var recovered=open(rival.path);
      require(recovered.num("p2.claimAmount")==rule("fee"));
      denied(()->recovered.act("fee2","p2","claim",4));
      require(recovered.num("p2")==rival.num("p2"));
      require(recovered.journal(null).isEmpty() && recovered.journal("C").isEmpty());
      require(recovered.journal("A").isPresent() && recovered.journal("B").isPresent());
      require(recovered.achievement("B","p2","p2").orElseThrow().equals("mill"));
      require(recovered.achievement("A","p2","p2").isEmpty());
      require(recovered.achievement("B","p1","p2").isEmpty());
      require(recovered.rumor("p2").orElseThrow().equals(recovered.edges.stream()
          .filter(e->e.effect.equals("battle")).findFirst().orElseThrow().log));
      String good=CoreData.text(script);
      try{
        parse(script,good.replace("start|always","start|evidence"));
        throw new AssertionError("inspect requires its own evidence");
      }catch(IOException ex){require(ex.getMessage().contains("node start"));}
      parse(script,good.stripTrailing()+"\nproof|evidence|x|y|0|inspect|proof|-|x\n");
      // Both versions of proof are reachable. Only one can finish.
      try{
        parse(script,good.stripTrailing()+"\nstart|always|x|y|0|hide|proof|-|x\n");
        throw new AssertionError("dead end without evidence");
      }catch(IOException ex){require(ex.getMessage().contains("node proof"));}
      for(String bad:List.of(good+good.lines().skip(1).findFirst().orElseThrow()+"\n",
        good.replace("|inspect|proof|-|","|inspect|end|mill|"),
        good.replace("|publish|talk|-|","|peace|talk|-|"),
        good.replace("|battle|end|mill|","|battle|proof|-|"),
        good.replace("|end|mill|","|end|unknown|"),good.replace("|proof|-|","|proof|mill|"),
        good.replace("|10|","|-1|"),good.replace("|inspect|","|unknown|"),
        good.replace("|proof|","|missing|"),good.replace("|end|","|talk|"),
        good+"orphan|always|x|y|0|inspect|end|-|x\n")){
        try{parse(script,bad);throw new AssertionError();}catch(IOException expected){}
      }
      for(String closer:List.of("p1","p2")){
        var m=new Mill(dir.resolve("closed"+closer+".save"),2);
        m.prepare(); m.act("1","p1","inspect",0); m.act("2","p2","hide",1);
        m.vote("p1","A","battle");m.vote("p2","A","battle");m.save();
        var fresh=open(m.path);fresh.act("3",closer,"battle",2);
        require(fresh.num("p1")==70 && fresh.num("p2")==90);
        fresh.act("4","p1","claim",3); fresh.act("5","p2","claim",4); fresh.save();
        var paid=open(m.path);
        for(String player:List.of("p1","p2")) denied(()->paid.act("new",player,"claim",5));
        require(paid.num("p1")==95 && paid.num("p2")==120);
      }
      for(String choice:List.of("battle","peace","retreat")){
        int threshold=switch(choice){case "battle"->30;case "peace"->20;default->15;};
        var m=new Mill(dir.resolve(choice+"old.save"),2);
        m.prepare();m.act("1","p1","inspect",0);m.act("2","p2","publish",1);
        m.put("p1",threshold-1);m.vote("p1","A",choice);
        denied(()->m.vote("p2","A",choice));require(m.get("p2.vote")==null);
        m.withdraw("p1");require(m.num("p1.held")==0);
        m.put("p1",threshold);m.vote("p1","A",choice);m.vote("p2","A",choice);
        m.s.remove("payer");m.save();var old=open(m.path);
        old.act("3","p2",choice,2);require(old.num("p1")==0);old.save();
        var x=open(m.path);var y=open(m.path);
        x.act("4","p1","claim",3);x.save();y.act("5","p2","claim",3);
        try{y.save();throw new AssertionError();}catch(IOException conflict){require("stale snapshot".equals(conflict.getMessage()));}
        var z=open(m.path);z.act("5","p2","claim",4);z.save();
        var both=open(m.path);
        for(String player:List.of("p1","p2"))denied(()->both.act("again",player,"claim",5));
      }
      System.out.println("PASS");
    }
  }
}
