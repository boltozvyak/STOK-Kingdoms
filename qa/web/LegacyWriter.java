import java.nio.file.Path;
import java.util.Map;
import java.util.Set;

/** Run separately with the pinned pre-fix Relocation, never as part of the live suite. */
public final class LegacyWriter {
    public static void main(String[] args) throws Exception {
        Path path = Path.of(args[0]);
        var m = new Relocation.Move("M28","T28","B.npc.28","house_b_08/0","house_a_02/0");
        Relocation.create(path, Map.of(m.npc(),m.from()), Set.of(m.from(),m.to()), Set.of("E1"));
        for (var action : new Relocation.Action[]{Relocation.Action.BOOK, Relocation.Action.RESERVE,
                Relocation.Action.PLACE, Relocation.Action.EXIT}) {
            String where = action == Relocation.Action.BOOK ? "" : "E1";
            int revision = action == Relocation.Action.BOOK || action == Relocation.Action.RESERVE ? 0 : 1;
            if (!Relocation.commit(path, new Relocation.Event(action,m,where,revision)))
                throw new AssertionError("Legacy writer required: " + action);
        }
    }
}
