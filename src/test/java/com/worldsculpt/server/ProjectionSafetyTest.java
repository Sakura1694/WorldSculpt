package com.worldsculpt.server;

import com.worldsculpt.common.ProjectionList;
import net.minecraft.core.BlockPos;
import net.minecraft.nbt.*;
import net.minecraft.world.level.block.Blocks;

import java.io.*;
import java.nio.file.Files;
import java.util.List;

final class ProjectionSafetyTest {
    private static void check(boolean ok) {
        if (!ok) throw new AssertionError("projection regression");
    }

    private static ProjectionList read(byte[] data) throws IOException {
        return ProjectionList.read(new DataInputStream(new ByteArrayInputStream(data)));
    }

    static void run() throws Exception {
        var original = new ProjectionList(List.of(
                new ProjectionList.Row(0, "minecraft:chest @ 0,0,0", List.of("槽 7 minecraft:diamond ×17"))), false);
        var out = new ByteArrayOutputStream();
        original.write(new DataOutputStream(out));
        check(original.equals(read(out.toByteArray())));
        check(read(new byte[0]).rows().isEmpty());
        for (var bad : List.of(new byte[]{2}, new byte[]{1,0,0,1,0,0}, new byte[]{1,0,-1,-1,-1,-1},
                java.util.Arrays.copyOf(out.toByteArray(),out.size()-1))) {
            try { read(bad); throw new AssertionError("bad appendix accepted"); }
            catch (IOException expected) {}
        }

        var c = new SculptClipboard(1,1,1,BlockPos.ZERO,0,0,0);
        c.setBlock(0,0,0,Blocks.CHEST.defaultBlockState());
        var t = new CompoundTag();
        t.putString("id","minecraft:chest");
        t.putString("LootTable","minecraft:chests/simple_dungeon");
        c.putBlockEntity(0,0,0,t);
        check(c.projectionCopy().getBlockEntities().isEmpty());
        check(ProjectionInventory.summarize(c.projectionCopy()).rows().isEmpty());
        check(BlueprintPlacement.hasInventoryData(t));
        check(BlueprintEntities.yaw(45,0,true,false)==-45);
        check(BlueprintEntities.yaw(45,1,false,true)==45);
        var file = Files.createTempFile("ws-test-", ".schem");
        try {
            CompoundTag root = new CompoundTag();
            root.putShort("Width",(short)2);root.putShort("Length",(short)1);root.putShort("Height",(short)1);
            var palette = new CompoundTag();
            palette.putInt("minecraft:air",0);
            root.put("Palette",palette);
            for(byte[] invalid : List.of(new byte[]{0},new byte[]{0,(byte)128},new byte[]{0,0,0},
                    new byte[]{0,1})) {
                root.putByteArray("BlockData",invalid);
                NbtIo.writeCompressed(root,file.toFile());
                try { SchemCodec.readSchem(file.toFile()); throw new AssertionError("corrupt stream accepted"); }
                catch(IOException expected) {}
            }
            root.putByteArray("BlockData",new byte[]{0,0});
            palette.remove("minecraft:air");
            palette.putInt("minecraft:chest",0);
            CompoundTag chest = new CompoundTag();
            chest.putString("Id","minecraft:chest");
            chest.putIntArray("Pos",new int[]{1,0,0});
            for (String scenario : List.of("valid","conflict","duplicate","outside")) {
                CompoundTag entry = chest.copy();
                ListTag entries = new ListTag();
                entries.add(entry);
                switch(scenario) {
                    case "conflict" -> entry.putString("id","minecraft:hopper");
                    case "duplicate" -> entries.add(entry.copy());
                    case "outside" -> entry.putIntArray("Pos",new int[]{2,0,0});
                }
                root.put("BlockEntities",entries);
                NbtIo.writeCompressed(root,file.toFile());
                if (scenario.equals("valid")) {
                    check(SchemCodec.readSchem(file.toFile()).getBlockEntity(1,0,0)!=null);
                } else {
                    try { SchemCodec.readSchem(file.toFile()); throw new AssertionError(scenario+" accepted"); }
                    catch(IOException expected) {}
                }
            }
            System.out.println("PASS valid, conflicting, duplicate and out-of-bounds container entries");
        } finally { Files.deleteIfExists(file); }
        System.out.println("PASS projection summary compatibility, bounds, privacy, mirrored yaw and damaged Sponge input");
    }
}
