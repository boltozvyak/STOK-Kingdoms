package ru.stok.kingdoms.core;

import java.io.*;
import java.nio.file.Path;
import java.util.Map;

/** The only game-facing interface to the single-mine warehouse. No player key. */
public final class MineLedger {
    private static final String SOURCE = "mine_a";
    private MineLedger() {}

    /** Freeze every rate for recovery even if a later build changes production.csv. */
    public record Profile(int level, int logs, int blocks, int common, int rare,
                          int diamond, int netherite, int costTenths) {
        public Profile {
            new Production.Level(level,logs,blocks,common,rare,diamond,netherite,costTenths);
        }
        private Production.Level rates() {
            return new Production.Level(level,logs,blocks,common,rare,diamond,netherite,costTenths);
        }

        public static Profile starting() throws IOException {
            var r = Production.load(Path.of("data/production.csv")).getFirst();
            return new Profile(r.level(),r.logs(),r.blocks(),r.common(),r.rare(),r.diamond(),r.netherite(),r.costTenths());
        }

        public void write(DataOutput out) throws IOException {
            out.writeInt(level); out.writeInt(logs); out.writeInt(blocks); out.writeInt(common);
            out.writeInt(rare); out.writeInt(diamond); out.writeInt(netherite); out.writeInt(costTenths);
        }

        public static Profile read(DataInput in) throws IOException {
            return new Profile(in.readInt(),in.readInt(),in.readInt(),in.readInt(),
                    in.readInt(),in.readInt(),in.readInt(),in.readInt());
        }
    }

    public record Stock(long shifts, int stone, int common, int rare, int diamonds, int debris) {
        public int ore() { return common + rare + diamonds + debris; }
    }

    public static void create(Path file) throws IOException {
        Settlement.create(file, 0, 256);
    }

    public static Stock inspect(Path file, long seed) throws IOException {
        Warehouse.Snapshot snapshot = Warehouse.open(file).snapshot();
        Map<String,Integer> goods = snapshot.available();
        long count = 0;
        for (var receipt : snapshot.receipts().entrySet()) {
            var transfer = receipt.getValue();
            if (transfer.action() != Warehouse.Action.SHIFT) continue;
            if (!receipt.getKey().equals("@mine/" + SOURCE + "/" + count)
                    || !transfer.item().startsWith(seed + "|"))
                throw new IOException("Unexpected mine, seed or shift sequence");
            count++;
        }
        return new Stock(count, goods.getOrDefault(Settlement.STONE,0), goods.getOrDefault(Settlement.COMMON,0),
                goods.getOrDefault(Settlement.RARE,0), goods.getOrDefault(Settlement.DIAMOND,0),
                goods.getOrDefault(Settlement.NETHERITE,0));
    }

    public static Stock finish(Path file, long seed, long serial, Profile profile) throws IOException {
        // Settlement.mine already serializes requests with Warehouse.submit and verifies replays.
        Settlement.mine(file, SOURCE, seed, profile.rates(), serial, false);
        Stock stock = inspect(file, seed);
        if (stock.shifts() != serial + 1) throw new IOException("Mine receipt count differs from village");
        return stock;
    }
}
