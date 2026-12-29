package com.worldsculpt.server;

import net.minecraft.SharedConstants;
import net.minecraft.commands.arguments.blocks.BlockStateParser;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.NbtIo;
import net.minecraft.nbt.NbtUtils;
import net.minecraft.nbt.Tag;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.StateDefinition;
import net.minecraft.world.level.block.state.properties.Property;
import net.minecraftforge.fml.loading.FMLPaths;

import javax.annotation.Nullable;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.util.Optional;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Pure native Schematic codec using vanilla Mojang NbtIo (zero external dependencies).
 * - Writes standard Sponge Schematic v2 (.schem).
 * - Reads Sponge Schematic v1 / v2 / v3 (.schem) AND Litematica (.litematic) including
 *   multi-region merging, negative sizes, cross-64-bit packed BlockStates, TileEntities, and Entities!
 * - Discovers files automatically in:
 *     1) config/worldsculpt/schematics/
 *     2) schematics/ (standard Litematica folder in game/server root!)
 *     3) config/worldedit/schematics/
 */
public final class SchemCodec {
    private SchemCodec() {}

    public static Path getPrimaryDir() {
        Path dir = FMLPaths.CONFIGDIR.get().resolve("worldsculpt").resolve("schematics");
        try {
            Files.createDirectories(dir);
        } catch (Throwable ignored) {}
        return dir;
    }

    public static Path getLitematicaRootDir() {
        return FMLPaths.GAMEDIR.get().resolve("schematics");
    }

    public static Path getLegacyWeDir() {
        return FMLPaths.CONFIGDIR.get().resolve("worldedit").resolve("schematics");
    }

    public static List<String> listSchematics() {
        Set<String> seen = new LinkedHashSet<>();
        collectSchems(getPrimaryDir().toFile(), seen);
        File litematicaDir = getLitematicaRootDir().toFile();
        if (litematicaDir.isDirectory()) collectSchems(litematicaDir, seen);
        File legacy = getLegacyWeDir().toFile();
        if (legacy.isDirectory()) collectSchems(legacy, seen);

        List<String> names = new ArrayList<>(seen);
        names.sort(String.CASE_INSENSITIVE_ORDER);
        return names;
    }

    private static void collectSchems(File dir, Set<String> out) {
        if (!dir.isDirectory()) return;
        File[] files = dir.listFiles();
        if (files == null) return;
        for (File f : files) {
            if (f.isFile()) {
                String n = f.getName();
                String low = n.toLowerCase(Locale.ROOT);
                if (low.endsWith(".schem") || low.endsWith(".litematic")) {
                    out.add(n);
                }
            }
        }
    }

    public static String sanitizeName(String raw) {
        if (raw == null) return "";
        String s = raw.trim().replaceAll("[\\\\/:*?\"<>|]", "_");
        String low = s.toLowerCase(Locale.ROOT);
        if (low.endsWith(".schem")) s = s.substring(0, s.length() - 6);
        else if (low.endsWith(".litematic")) s = s.substring(0, s.length() - 10);
        return s.trim();
    }

    @Nullable
    public static File resolveExistingFile(String name) {
        if (name == null || name.isEmpty() || name.contains("..") || name.contains("/") || name.contains("\\")) {
            return null;
        }
        File primary = getPrimaryDir().resolve(name).toFile();
        if (primary.isFile()) return primary;
        File lite = getLitematicaRootDir().resolve(name).toFile();
        if (lite.isFile()) return lite;
        File legacy = getLegacyWeDir().resolve(name).toFile();
        if (legacy.isFile()) return legacy;
        return null;
    }

    public static File resolveSaveFile(String cleanName) {
        return getPrimaryDir().resolve(cleanName + ".schem").toFile();
    }

