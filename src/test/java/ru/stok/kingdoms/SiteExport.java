package ru.stok.kingdoms;

import java.io.IOException;
import java.nio.file.*;
import java.util.ArrayList;

/** Contract fixture for WEB. Rebuild with gradlew exportEntrances. */
public final class SiteExport {
    static String csv(DemoLayout.Anchor origin) {
        var lines=new ArrayList<String>();
        lines.add("id,x,y,z,capacity");
        for (var site:origin.sites()) {
            var at=new DemoLayout.Spot(site.x()-origin.x(),site.z()-origin.z());
            if (!DemoLayout.INSTANCE.passable(at)) throw new IllegalStateException("blocked entrance: "+site.id());
            lines.add(site.id()+","+site.x()+","+site.y()+","+site.z()+","+site.capacity());
        }
        return String.join("\n",lines)+"\n";
    }
    public static void main(String[] args) throws IOException {
        Path output=Path.of(args[0]);
        Files.createDirectories(output.toAbsolutePath().getParent());
        Files.writeString(output,csv(new DemoLayout.Anchor(6,-59,0)));
    }
}
