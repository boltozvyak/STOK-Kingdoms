package ru.stok.kingdoms;

import java.util.*;
import java.util.function.Predicate;
import ru.stok.residents.Residents.Site;

/** Geometry relative to the entrance of house_a_01. Floor blocks are at y=-1. */
final class DemoLayout {
    static final int VERSION = 1;
    static final int MIN_X = -4, MAX_X = 28, MIN_Z = -8, MAX_Z = 20, TOP = 11;
    static final int AREA = (MAX_X - MIN_X + 1) * (MAX_Z - MIN_Z + 1);
    static final DemoLayout INSTANCE = new DemoLayout();

    record Spot(int x, int z) {
        Spot offset(int dx, int dz) { return new Spot(x + dx, z + dz); }
        boolean inside() { return x >= MIN_X && x <= MAX_X && z >= MIN_Z && z <= MAX_Z; }
    }
    record Cell(int x, int y, int z) {}
    record Anchor(int x, int y, int z) {
        Anchor {
            if (Math.abs((long)x) > 29_999_940 || Math.abs((long)z) > 29_999_940 || y < -2048 || y > 2048)
                throw new IllegalArgumentException("anchor");
        }
        List<Site> sites() {
            return List.of(new Site("house_a_01",x,y,z,4), new Site("house_a_02",x+12,y,z,4),
                    new Site("mine_a",x+24,y,z,2), new Site("warehouse_a",x+12,y,z+12,2),
                    new Site("mill_a",x,y,z+12,2), new Site("hall_a",x+24,y,z+12,2));
        }
    }
    enum Tile {
        GRASS, ROAD, EDGE, PLANK, POST, LIME, WINDOW, LAMP, BEAM, SLATE, BRICK, COPPER,
        BED, PILLOW, CRATE, BOOKS, SACK, STONE, ORE, SAIL, SHAFT, LEAVES, TRIM
    }
    private static final List<Spot> HOMES = List.of(new Spot(-1,-4), new Spot(1,-4),
            new Spot(-1,-2), new Spot(1,-2), new Spot(12,-3));
    private static final List<Spot> WORK = List.of(new Spot(24,-3), new Spot(11,15),
            new Spot(0,15), new Spot(24,15), new Spot(13,15));
    static Spot destination(int person, boolean work) { return (work ? WORK : HOMES).get(person); }

    private final Map<Cell,Tile> cells = new LinkedHashMap<>();
    final List<Map.Entry<Cell,Tile>> ordered;

    private DemoLayout() {
        for (int z=MIN_Z; z<=MAX_Z; z++) for (int x=MIN_X; x<=MAX_X; x++) {
            boolean northSouth = (Math.abs(x)<=1 || Math.abs(x-12)<=1 || Math.abs(x-24)<=1) && z>=0 && z<=12;
            boolean eastWest = (Math.abs(z-6)<=1 || z==0 || z==12) && x>=-1 && x<=25;
            boolean square = Math.abs(z-6)<=2 && Math.abs(x-12)<=2;
            Tile ground = northSouth || eastWest || square ? Tile.ROAD : Tile.GRASS;
            if (x==MIN_X || x==MAX_X || z==MIN_Z || z==MAX_Z) ground = Tile.EDGE;
            put(x,-1,z,ground);
        }
        building(0,0,-1,Tile.BRICK,Tile.BED);
        building(12,0,-1,Tile.SLATE,Tile.BED);
        mine();
        building(0,12,1,Tile.SLATE,Tile.SACK);
        building(12,12,1,Tile.BRICK,Tile.CRATE);
        building(24,12,1,Tile.COPPER,Tile.BOOKS);
        windmill();
        for (int x : new int[]{4,8,16,20}) for (int z : new int[]{3,9}) {
            put(x,0,z,Tile.POST); put(x,1,z,Tile.BEAM); put(x,2,z,Tile.LAMP);
            put(x+(x%12==4?1:-1),0,z,Tile.LEAVES);
        }
        ordered = cells.entrySet().stream().sorted(Comparator.comparingInt(e -> e.getKey().y))
                .map(e -> Map.entry(e.getKey(),e.getValue())).toList();
    }

    private void put(int x,int y,int z,Tile tile) {
        if (!new Spot(x,z).inside() || y < -1 || y > TOP) throw new IllegalStateException("outside demo");
        cells.put(new Cell(x,y,z),tile);
    }
    Tile at(int x,int y,int z) { return cells.get(new Cell(x,y,z)); }