    /**
     * Writes a standard Sponge Schematic v2 file (.schem).
     */
    public static void writeSchem(SculptClipboard cb, File outFile) throws IOException {
        CompoundTag root = new CompoundTag();
        root.putInt("Version", 2);
        root.putInt("DataVersion", SharedConstants.getCurrentVersion().getDataVersion().getVersion());
        root.putShort("Width", (short) cb.sizeX);
        root.putShort("Height", (short) cb.sizeY);
        root.putShort("Length", (short) cb.sizeZ);
        root.putIntArray("Offset", new int[]{0, 0, 0});

        Map<String, Integer> paletteMap = new LinkedHashMap<>();
        ByteArrayOutputStream blockBytes = new ByteArrayOutputStream(cb.sizeX * cb.sizeY * cb.sizeZ);

        // Sponge index order: (y * length + z) * width + x
        for (int y = 0; y < cb.sizeY; y++) {
            for (int z = 0; z < cb.sizeZ; z++) {
                for (int x = 0; x < cb.sizeX; x++) {
                    BlockState st = cb.getBlock(x, y, z);
                    String key = BlockStateParser.serialize(st);
                    Integer idx = paletteMap.get(key);
                    if (idx == null) {
                        idx = paletteMap.size();
                        paletteMap.put(key, idx);
                    }
                    writeVarInt(blockBytes, idx);
                }
            }
        }

        CompoundTag paletteTag = new CompoundTag();
        for (Map.Entry<String, Integer> e : paletteMap.entrySet()) {
            paletteTag.putInt(e.getKey(), e.getValue());
        }
        root.putInt("PaletteMax", paletteMap.size());
        root.put("Palette", paletteTag);
        root.putByteArray("BlockData", blockBytes.toByteArray());

        ListTag beList = new ListTag();
        for (Map.Entry<BlockPos, CompoundTag> e : cb.getBlockEntities().entrySet()) {
            BlockPos p = e.getKey();
            CompoundTag tag = e.getValue().copy();
            tag.putIntArray("Pos", new int[]{p.getX(), p.getY(), p.getZ()});
            if (tag.contains("id", Tag.TAG_STRING)) {
                tag.putString("Id", tag.getString("id"));
            }
            beList.add(tag);
        }
        if (!beList.isEmpty()) {
            root.put("BlockEntities", beList);
        }

        ListTag entities = new ListTag();
        for (SculptClipboard.SavedEntity entity : cb.getEntities()) {
            if (!BlueprintEntities.included(entity.nbt())) continue;
            CompoundTag tag = entity.nbt().copy();
            BlueprintEntities.unlink(tag);
            tag.putString("Id", tag.getString("id"));
            tag.remove("id");
            var position = new ListTag();
            position.add(net.minecraft.nbt.DoubleTag.valueOf(entity.relX()));
            position.add(net.minecraft.nbt.DoubleTag.valueOf(entity.relY()));
            position.add(net.minecraft.nbt.DoubleTag.valueOf(entity.relZ()));
            tag.put("Pos", position);
            entities.add(tag);
        }
        if (!entities.isEmpty()) root.put("Entities", entities);

        if (outFile.getParentFile() != null) {
            outFile.getParentFile().mkdirs();
        }
        NbtIo.writeCompressed(root, outFile);
    }

    /**
     * Reads Sponge Schematic (.schem v1/v2/v3) OR Litematica (.litematic) cleanly into a SculptClipboard.
     */
    public static SculptClipboard readSchem(File file) throws IOException {
        CompoundTag root = NbtIo.readCompressed(file);
        boolean isLitematic = file.getName().toLowerCase(Locale.ROOT).endsWith(".litematic")
                || root.contains("Regions", Tag.TAG_COMPOUND);
        if (isLitematic) {
            return readLitematic(root);
        }
        return readSponge(root);
    }

