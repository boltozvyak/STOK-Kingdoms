package ru.stok.kingdoms;

import java.util.*;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;
import static ru.stok.kingdoms.DemoLayout.*;

class LayoutTest {
    @Test void allEntrancesAndTargetsAccessible() {
        var origin = new Anchor(0,80,0);
        assertEquals(ResidentsContractTest.SITES,origin.sites());
        var moved = new Anchor(-132,-58,1000);
        for (int i=0;i<6;i++) {
            var a=origin.sites().get(i);
            var b=moved.sites().get(i);
            assertEquals(a.x()-132,b.x());
            assertEquals(a.y()-138,b.y());
            assertEquals(a.z()+1000,b.z());
            assertTrue(INSTANCE.passable(new Spot(a.x(),a.z())),a.id());
        }
        Set<Spot> places = new HashSet<>();
        for (int i=0;i<5;i++) {
            Spot home=destination(i,false), work=destination(i,true);
            assertTrue(places.add(home) && places.add(work));
            for (boolean returning : List.of(false,true)) {
                Spot previous=returning?work:home, target=returning?home:work;
                var path=route(previous,target,INSTANCE::passable);
                assertFalse(path.isEmpty());
                for (Spot next:path) {
                    assertEquals(1,Math.abs(previous.x()-next.x())+Math.abs(previous.z()-next.z()));
                    assertTrue(INSTANCE.passable(next));
                    previous=next;
                }
                assertEquals(target,previous);
            }
        }
    }

    @Test void noTeleportThroughWall() {
        Spot home=destination(0,false), mine=destination(0,true);
        var direct=route(home,mine,INSTANCE::passable);
        var closed=direct.get(direct.size()/2);
        var alternate=route(home,mine,p -> !p.equals(closed) && INSTANCE.passable(p));
        assertFalse(alternate.isEmpty());
        assertFalse(alternate.contains(closed));
        assertTrue(route(home,mine,p -> p.x()!=17 && INSTANCE.passable(p)).isEmpty());
        assertTrue(route(new Spot(500,0),mine,INSTANCE::passable).isEmpty());
    }
}