    private void building(int cx,int front,int direction,Tile roof,Tile furnishing) {
        for (int u=-3; u<=3; u++) for (int v=1; v<=6; v++) {
            int x = cx+u, z = front+direction*v;
            put(x,-1,z,Tile.PLANK);
            if (Math.abs(u)!=3 && v!=1 && v!=6) continue;
            boolean post = Math.abs(u)==3 && (v==1 || v==6) || Math.abs(u)==2 && v==1;
            for (int y=0;y<=3;y++) {
                if (v==1 && Math.abs(u)<=1 && y<3) continue;
                boolean window = y==1 && (v==3 || v==4 || v==6 && Math.abs(u)==1);
                put(x,y,z,post ? Tile.POST : y==3 ? Tile.BEAM : window ? Tile.WINDOW : Tile.LIME);
            }
            if (v==1 || v==6) for (int y=4; y<=6-Math.abs(u); y++)
                put(x,y,z,u==0 ? Tile.BEAM : Tile.LIME);
        }
        for (int u=-4;u<=4;u++) for (int v=0;v<=7;v++)
            put(cx+u,7-Math.abs(u),front+direction*v,Math.abs(u)==4 || u==0 ? Tile.BEAM : roof);
        for (int side : new int[]{-1,1}) {
            put(cx+side*2,0,front+direction*5,furnishing==Tile.BED ? Tile.PILLOW : furnishing);
            put(cx+side*2,0,front+direction*4,furnishing);
            if (furnishing!=Tile.BED) put(cx+side*2,1,front+direction*5,furnishing);
            put(cx+side*2,2,front,Tile.LAMP);
        }
        put(cx,3,front+direction*3,Tile.LAMP);
        if (furnishing==Tile.BOOKS) {
            for (int y=8;y<=9;y++) put(cx,y,front+direction*3,Tile.POST);
            put(cx,10,front+direction*3,Tile.LAMP);
            put(cx,11,front+direction*3,Tile.COPPER);
        }
    }

    private void mine() {
        for (int x=21;x<=27;x++) for (int z=-6;z<=-1;z++) {
            put(x,-1,z,Tile.STONE);
            int distance = Math.abs(x-24);
            int height = 5-distance/2+(z<=-4?1:0);
            for (int y=0;y<height;y++) {
                if (distance<=2 && z>-6 && y<3) continue;
                put(x,y,z,(y==1 && (z==-4 || z==-6)) ? Tile.ORE : Tile.STONE);
            }
        }
        for (int z : new int[]{-1,-5}) {
            for (int x : new int[]{22,26}) for (int y=0;y<=2;y++) put(x,y,z,Tile.POST);
            for (int x=22;x<=26;x++) put(x,3,z,Tile.BEAM);
        }
        put(21,1,0,Tile.LAMP); put(27,1,0,Tile.LAMP); put(24,2,-5,Tile.LAMP);
    }

    private void windmill() {
        put(0,6,12,Tile.SHAFT);
        put(0,6,11,Tile.SHAFT);
        for (int i=1;i<=4;i++) {
            for (int sign : new int[]{-1,1}) {
                put(i*sign,6,11,Tile.TRIM); put(0,6+i*sign,11,Tile.TRIM);
                if (i>=2) {
                    put(i*sign,6+sign,11,Tile.SAIL);
                    put(-sign,6+i*sign,11,Tile.SAIL);
                }
            }
        }
    }

    boolean passable(Spot p) {
        return p.inside() && at(p.x,-1,p.z)!=null && at(p.x,0,p.z)==null && at(p.x,1,p.z)==null;
    }

    private static final int[][] STEPS = {{1,0},{0,1},{-1,0},{0,-1}};
    /** A bounded four-neighbour walk. Never loads a chunk or moves the actor. */
    static List<Spot> route(Spot from, Spot to, Predicate<Spot> open) {
        if (!from.inside() || !to.inside() || from.equals(to) || !open.test(to)) return List.of();
        var previous = new HashMap<Spot,Spot>();
        var frontier = new ArrayDeque<Spot>();
        previous.put(from,from);
        frontier.add(from);
        while (!frontier.isEmpty()) {
            Spot current = frontier.removeFirst();
            for (int[] step : STEPS) {
                Spot next = current.offset(step[0],step[1]);
                if (!next.inside() || previous.containsKey(next) || !open.test(next)) continue;
                previous.put(next,current);
                if (next.equals(to)) {
                    var path = new ArrayDeque<Spot>();
                    for (Spot p=to; !p.equals(from); p=previous.get(p)) path.addFirst(p);
                    return List.copyOf(path);
                }
                frontier.addLast(next);
            }
        }
        return List.of();
    }
}
