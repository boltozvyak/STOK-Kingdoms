import java.nio.file.*;
import java.util.*;

public final class WebSites {
    record Entry(String id, int x, int y, int z, int capacity) {}
    static final List<Entry> expected = List.of(
        new Entry("house_a_01",0,80,0,4), new Entry("house_a_02",12,80,0,4),
        new Entry("mine_a",24,80,0,2), new Entry("warehouse_a",12,80,12,2),
        new Entry("mill_a",0,80,12,2), new Entry("hall_a",24,80,12,2));

    static void verify(List<Entry> rows) {
        var map = new HashMap<String,Entry>();
        for (var row : rows)
            if (map.put(row.id,row) != null) throw new IllegalArgumentException("duplicate "+row.id);
        if (map.size()!=6) throw new IllegalArgumentException("six sites required");
        List<Long> offset = null;
        for (var ref : expected) {
            var site = map.get(ref.id);
            if (site==null || site.capacity!=ref.capacity) throw new IllegalArgumentException(ref.id);
            var delta = List.of((long)site.x-ref.x,(long)site.y-ref.y,(long)site.z-ref.z);
            if (offset!=null && !offset.equals(delta)) throw new IllegalArgumentException("offset "+ref.id);
            offset=delta;
        }
    }

    static List<Entry> read(String path) throws Exception {
        if (path.isEmpty()) return expected;
        var lines = Files.readAllLines(Path.of(path));
        if (!lines.removeFirst().equals("id,x,y,z,capacity")) throw new IllegalArgumentException("header");
        var rows = new ArrayList<Entry>();
        for (String line : lines) {
            var f=line.split(",",-1);
            if (f.length!=5) throw new IllegalArgumentException("columns");
            rows.add(new Entry(f[0],Integer.parseInt(f[1]),Integer.parseInt(f[2]),
                Integer.parseInt(f[3]),Integer.parseInt(f[4])));
        }
        verify(rows);
        return rows;
    }

    public static void main(String[] args) throws Exception {
        var shifted = new ArrayList<>(expected.stream().map(e ->
            new Entry(e.id,e.x-42,e.y+7,e.z+15,e.capacity)).toList());
        verify(shifted.reversed());
        for (var bad : List.of(expected.getFirst(),shifted.getLast(),new Entry("house_a_01",-42,87,15,3))) {
            shifted.set(0,bad);
            try { verify(shifted); throw new AssertionError("bad layout accepted"); }
            catch (IllegalArgumentException ok) { /* invalid */ }
        }
        System.out.println("PASS W85 checker: translation, order, bad offset, duplicate, capacity");
        if (args[0].isEmpty()) System.out.println("SKIP W85 external layout: set WEB_LAYOUT");
        else { read(args[0]); System.out.println("PASS W85 external six entrances"); }
    }
}