    /**
     * Pure native Litematica (.litematic) parser:
     * - Supports single and multi-region schematics merged into one clipboard
     * - Correctly handles negative Size components
     * - Decodes Litematica's cross-64-bit packed BlockStates bit-array
     * - Preserves BlockState properties, TileEntities, and Entities
     */
    public static SculptClipboard readLitematic(CompoundTag root) throws IOException {
        if (!root.contains("Regions", Tag.TAG_COMPOUND)) {
            throw new IOException("无效的 .litematic 文件：缺少 Regions 数据");
        }
        CompoundTag regionsTag = root.getCompound("Regions");
        if (regionsTag.isEmpty()) {
            throw new IOException("无效的 .litematic 文件：Regions 为空");
        }

        record ParsedRegion(CompoundTag tag, int minX, int minY, int minZ, int absX, int absY, int absZ) {}
        List<ParsedRegion> regions = new ArrayList<>();

        int gMinX = Integer.MAX_VALUE, gMinY = Integer.MAX_VALUE, gMinZ = Integer.MAX_VALUE;
        int gMaxX = Integer.MIN_VALUE, gMaxY = Integer.MIN_VALUE, gMaxZ = Integer.MIN_VALUE;

        for (String rName : regionsTag.getAllKeys()) {
            CompoundTag r = regionsTag.getCompound(rName);
            CompoundTag posTag = r.getCompound("Position");
            CompoundTag sizeTag = r.getCompound("Size");
            int px = posTag.getInt("x");
            int py = posTag.getInt("y");
            int pz = posTag.getInt("z");
            int sx = sizeTag.getInt("x");
            int sy = sizeTag.getInt("y");
            int sz = sizeTag.getInt("z");
            int absX = Math.abs(sx);
            int absY = Math.abs(sy);
            int absZ = Math.abs(sz);
            if (absX == 0 || absY == 0 || absZ == 0) continue;

            int rMinX = sx < 0 ? (px + sx + 1) : px;
            int rMinY = sy < 0 ? (py + sy + 1) : py;
            int rMinZ = sz < 0 ? (pz + sz + 1) : pz;
            int rMaxX = rMinX + absX - 1;
            int rMaxY = rMinY + absY - 1;
            int rMaxZ = rMinZ + absZ - 1;

            if (rMinX < gMinX) gMinX = rMinX;
            if (rMinY < gMinY) gMinY = rMinY;
            if (rMinZ < gMinZ) gMinZ = rMinZ;
            if (rMaxX > gMaxX) gMaxX = rMaxX;
            if (rMaxY > gMaxY) gMaxY = rMaxY;
            if (rMaxZ > gMaxZ) gMaxZ = rMaxZ;

            regions.add(new ParsedRegion(r, rMinX, rMinY, rMinZ, absX, absY, absZ));
        }

        if (regions.isEmpty()) {
            throw new IOException("该 .litematic 文件没有有效区域尺寸");
        }

        int totalW = gMaxX - gMinX + 1;
        int totalH = gMaxY - gMinY + 1;
        int totalL = gMaxZ - gMinZ + 1;
        long totalVol = (long) totalW * totalH * totalL;
        if (totalVol > SculptClipboard.MAX_CAPTURE_VOLUME) {
            throw new IOException("Litematic 包围盒体积过大 (" + totalW + "×" + totalH + "×" + totalL + " = " + totalVol
                    + " 格，上限 " + SculptClipboard.MAX_CAPTURE_VOLUME + " 格)");
        }

        SculptClipboard cb = new SculptClipboard(totalW, totalH, totalL, BlockPos.ZERO, 0, 0, 0);

        for (ParsedRegion pr : regions) {
            CompoundTag r = pr.tag();
            ListTag paletteList = r.getList("BlockStatePalette", Tag.TAG_COMPOUND);
            if (paletteList.isEmpty()) throw new IOException("Litematic 区域缺少调色板");

            BlockState[] palette = new BlockState[paletteList.size()];
            String[] missingIds = new String[paletteList.size()];
            for (int i = 0; i < paletteList.size(); i++) {
                CompoundTag entry = paletteList.getCompound(i);
                BlockState parsed = parseLitematicPaletteEntry(entry);
                if (parsed != null) {
                    palette[i] = parsed;
                } else {
                    palette[i] = Blocks.AIR.defaultBlockState();
                    String rawName = entry.getString("Name");
                    if (!rawName.isEmpty()) missingIds[i] = rawName;
                }
            }

            long[] blockStates = r.getLongArray("BlockStates");
            int bits = Math.max(2, 32 - Integer.numberOfLeadingZeros(Math.max(1, palette.length - 1)));
            long mask = (1L << bits) - 1L;

            int offX = pr.minX() - gMinX;
            int offY = pr.minY() - gMinY;
            int offZ = pr.minZ() - gMinZ;

            int absX = pr.absX(), absY = pr.absY(), absZ = pr.absZ();
            long layerStride = (long) absX * absZ;

            for (int ly = 0; ly < absY; ly++) {
                long yBase = ly * layerStride;
                for (int lz = 0; lz < absZ; lz++) {
                    long zBase = yBase + (long) lz * absX;
                    for (int lx = 0; lx < absX; lx++) {
                        long idx = zBase + lx;
                        long bitStart = idx * bits;
                        int arrStart = (int) (bitStart >>> 6);
                        int arrEnd = (int) (((idx + 1L) * bits - 1L) >>> 6);
                        int bitOffset = (int) (bitStart & 63L);
                        if (arrStart < 0 || arrEnd >= blockStates.length)
                            throw new IOException("Litematic 方块位数组不完整");

                        int palIdx;
                        if (arrStart == arrEnd) {
                            palIdx = (int) ((blockStates[arrStart] >>> bitOffset) & mask);
                        } else {
                            int endOffset = 64 - bitOffset;
                            palIdx = (int) (((blockStates[arrStart] >>> bitOffset) | (blockStates[arrEnd] << endOffset)) & mask);
                        }

                        if (palIdx < 0 || palIdx >= palette.length)
                            throw new IOException("Litematic 方块索引不在调色板中");
                        if (missingIds[palIdx] != null) {
                            cb.recordMissingBlock(missingIds[palIdx], offX + lx, offY + ly, offZ + lz);
                        } else {
                            BlockState st = palette[palIdx];
                            if (!st.isAir()) {
                                cb.setBlock(offX + lx, offY + ly, offZ + lz, st);
                            }
                        }
                    }
                }
            }

            // TileEntities (coords are relative to this region's min corner)
            if (r.contains("TileEntities", Tag.TAG_LIST)) {
                ListTag teList = r.getList("TileEntities", Tag.TAG_COMPOUND);
                for (int i = 0; i < teList.size(); i++) {
                    CompoundTag te = teList.getCompound(i).copy();
                    int tx = te.getInt("x");
                    int ty = te.getInt("y");
                    int tz = te.getInt("z");
                    cb.putBlockEntity(offX + tx, offY + ty, offZ + tz, te);
                }
            }

            // Entities (Pos is relative to this region's min corner)
            if (r.contains("Entities", Tag.TAG_LIST)) {
                ListTag entList = r.getList("Entities", Tag.TAG_COMPOUND);
                int scanLimit = Math.min(entList.size(), 65536);
                for (int i = 0; i < scanLimit; i++) {
                    CompoundTag ent = entList.getCompound(i).copy();
                    ListTag posList = ent.getList("Pos", Tag.TAG_DOUBLE);
                    if (posList.size() == 3) {
                        double ex = offX + posList.getDouble(0);
                        double ey = offY + posList.getDouble(1);
                        double ez = offZ + posList.getDouble(2);
                        ent.remove("UUID");
                        cb.addEntity(new SculptClipboard.SavedEntity(ex, ey, ez, ent));
                    }
                }
                if (entList.size() > scanLimit) {
                    cb.recordTruncatedEntities(entList.size() - scanLimit);
                }
            }
        }

        return cb;
    }

