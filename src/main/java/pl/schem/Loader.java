package pl.schem;

import java.nio.file.Path;
import java.util.*;
import net.minecraft.commands.arguments.blocks.BlockStateParser;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.nbt.*;
import net.minecraft.world.level.block.state.BlockState;

public class Loader {
    public record Entry(BlockPos pos, BlockState state) {}

    public static List<Entry> load(Path file) throws Exception {
        CompoundTag root = NbtIo.readCompressed(file, NbtAccounter.unlimitedHeap());
        String n = file.getFileName().toString().toLowerCase(Locale.ROOT);
        List<Entry> out = new ArrayList<>();
        if (n.endsWith(".litematic")) litematic(root, out);
        else if (n.endsWith(".schem")) sponge(root, out);
        else if (n.endsWith(".nbt")) structure(root, out);
        else throw new IllegalArgumentException("Obslugiwane: .litematic .schem .nbt");
        out.removeIf(e -> e.state().isAir());
        if (out.isEmpty()) throw new IllegalStateException("Schemat jest pusty");
        int x = Integer.MAX_VALUE, y = x, z = x;
        for (Entry e : out) {
            x = Math.min(x, e.pos().getX());
            y = Math.min(y, e.pos().getY());
            z = Math.min(z, e.pos().getZ());
        }
        BlockPos min = new BlockPos(x, y, z);
        out.replaceAll(e -> new Entry(e.pos().subtract(min), e.state()));
        out.sort(Comparator.comparingInt((Entry e) -> e.pos().getY())
                .thenComparingInt(e -> e.pos().getZ()).thenComparingInt(e -> e.pos().getX()));
        return out;
    }

    private static BlockState parse(String s) throws Exception {
        return BlockStateParser.parseForBlock(BuiltInRegistries.BLOCK, s, false).blockState();
    }

    private static BlockState fromTag(CompoundTag t) throws Exception {
        StringBuilder s = new StringBuilder(t.getStringOr("Name", "minecraft:air"));
        CompoundTag p = t.getCompoundOrEmpty("Properties");
        if (!p.keySet().isEmpty()) {
            StringJoiner j = new StringJoiner(",", "[", "]");
            for (String k : p.keySet()) j.add(k + "=" + p.getStringOr(k, ""));
            s.append(j);
        }
        return parse(s.toString());
    }

    private static void litematic(CompoundTag root, List<Entry> out) throws Exception {
        CompoundTag regions = root.getCompoundOrEmpty("Regions");
        for (String name : regions.keySet()) {
            CompoundTag r = regions.getCompoundOrEmpty(name);
            CompoundTag pos = r.getCompoundOrEmpty("Position"), size = r.getCompoundOrEmpty("Size");
            int[] o = new int[3], d = new int[3];
            String[] axis = {"x", "y", "z"};
            for (int i = 0; i < 3; i++) {
                int s = size.getIntOr(axis[i], 0);
                d[i] = Math.abs(s);
                o[i] = pos.getIntOr(axis[i], 0) + (s < 0 ? s + 1 : 0);
            }
            ListTag pl = r.getListOrEmpty("BlockStatePalette");
            List<BlockState> palette = new ArrayList<>();
            for (int i = 0; i < pl.size(); i++) palette.add(fromTag(pl.getCompoundOrEmpty(i)));
            long[] data = r.getLongArray("BlockStates").orElseThrow();
            int bits = Math.max(2, 32 - Integer.numberOfLeadingZeros(palette.size() - 1));
            long volume = (long) d[0] * d[1] * d[2];
            if (volume > 4_000_000) throw new IllegalStateException("Schemat za duzy");
            for (int i = 0; i < volume; i++) {
                long bit = (long) i * bits;
                int w = (int) (bit >>> 6), off = (int) (bit & 63);
                long v = data[w] >>> off;
                if (off + bits > 64) v |= data[w + 1] << (64 - off);
                BlockState st = palette.get((int) (v & ((1L << bits) - 1)));
                if (st.isAir()) continue;
                out.add(new Entry(new BlockPos(o[0] + i % d[0], o[1] + i / (d[0] * d[2]),
                        o[2] + (i / d[0]) % d[2]), st));
            }
        }
    }

    private static void sponge(CompoundTag root, List<Entry> out) throws Exception {
        CompoundTag s = root.keySet().contains("Schematic") ? root.getCompoundOrEmpty("Schematic") : root;
        boolean v3 = s.keySet().contains("Blocks");
        CompoundTag blocks = v3 ? s.getCompoundOrEmpty("Blocks") : s;
        CompoundTag pt = blocks.getCompoundOrEmpty("Palette");
        Map<Integer, BlockState> palette = new HashMap<>();
        for (String k : pt.keySet()) palette.put(pt.getIntOr(k, 0), parse(k));
        byte[] data = blocks.getByteArray(v3 ? "Data" : "BlockData").orElseThrow();
        int w = s.getShortOr("Width", (short) 0) & 0xFFFF;
        int l = s.getShortOr("Length", (short) 0) & 0xFFFF;
        for (int i = 0, idx = 0; i < data.length; idx++) {
            int value = 0, shift = 0, b;
            do {
                b = data[i++];
                value |= (b & 127) << shift;
                shift += 7;
            } while ((b & 128) != 0);
            out.add(new Entry(new BlockPos(idx % w, idx / (w * l), (idx / w) % l), palette.get(value)));
        }
    }

    private static void structure(CompoundTag root, List<Entry> out) throws Exception {
        ListTag pl = root.getListOrEmpty("palette");
        if (pl.isEmpty()) pl = root.getListOrEmpty("palettes").getListOrEmpty(0);
        List<BlockState> palette = new ArrayList<>();
        for (int i = 0; i < pl.size(); i++) palette.add(fromTag(pl.getCompoundOrEmpty(i)));
        ListTag blocks = root.getListOrEmpty("blocks");
        for (int i = 0; i < blocks.size(); i++) {
            CompoundTag b = blocks.getCompoundOrEmpty(i);
            ListTag p = b.getListOrEmpty("pos");
            out.add(new Entry(new BlockPos(p.getIntOr(0, 0), p.getIntOr(1, 0), p.getIntOr(2, 0)),
                    palette.get(b.getIntOr("state", 0))));
        }
    }
}
