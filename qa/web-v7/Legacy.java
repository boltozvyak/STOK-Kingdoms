import java.nio.*;
import java.nio.file.*;
import java.util.*;
import java.util.zip.CRC32;
import ru.stok.residents.Residents;
import ru.stok.residents.Residents.*;

public final class Legacy {
    static final long[] ticks={-1,0,2000,2000,2000,2000,13000,24000};
    static final String[] steps={"create","advance(0)","advance(2000)","2000 ARRIVE(a1 miner mine_a)",
        "2000 UNLOAD(u1 miner) LOAD(l1 miner)","2000 DEATH(d1 helper)",
        "2000 ARRIVE(a1 miner mine_a) -> 13000","2000 -> 13000 ARRIVE(h1 miner house_a_01) -> 23999 -> 24000"};
    static final String[] jobs={"MINER","PORTER","MILLER","ELDER","HELPER"};
    static final String[] work={"mine_a","warehouse_a","mill_a","hall_a","warehouse_a"};
    static final String miner="A.npc.01";
    static String id(int i){return "LEG0"+(i+1);}
    static void require(boolean ok,String msg){if(!ok)throw new AssertionError(msg);}
    static Event event(String key,String kind,String site,long tick){
        return new Event(key,miner,kind,site,tick);
    }
    static List<View> expected(int i){
        var rows=new ArrayList<View>();
        for(int j=0;j<(i==5?4:5);j++){
            String home=j<4?"house_a_01":"house_a_02";
            String phase=i<2||i==7&&j==0?"HOME":i==3&&j==0?"WORK":"TRAVEL";
            rows.add(new View("A.npc.0"+(j+1),home,jobs[j],i>=2&&i<=5?work[j]:home,phase));
        }
        return rows;
    }
    static byte[] generate(int i,List<Site> sites){
        var r=Residents.create(42,sites);
        if(i>=1) r.advance(i==1?0:2000);
        if(i==3||i==6) require(r.accept(event("a1","ARRIVE","mine_a",2000)),"arrival");
        if(i==4){
            require(r.accept(event("u1","UNLOAD","",2000)),"unload");
            require(r.accept(event("l1","LOAD","",2000)),"load");
        }
        if(i==5) require(r.accept(new Event("d1","A.npc.05","DEATH","",2000)),"death");
        if(i>=6)r.advance(13000);
        if(i==7){
            require(r.accept(event("h1","ARRIVE","house_a_01",13000)),"home");
            r.advance(23999);r.advance(24000);
        }
        byte[] data=r.save();
        require(ByteBuffer.wrap(data).getInt()==0x53524d01,"wrong fallback");
        require(r.advance(Math.max(0,ticks[i])).equals(expected(i)),"fallback oracle "+id(i));
        return data;
    }
    static byte[] crc(byte[] bytes){
        var crc=new CRC32();crc.update(bytes,0,bytes.length-4);
        ByteBuffer.wrap(bytes).putInt(bytes.length-4,(int)crc.getValue());
        return bytes;
    }
    static void mutations(Path dir)throws Exception{
        byte[] b=Files.readAllBytes(dir.resolve("LEG05.bin"));
        var bad=b.clone();bad[bad.length-1]^=1;
        Files.write(dir.resolve("LEG-CRC.bin"),bad);
        Files.write(dir.resolve("LEG-short.bin"),Arrays.copyOf(b,b.length-1));
        bad=b.clone();bad[0]^=1;
        Files.write(dir.resolve("LEG-version.bin"),crc(bad));
        bad=b.clone();
        // Final two writeUTF fields are u1 and l1, then the 4-byte CRC.
        require(b[b.length-6]=='l'&&b[b.length-10]=='u',"event offsets");
        bad[b.length-6]='u';
        Files.write(dir.resolve("LEG-duplicate.bin"),crc(bad));
        bad=Arrays.copyOf(b,b.length+1);bad[b.length-4]=99;
        Files.write(dir.resolve("LEG-tail.bin"),crc(bad));
    }
    static void compareViews(int i,List<View> got,boolean candidate){
        var ref=expected(i);
        require(got.size()==ref.size(),"roster "+got);
        for(int j=0;j<ref.size();j++){
            var a=got.get(j);var b=ref.get(j);
            require(a.id().equals(b.id())&&a.job().equals(b.job())&&a.home().equals(b.home())
                &&a.target().equals(b.target()),"identity/target "+a);
            boolean night=candidate&&i==7&&Set.of("SLEEP","REST","HOME","TRAVEL").contains(a.phase());
            require(night||a.phase().equals(b.phase()),"phase "+a);
        }
    }
    static void probe(byte[] data,Event replay,Event fresh){
        for(var e:List.of(replay,fresh)){
            var r=Residents.restore(data.clone());
            r.advance(e.tick());
            require(r.accept(e)==e.equals(fresh),"event "+e.id()+" expected "+e.equals(fresh));
        }
    }
    static void replay(int i,byte[] data){
        if(i==3||i==6||i==7){
            long t=i==7?26000:13000;
            String target=i==7?"mine_a":"house_a_01";
            probe(data,event(i==7?"h1":"a1","ARRIVE",target,t),event("fresh","ARRIVE",target,t));
        }
        if(i==4){
            probe(data,event("u1","UNLOAD","",2000),event("fresh","UNLOAD","",2000));
            var r=Residents.restore(data.clone());r.advance(2000);
            require(r.accept(event("off","UNLOAD","",2000)),"lost availability");
            probe(r.save(),event("l1","LOAD","",2000),event("fresh","LOAD","",2000));
        }
        if(i==5)probe(data,event("d1","DEATH","",2000),event("fresh","DEATH","",2000));
    }
    static String read(int i,byte[] input,boolean candidate){
        var r=Residents.restore(input);
        long t=Math.max(ticks[i],0);
        if(i==0)require(!r.accept(event("early","UNLOAD","",0)),"clock before advance");
        if(t>0){
            try{Residents.restore(input.clone()).advance(t-1);throw new AssertionError("clock regressed");}
            catch(IllegalArgumentException ok){}
        }
        List<View> rows=null;
        for(int n=0;n<=2;n++){
            rows=r.advance(t);
            compareViews(i,rows,candidate);
            if(n<2)r=Residents.restore(r.save());
        }
        replay(i,r.save());
        return rows.toString();
    }
    public static void main(String[] args)throws Exception{
        Path dir=Path.of(args[1]);
        if(args[0].equals("generate")){
            var sites=Files.readAllLines(Path.of(args[2])).stream().skip(1).map(l->l.split(","))
                .map(a->new Site(a[0],Integer.parseInt(a[1]),Integer.parseInt(a[2]),Integer.parseInt(a[3]),Integer.parseInt(a[4]))).toList();
            for(int i=0;i<8;i++){
                Files.write(dir.resolve(id(i)+".bin"),generate(i,sites));
                System.out.println("ORACLE,"+id(i)+",53524d01,42,"+ticks[i]+","+steps[i]+",\""+expected(i)+"\"");
            }
            mutations(dir);return;
        }
        int failed=0,skipped=0;
        boolean candidate=args[0].equals("new"),supported=false;
        for(int i=0;i<13;i++){
            String key=i<8?id(i):"LEG-"+List.of("CRC","short","version","duplicate","tail").get(i-8);
            var path=dir.resolve(key+".bin");
            if(!Files.exists(path)){System.err.println("ENV missing "+key);System.exit(2);}
            byte[] original=Files.readAllBytes(path),input=original.clone();
            String result="PASS",obs;
            try{
                if(i<8){obs=read(i,input,candidate);supported=true;}
                else{
                    try{Residents.restore(input);throw new AssertionError("accepted malformed snapshot");}
                    catch(IllegalArgumentException rejected){
                        obs=rejected.toString();
                        if(candidate&&!supported&&i!=10)result="SKIP";
                    }
                }
            }catch(Exception|AssertionError err){result="FAIL";obs=err.toString();}
            if(!Arrays.equals(input,original)||!Arrays.equals(original,Files.readAllBytes(path))){
                result="FAIL";obs+=" source changed";
            }
            if(result.equals("FAIL"))failed++;
            if(result.equals("SKIP"))skipped++;
            System.out.println("ROW,"+args[0]+","+key+","+result+",\""+obs.replace("\"","'")+"\"");
        }
        System.out.println("Y1 "+args[0]+" PASS="+(13-failed-skipped)+" FAIL="+failed+" SKIP="+skipped);
        if(failed!=0)System.exit(1);
    }
}