    private static final Map<String, String> CROSS_VERSION_RENAMES = Map.of(
            "minecraft:short_grass", "minecraft:grass",
            "minecraft:potted_short_grass", "minecraft:potted_fern",
            "minecraft:short_dry_grass", "minecraft:dead_bush",
            "minecraft:tall_dry_grass", "minecraft:dead_bush"
    );

    private static String extractBaseBlockId(String rawSpec) {
        if (rawSpec == null) return "";
        int bracket = rawSpec.indexOf('[');
        String base = (bracket >= 0 ? rawSpec.substring(0, bracket) : rawSpec).trim();
        if (!base.isEmpty() && !base.contains(":")) base = "minecraft:" + base;
        return base;
    }

    /**
     * Lenient cross-version block parser:
     * 1. Maps common 1.20.3+/1.21 renamed vanilla block IDs (e.g. short_grass -> grass).
     * 2. If the base block exists in 1.20.1, applies every valid property and silently drops unknown future properties.
     * 3. Returns {@code null} ONLY if the base block ID truly does not exist in 1.20.1 (so caller can record it as missing).
     */
    @Nullable
    public static BlockState parseBlockSpecLenient(String rawSpec) {
        if (rawSpec == null || rawSpec.isEmpty()) return Blocks.AIR.defaultBlockState();
        String trimmed = rawSpec.trim();
        int bracket = trimmed.indexOf('[');
        String baseId = (bracket >= 0 ? trimmed.substring(0, bracket) : trimmed).trim();
        if (baseId.isEmpty()) return Blocks.AIR.defaultBlockState();
        if (!baseId.contains(":")) baseId = "minecraft:" + baseId;
        baseId = CROSS_VERSION_RENAMES.getOrDefault(baseId, baseId);

        ResourceLocation rl = ResourceLocation.tryParse(baseId);
        if (rl == null || !BuiltInRegistries.BLOCK.containsKey(rl)) {
            return null; // Missing/unsupported block!
        }

        String propsPart = (bracket >= 0 && trimmed.endsWith("]"))
                ? trimmed.substring(bracket + 1, trimmed.length() - 1) : "";
        String normalizedSpec = propsPart.isEmpty() ? baseId : (baseId + "[" + propsPart + "]");
        try {
            return SculptPattern.parseSingleBlockState(normalizedSpec);
        } catch (Throwable ignored) {}

        // Lenient fallback: start from defaultBlockState() and apply each valid 1.20.1 property, ignoring future props
        Block block = BuiltInRegistries.BLOCK.get(rl);
        BlockState state = block.defaultBlockState();
        if (!propsPart.isEmpty()) {
            StateDefinition<Block, BlockState> def = block.getStateDefinition();
            for (String pair : propsPart.split(",")) {
                int eq = pair.indexOf('=');
                if (eq <= 0 || eq >= pair.length() - 1) continue;
                String key = pair.substring(0, eq).trim();
                String val = pair.substring(eq + 1).trim();
                Property<?> prop = def.getProperty(key);
                if (prop != null) {
                    state = applyPropertyValue(state, prop, val);
                }
            }
        }
        return state;
    }

