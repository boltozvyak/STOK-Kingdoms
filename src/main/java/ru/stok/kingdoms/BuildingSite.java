package ru.stok.kingdoms;

import java.util.*;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.LeavesBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.AABB;
import static ru.stok.kingdoms.DemoLayout.*;

/** Server thread only. No chunk tickets, excavation, commands or worldgen. */
final class BuildingSite {
    private static final Set<Block> SOIL = Set.of(Blocks.GRASS_BLOCK, Blocks.DIRT, Blocks.STONE,
            Blocks.COARSE_DIRT, Blocks.SAND, Blocks.PODZOL, Blocks.GRAVEL, Blocks.SNOW_BLOCK,
            Blocks.DEEPSLATE, Blocks.MOSS_BLOCK);
    private final ServerLevel level;
    private final Anchor anchor;
    private final BlockPos base;

    BuildingSite(ServerLevel level, Anchor anchor) {
        this.level = level;
        this.anchor = anchor;
        base = new BlockPos(anchor.x(), anchor.y(), anchor.z());
    }

    private static BlockState state(Tile tile) {
        if (tile == Tile.LEAVES) return Blocks.OAK_LEAVES.defaultBlockState().setValue(LeavesBlock.PERSISTENT, true);
        Block block = switch (tile) {
            case GRASS -> Blocks.MOSS_BLOCK;
            case ROAD -> Blocks.OAK_PLANKS;
            case EDGE -> Blocks.MOSSY_STONE_BRICKS;
            case PLANK -> Blocks.SPRUCE_PLANKS;
            case POST -> Blocks.STRIPPED_SPRUCE_LOG;
            case BEAM -> Blocks.DARK_OAK_WOOD;
            case LIME -> Blocks.WHITE_TERRACOTTA;
            case WINDOW -> Blocks.LIGHT_BLUE_STAINED_GLASS;
            case LAMP -> Blocks.OCHRE_FROGLIGHT;
            case SLATE -> Blocks.DEEPSLATE_TILES;
            case BRICK -> Blocks.BRICKS;
            case COPPER -> Blocks.WAXED_OXIDIZED_CUT_COPPER;
            case BED -> Blocks.RED_WOOL;
            case PILLOW, SAIL -> Blocks.WHITE_WOOL;
            case CRATE -> Blocks.STRIPPED_OAK_WOOD;
            case BOOKS -> Blocks.BOOKSHELF;
            case SACK -> Blocks.HAY_BLOCK;
            case STONE -> Blocks.COBBLESTONE;
            case ORE -> Blocks.TUFF;
            case SHAFT -> Blocks.CHISELED_STONE_BRICKS;
            case TRIM -> Blocks.SPRUCE_WOOD;
            default -> throw new IllegalArgumentException("tile " + tile);
        };
        return block.defaultBlockState();
    }

    boolean ready(boolean needEntities) {
        for (int x=(base.getX()+MIN_X)>>4;x<=(base.getX()+MAX_X)>>4;x++) {
            for (int z=(base.getZ()+MIN_Z)>>4;z<=(base.getZ()+MAX_Z)>>4;z++) {
                if (level.getChunkSource().getChunkNow(x,z)==null) return false;
                if (needEntities && (!level.areEntitiesLoaded(ChunkPos.asLong(x,z))
                        || !level.isPositionEntityTicking(new BlockPos(x*16, base.getY(),z*16)))) return false;
            }
        }
        return true;
    }

    String check(boolean resume) {
        if (anchor.y()-2 < level.getMinBuildHeight() || anchor.y()+TOP >= level.getMaxBuildHeight())
            return "Площадка выходит за пределы высоты мира.";
        var min = base.offset(MIN_X,-1,MIN_Z);
        var max = base.offset(MAX_X,TOP,MAX_Z);
        if (!level.getWorldBorder().isWithinBounds(min) || !level.getWorldBorder().isWithinBounds(max))
            return "Площадка пересекает границу мира.";
        if (!ready(true)) return "Не все чанки площадки активны. Подойдите ближе.";
        if (!level.getEntities((net.minecraft.world.entity.Entity)null, new AABB(min.getX(),min.getY(),min.getZ(),
                max.getX()+1,max.getY()+1,max.getZ()+1), entity -> !entity.isSpectator()).isEmpty())
            return "В зоне строительства есть сущности. Освободите площадку.";
        for (int x=MIN_X;x<=MAX_X;x++) for (int z=MIN_Z;z<=MAX_Z;z++) {
            BlockPos soil = base.offset(x,-2,z);
            BlockState ground = level.getBlockState(soil);
            if (!ground.getFluidState().isEmpty() || !SOIL.contains(ground.getBlock()) || ground.hasBlockEntity())
                return "Нужна ровная сухая почва. Проверьте " + soil.toShortString();
            for (int y=-1;y<=TOP;y++) {
                BlockPos pos = base.offset(x,y,z);
                BlockState existing = level.getBlockState(pos);
                if (!existing.getFluidState().isEmpty()) return "Жидкость на площадке " + pos.toShortString();
                if (existing.isAir() && !existing.hasBlockEntity()) continue;
                Tile wanted = INSTANCE.at(x,y,z);
                if (resume && wanted!=null && existing.equals(state(wanted))) continue;
                return "Проход или стройплощадка заняты в " + pos.toShortString();
            }
        }
        return null;
    }

    // Only after a durable BUILDING checkpoint. Recheck both the volume and each write.
    String build() {
        String error = check(true);
        if (error!=null) return error;
        for (var piece : INSTANCE.ordered) {
            Cell cell = piece.getKey();
            BlockPos pos = base.offset(cell.x(),cell.y(),cell.z());
            BlockState want = state(piece.getValue());
            BlockState existing = level.getBlockState(pos);
            if (existing.equals(want)) continue;
            if (!existing.isAir() || !existing.getFluidState().isEmpty() || existing.hasBlockEntity()
                    || !level.setBlock(pos,want,Block.UPDATE_CLIENTS) || !level.getBlockState(pos).equals(want))
                return "Остановка строительства в " + pos.toShortString() + ". Повторите create после проверки.";
        }
        return null;
    }

    BlockPos position(Spot point) { return base.offset(point.x(),0,point.z()); }
    Spot relative(BlockPos pos) { return new Spot(pos.getX()-base.getX(),pos.getZ()-base.getZ()); }

    boolean open(Spot point) {
        if (!point.inside()) return false;
        BlockPos pos = position(point);
        if (level.getChunkSource().getChunkNow(pos.getX()>>4,pos.getZ()>>4)==null || !level.getWorldBorder().isWithinBounds(pos)) return false;
        BlockState below = level.getBlockState(pos.below());
        if (!below.isCollisionShapeFullBlock(level,pos.below()) || !below.getFluidState().isEmpty()) return false;
        return level.getBlockState(pos).isAir() && level.getBlockState(pos.above()).isAir();
    }
}