    private static <T extends Comparable<T>> BlockState applyPropertyValue(BlockState state, Property<T> prop, String val) {
        Optional<T> parsed = prop.getValue(val);
        return parsed.map(t -> state.setValue(prop, t)).orElse(state);
    }

    @Nullable
    private static BlockState parseLitematicPaletteEntry(CompoundTag entry) {
        String name = entry.getString("Name");
        if (name.isEmpty()) return Blocks.AIR.defaultBlockState();
        String mappedName = CROSS_VERSION_RENAMES.getOrDefault(name, name);
        ResourceLocation rl = ResourceLocation.tryParse(mappedName);
        if (rl == null || !BuiltInRegistries.BLOCK.containsKey(rl)) {
            return null; // Missing/unsupported block!
        }

        CompoundTag workingEntry = entry;
        if (!mappedName.equals(name)) {
            workingEntry = entry.copy();
            workingEntry.putString("Name", mappedName);
        }
        try {
            BlockState st = NbtUtils.readBlockState(BuiltInRegistries.BLOCK.asLookup(), workingEntry);
            if (st != null) return st;
        } catch (Throwable ignored) {}

        StringBuilder sb = new StringBuilder(mappedName);
        if (entry.contains("Properties", Tag.TAG_COMPOUND)) {
            CompoundTag props = entry.getCompound("Properties");
            if (!props.isEmpty()) {
                sb.append('[');
                boolean first = true;
                for (String k : props.getAllKeys()) {
                    if (!first) sb.append(',');
                    sb.append(k).append('=').append(props.getString(k));
                    first = false;
                }
                sb.append(']');
            }
        }
        return parseBlockSpecLenient(sb.toString());
    }

    private static SculptClipboard readSponge(CompoundTag root) throws IOException {
        if (root.contains("Schematic", Tag.TAG_COMPOUND)) {
            root = root.getCompound("Schematic");
        }

        int version = root.contains("Version", Tag.TAG_INT) ? root.getInt("Version") : 2;
        int width = Short.toUnsignedInt(root.getShort("Width"));
        int height = Short.toUnsignedInt(root.getShort("Height"));
        int length = Short.toUnsignedInt(root.getShort("Length"));
        if (width <= 0 || height <= 0 || length <= 0) {
            throw new IOException("蓝图尺寸无效 (" + width + "x" + height + "x" + length + ")");
        }
        long total = (long) width * height * length;
        if (total > SculptClipboard.MAX_CAPTURE_VOLUME) {
            throw new IOException("蓝图体积过大（超过 " + SculptClipboard.MAX_CAPTURE_VOLUME + " 格上限）");
        }

        CompoundTag paletteTag;
        byte[] blockData;
        ListTag beList;

        if (version >= 3 && root.contains("Blocks", Tag.TAG_COMPOUND)) {
            CompoundTag blocksTag = root.getCompound("Blocks");
            paletteTag = blocksTag.getCompound("Palette");
            blockData = blocksTag.getByteArray("Data");
            beList = blocksTag.getList("BlockEntities", Tag.TAG_COMPOUND);
        } else {
            paletteTag = root.getCompound("Palette");
            blockData = root.getByteArray("BlockData");
            beList = root.contains("BlockEntities", Tag.TAG_LIST)
                    ? root.getList("BlockEntities", Tag.TAG_COMPOUND)
                    : root.getList("TileEntities", Tag.TAG_COMPOUND);
        }

        if (blockData.length < total) throw new IOException("蓝图方块数据不完整");
        int paletteSize = paletteTag.getAllKeys().size();
        if (paletteSize == 0) throw new IOException("蓝图缺少调色板");
        // Dense IDs use direct indexing. Sparse external IDs must not determine allocation size.
        boolean dense = true;
        for (String key : paletteTag.getAllKeys()) {
            int id = paletteTag.getInt(key);
            if (!paletteTag.contains(key, Tag.TAG_INT) || id < 0)
                throw new IOException("蓝图调色板编号无效");
            if (id >= paletteSize) dense = false;
        }
        Map<Integer, Integer> remap = dense ? null : new LinkedHashMap<>();
        BlockState[] paletteArr = new BlockState[paletteSize];
        String[] missingIds = new String[paletteSize];
        for (String key : paletteTag.getAllKeys()) {
            int rawId = paletteTag.getInt(key);
            int id = remap == null ? rawId : remap.size();
            if (paletteArr[id] != null || (remap != null && remap.putIfAbsent(rawId, id) != null))
                throw new IOException("蓝图调色板编号重复");
            BlockState parsed = parseBlockSpecLenient(key);
            if (parsed != null) {
                paletteArr[id] = parsed;
            } else {
                paletteArr[id] = Blocks.AIR.defaultBlockState();
                String baseId = extractBaseBlockId(key);
                if (!baseId.isEmpty()) missingIds[id] = baseId;
            }
        }

        SculptClipboard cb = new SculptClipboard(width, height, length, BlockPos.ZERO, 0, 0, 0);

        int cursor = 0;
        int cell = 0;
        int totalCells = width * height * length;
        while (cell < totalCells) {
            int value = 0;
            int shift = 0;
            while (true) {
                if (cursor >= blockData.length) throw new IOException("蓝图方块数据不完整");
                int b = blockData[cursor++] & 0xFF;
                if (shift == 28 && (b & 0xF8) != 0) throw new IOException("蓝图方块编号超出范围");
                value |= (b & 0x7F) << shift;
                if ((b & 0x80) == 0) break;
                shift += 7;
            }
            if (remap != null) value = remap.getOrDefault(value, -1);
            if (value < 0 || value >= paletteArr.length)
                throw new IOException("蓝图方块编号不在调色板中");
            int y = cell / (width * length);
            int rem = cell % (width * length);
            int z = rem / width;
            int x = rem % width;
            if (missingIds[value] != null) {
                cb.recordMissingBlock(missingIds[value], x, y, z);
            } else {
                cb.setBlock(x, y, z, paletteArr[value]);
            }
            cell++;
        }
        if (cursor != blockData.length) throw new IOException("蓝图方块数据超过声明体积");

        for (int i = 0; i < beList.size(); i++) {
            CompoundTag rawBe = beList.getCompound(i);
            int[] posArr = rawBe.getIntArray("Pos");
            if (posArr.length != 3 || !cb.inBounds(posArr[0],posArr[1],posArr[2]))
                throw new IOException("方块实体坐标无效");
            if (cb.getBlockEntity(posArr[0],posArr[1],posArr[2])!=null)
                throw new IOException("方块实体坐标重复");
            CompoundTag data = (version >= 3 && rawBe.contains("Data", Tag.TAG_COMPOUND))
                    ? rawBe.getCompound("Data").copy()
                    : rawBe.copy();
            if (rawBe.contains("Id", Tag.TAG_STRING) && data.contains("id", Tag.TAG_STRING)
                    && !java.util.Objects.equals(ResourceLocation.tryParse(rawBe.getString("Id")), ResourceLocation.tryParse(data.getString("id"))))
                throw new IOException("方块实体类型冲突");
            if (rawBe.contains("Id", Tag.TAG_STRING) && !data.contains("id", Tag.TAG_STRING)) {
                data.putString("id", rawBe.getString("Id"));
            }
            data.remove("Pos");
            data.remove("Id");
            cb.putBlockEntity(posArr[0], posArr[1], posArr[2], data);
        }

        var entities = root.getList("Entities", Tag.TAG_COMPOUND);
        int maxScan = Math.min(entities.size(), 65536);
        for (int i = 0; i < maxScan; i++) {
            var raw = entities.getCompound(i);
            ListTag pos = raw.getList("Pos", Tag.TAG_DOUBLE);
            if (pos.size() != 3) continue;
            var tag = version >= 3 && raw.contains("Data", Tag.TAG_COMPOUND) ? raw.getCompound("Data").copy() : raw.copy();
            if (raw.contains("Id", Tag.TAG_STRING)) tag.putString("id", raw.getString("Id"));
            tag.remove("Id");
            tag.remove("Pos");
            cb.addEntity(new SculptClipboard.SavedEntity(pos.getDouble(0), pos.getDouble(1), pos.getDouble(2), tag));
        }
        if (entities.size() > maxScan) {
            cb.recordTruncatedEntities(entities.size() - maxScan);
        }
        return cb;
    }

    private static void writeVarInt(ByteArrayOutputStream out, int value) {
        int v = value;
        while ((v & ~0x7F) != 0) {
            out.write((v & 0x7F) | 0x80);
            v >>>= 7;
        }
        out.write(v);
    }
}
