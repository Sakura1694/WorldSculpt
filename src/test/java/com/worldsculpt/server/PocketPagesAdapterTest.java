package com.worldsculpt.server;

import net.minecraft.SharedConstants;
import net.minecraft.core.BlockPos;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.server.Bootstrap;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.Level;
import sun.misc.Unsafe;

import java.io.File;
import java.lang.reflect.Field;
import java.net.URL;
import java.net.URLClassLoader;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.function.Consumer;
import java.util.function.Predicate;

/**
 * Automated verification test for WorldSculpt's optional PocketPages 3.1.0+ API v1 adapter
 * and transactional projection loan settlement.
 *
 * Usage:
 *   java -cp <runtimeClasspath>:<testClasses> com.worldsculpt.server.PocketPagesAdapterTest [optional/path/to/PocketPages-3.1.0.jar]
 */
public final class PocketPagesAdapterTest {

    public static final class MockApiV2 {
        public record Slot(int page, int slot, boolean locked, ItemStack stack) {}
        public static int getApiVersion() { return 2; }
        public static int getPageCount(ServerPlayer p) { return 5; }
        public static List<Slot> snapshot(ServerPlayer p) { return List.of(); }
        public static void forEachStack(ServerPlayer p, Consumer<ItemStack> action) {}
        public static long count(ServerPlayer p, Predicate<ItemStack> filter) { return 0; }
        public static int simulateExtract(ServerPlayer p, Predicate<ItemStack> filter, int amount) { return 0; }
        public static int extract(ServerPlayer p, Predicate<ItemStack> filter, int amount) { return 0; }
    }

    public static final class MockApiV1 {
        public record Slot(int page, int slot, boolean locked, ItemStack stack) {}

        static final List<MutableSlot> STORE = new ArrayList<>();
        static boolean throwOnExtract = false;
        static int extractCalls = 0;

        static final class MutableSlot {
            final int page, slot;
            final boolean locked;
            ItemStack stack;
            MutableSlot(int page, int slot, boolean locked, ItemStack stack) {
                this.page = page; this.slot = slot; this.locked = locked; this.stack = stack;
            }
        }

        static void reset() {
            STORE.clear();
            throwOnExtract = false;
            extractCalls = 0;
        }

        public static int getApiVersion() { return 1; }
        public static int getPageCount(ServerPlayer p) { return 5000; }

        public static List<Slot> snapshot(ServerPlayer p) {
            List<Slot> out = new ArrayList<>();
            for (MutableSlot ms : STORE) {
                if (!ms.stack.isEmpty()) {
                    out.add(new Slot(ms.page, ms.slot, ms.locked, ms.stack.copy()));
                }
            }
            return List.copyOf(out);
        }

        public static void forEachStack(ServerPlayer p, Consumer<ItemStack> action) {
            for (Slot s : snapshot(p)) action.accept(s.stack());
        }

        public static long count(ServerPlayer p, Predicate<ItemStack> filter) {
            long sum = 0;
            for (MutableSlot ms : STORE) {
                if (!ms.stack.isEmpty() && filter.test(ms.stack.copy())) {
                    sum += ms.stack.getCount();
                }
            }
            return sum;
        }

        public static int simulateExtract(ServerPlayer p, Predicate<ItemStack> filter, int amount) {
            if (amount <= 0) throw new IllegalArgumentException("positive amount required");
            int left = amount;
            for (MutableSlot ms : STORE) {
                if (ms.locked || ms.stack.isEmpty()) continue;
                if (ms.stack.getCount() > ms.stack.getMaxStackSize()) continue;
                if (!filter.test(ms.stack.copy())) continue;
                int take = Math.min(left, ms.stack.getCount());
                left -= take;
                if (left == 0) break;
            }
            return amount - left;
        }

        public static int extract(ServerPlayer p, Predicate<ItemStack> filter, int amount) {
            if (amount <= 0) throw new IllegalArgumentException("positive amount required");
            extractCalls++;
            if (throwOnExtract) {
                throw new IllegalStateException("Injected mid-write/sync error");
            }
            if (simulateExtract(p, filter, amount) < amount) return 0;
            int left = amount;
            for (MutableSlot ms : STORE) {
                if (ms.locked || ms.stack.isEmpty()) continue;
                if (ms.stack.getCount() > ms.stack.getMaxStackSize()) continue;
                if (!filter.test(ms.stack.copy())) continue;
                int take = Math.min(left, ms.stack.getCount());
                if (take == ms.stack.getCount()) ms.stack = ItemStack.EMPTY;
                else ms.stack = ms.stack.copyWithCount(ms.stack.getCount() - take);
                left -= take;
                if (left == 0) break;
            }
            return amount;
        }
    }

    private static ServerPlayer makeFakePlayer(UUID uuid) throws Exception {
        Field uf = Unsafe.class.getDeclaredField("theUnsafe");
        uf.setAccessible(true);
        Unsafe unsafe = (Unsafe) uf.get(null);
        ServerPlayer p = (ServerPlayer) unsafe.allocateInstance(ServerPlayer.class);

        for (Field f : Entity.class.getDeclaredFields()) {
            if (f.getType() == UUID.class) {
                f.setAccessible(true);
                f.set(p, uuid);
                break;
            }
        }
        Inventory inv = new Inventory(p);
        for (Field f : Player.class.getDeclaredFields()) {
            if (f.getType() == Inventory.class) {
                f.setAccessible(true);
                f.set(p, inv);
                break;
            }
        }
        return p;
    }

    private static ItemStack makeShulkerWith(ItemStack inner) {
        ItemStack shulker = new ItemStack(Items.SHULKER_BOX);
        CompoundTag bet = new CompoundTag();
        ListTag list = new ListTag();
        CompoundTag entry = new CompoundTag();
        inner.save(entry);
        entry.putByte("Slot", (byte) 0);
        list.add(entry);
        bet.put("Items", list);
        shulker.getOrCreateTag().put("BlockEntityTag", bet);
        return shulker;
    }

    private static void check(boolean cond, String msg) {
        if (!cond) throw new AssertionError("FAILED: " + msg);
    }

    static void testFill(ServerPlayer p) {
        var dim=Level.OVERWORLD;
        var loans=new ProjectionLoanStorage();
        loans.setCreditLimit(1);
        var bill=new SurvivalProjectionFill.Bill();
        var targets=new ArrayList<SurvivalProjectionFill.Target>();
        for (int x=0;x<4;x++) targets.add(new SurvivalProjectionFill.Target(
                new SurvivalProjectionFill.Cell(new BlockPos(x,65,1),net.minecraft.world.level.block.Blocks.STONE.defaultBlockState()),null,1));
        var inv=p.getInventory();
        inv.items.set(0,new ItemStack(Items.STONE,2));
        check(bill.settle(p,loans,dim,targets,false,t->true)==null,"Stock only");
        check(bill.paid==2 && bill.placed==2 && bill.borrowed==0 && bill.missing("minecraft:stone")==2
                && inv.countItem(Items.STONE)==0,"Stock first, partial fill");
        bill=new SurvivalProjectionFill.Bill();
        inv.items.set(0,new ItemStack(Items.STONE,1));
        check(bill.settle(p,loans,dim,targets,true,t->t!=targets.get(0))==null,"Credit");
        check(bill.skipped==1 && bill.paid==1 && bill.borrowed==1 && bill.placed==2 && bill.missing("minecraft:stone")==1
                && loans.outstanding(dim,new BlockPos(2,65,1)) && loans.getTotalDebt(p.getUUID())==1,"Protection and credit cap");
        bill=new SurvivalProjectionFill.Bill();
        inv.items.set(0,new ItemStack(Items.STONE,1));
        check(bill.settle(p,loans,dim,targets,true,t->false)==null && inv.countItem(Items.STONE)==1
                && bill.placed==0 && bill.borrowed==0,"Refund denied placement");
        inv.clearContent();
        inv.items.set(0,new ItemStack(Items.STONE_SLAB,1));
        bill=new SurvivalProjectionFill.Bill();
        var two=new SurvivalProjectionFill.Target(new SurvivalProjectionFill.Cell(BlockPos.ZERO,
                net.minecraft.world.level.block.Blocks.STONE_SLAB.defaultBlockState()),null,2);
        for (int i=0;i<2;i++) check(bill.settle(p,loans,dim,java.util.List.of(two),false,t->true)==null,"Slabs");
        check(bill.missing("minecraft:stone_slab")==3 && inv.countItem(Items.STONE_SLAB)==1,"Refund once across batches");
        loans.setCreditLimit(2);
        bill=new SurvivalProjectionFill.Bill();
        check(bill.settle(p,loans,dim,java.util.List.of(two),true,t->true)==null && bill.borrowed==1
                && bill.paid==1 && loans.lookup(dim,BlockPos.ZERO).paid()==1,"Partly financed double slab");
        System.out.println("Survival bill passed: stock, credit, denied placement, refund and multi-unit batches");
    }

    public static void main(String[] args) throws Exception {
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();

        // 1. Optional real PocketPages-3.1.0.jar class & signature check
        if (args.length > 0 && args[0] != null && !args[0].isEmpty()) {
            File ppJar = new File(args[0]);
            check(ppJar.exists(), "PocketPages JAR not found: " + args[0]);
            try (URLClassLoader ppLoader = new URLClassLoader(new URL[]{ppJar.toURI().toURL()}, PocketPagesAdapterTest.class.getClassLoader())) {
                PocketPagesAdapter.configureForTest(() -> true, "dev.pages.PocketPagesAPI", ppLoader, false);
                String err = PocketPagesAdapter.checkAvailabilityError();
                check(err.isEmpty(), "PocketPages JAR check failed: " + err);
            }
        }

        UUID pid = UUID.randomUUID();
        ServerPlayer player = makeFakePlayer(pid);

        // 2. Vanilla mode (PocketPages not installed)
        PocketPagesAdapter.configureForTest(() -> false, null, null, true);
        testFill(makeFakePlayer(UUID.randomUUID()));
        player.getInventory().items.set(0, new ItemStack(Items.STONE_BRICKS, 5));
        player.getInventory().offhand.set(0, new ItemStack(Items.STONE_BRICKS, 3));
        player.getInventory().items.set(1, makeShulkerWith(new ItemStack(Items.STONE_BRICKS, 4)));
        ProjectionLoanStorage loans = new ProjectionLoanStorage();
        for (int i = 0; i < 15; i++) {
            loans.recordLoan(pid, Level.OVERWORLD, new BlockPos(i, 64, 0), "minecraft:stone_bricks");
        }
        ServerSculptEngine.RepayOutcome vanOut = ServerSculptEngine.executeRepaySettlement(player, loans, "", "req-van-1");
        check(!vanOut.paused() && !vanOut.replayed() && vanOut.totalPaid() == 12, "Vanilla repay mismatch: " + vanOut);
        check(loans.getTotalDebt(pid) == 3, "Vanilla debt mismatch");
        check(player.getInventory().items.get(0) == ItemStack.EMPTY, "Emptied vanilla slot must be ItemStack.EMPTY");
        player.getInventory().items.set(0, new ItemStack(Items.STONE_BRICKS, 10));
        ServerSculptEngine.RepayOutcome vanReplay = ServerSculptEngine.executeRepaySettlement(player, loans, "", "req-van-1");
        check(vanReplay.replayed() && vanReplay.totalPaid() == 0 && player.getInventory().items.get(0).getCount() == 10, "Replay guard failed");

        // 3. PocketPages 3.0.5 (mod loaded, PocketPagesAPI missing -> INCOMPLETE, zero fallback)
        PocketPagesAdapter.configureForTest(() -> true, "dev.pages.NonExistentApi305", PocketPagesAdapterTest.class.getClassLoader(), true);
        ServerSculptEngine.RepayOutcome oldOut = ServerSculptEngine.executeRepaySettlement(player, loans, "", "req-305-1");
        check(oldOut.paused() && oldOut.isError() && oldOut.totalPaid() == 0 && loans.getTotalDebt(pid) == 3, "3.0.5 guard failed");
        check(player.getInventory().items.get(0).getCount() == 10, "3.0.5 fell back to vanilla!");

        // 4. Unknown API v2 (getApiVersion() == 2 -> INCOMPLETE, zero fallback)
        PocketPagesAdapter.configureForTest(() -> true, MockApiV2.class.getName(), PocketPagesAdapterTest.class.getClassLoader(), true);
        ServerSculptEngine.RepayOutcome v2Out = ServerSculptEngine.executeRepaySettlement(player, loans, "", "req-v2-1");
        check(v2Out.paused() && v2Out.isError() && v2Out.totalPaid() == 0 && loans.getTotalDebt(pid) == 3, "API v2 guard failed");
        check(player.getInventory().items.get(0).getCount() == 10, "API v2 fell back to vanilla!");

        // 5. PocketPages API v1 behavioral suite
        MockApiV1.reset();
        PocketPagesAdapter.configureForTest(() -> true, MockApiV1.class.getName(), PocketPagesAdapterTest.class.getClassLoader(), true);
        player.getInventory().items.set(0, new ItemStack(Items.STONE_BRICKS, 10)); // decoy overlapping slot
        player.getInventory().offhand.set(0, new ItemStack(Items.STONE_BRICKS, 2)); // non-overlapping offhand
        MockApiV1.STORE.add(new MockApiV1.MutableSlot(-1, 0, false, new ItemStack(Items.STONE_BRICKS, 3)));
        MockApiV1.STORE.add(new MockApiV1.MutableSlot(0, 188, false, new ItemStack(Items.STONE_BRICKS, 4)));
        MockApiV1.STORE.add(new MockApiV1.MutableSlot(4999, 9, false, new ItemStack(Items.STONE_BRICKS, 5)));
        MockApiV1.STORE.add(new MockApiV1.MutableSlot(0, 9, true, new ItemStack(Items.STONE_BRICKS, 6)));
        MockApiV1.STORE.add(new MockApiV1.MutableSlot(7, 9, true, new ItemStack(Items.STONE_BRICKS, 7)));
        ItemStack tagged = new ItemStack(Items.STONE_BRICKS, 8);
        tagged.getOrCreateTag().putString("LoanTag", "special");
        MockApiV1.STORE.add(new MockApiV1.MutableSlot(0, 12, false, tagged));
        MockApiV1.STORE.add(new MockApiV1.MutableSlot(2, 15, false, makeShulkerWith(new ItemStack(Items.STONE_BRICKS, 9))));

        loans = new ProjectionLoanStorage();
        for (int i = 0; i < 20; i++) {
            loans.recordLoan(pid, Level.OVERWORLD, new BlockPos(i, 70, 0), "minecraft:stone_bricks");
        }
        PlayerInventoryHelper.CountResult cnt = PlayerInventoryHelper.countForLoan(player, PlayerInventoryHelper.plainItemMatcher(Items.STONE_BRICKS));
        check(cnt.status() == PlayerInventoryHelper.Status.OK && cnt.count() == 27, "Count overlap detected: " + cnt);

        ServerSculptEngine.RepayOutcome ppOut = ServerSculptEngine.executeRepaySettlement(player, loans, "", "req-pp-1");
        check(!ppOut.paused() && ppOut.totalPaid() == 14 && loans.getTotalDebt(pid) == 6, "API v1 repay mismatch: " + ppOut);
        check(player.getInventory().items.get(0).getCount() == 10, "Overlapping inv.items was mutated!");
        check(MockApiV1.STORE.get(3).stack.getCount() == 6 && MockApiV1.STORE.get(4).stack.getCount() == 7, "Locked/frozen stack mutated!");
        check(MockApiV1.STORE.get(5).stack.getCount() == 8, "Tagged stack mutated!");
        check(MockApiV1.STORE.get(6).stack.getItem() == Items.SHULKER_BOX, "Shulker box mutated!");

        // 6. UNCERTAIN mid-extract failure, restart persistence, blind-retry block, and OP reconciliation
        MockApiV1.STORE.add(new MockApiV1.MutableSlot(1, 9, false, new ItemStack(Items.STONE_BRICKS, 6)));
        MockApiV1.throwOnExtract = true;
        ServerSculptEngine.RepayOutcome uncOut = ServerSculptEngine.executeRepaySettlement(player, loans, "", "req-pp-unc");
        check(uncOut.paused() && uncOut.isError() && uncOut.totalPaid() == 0 && loans.getTotalDebt(pid) == 6, "UNCERTAIN pause failed");

        ProjectionLoanStorage reloaded = ProjectionLoanStorage.load(loans.save(new CompoundTag()));
        check(reloaded.isRequestReplayed(pid, "req-pp-1"), "Completed reqId lost after save/load");
        check(reloaded.getUnresolvedTransaction(pid) != null
                && reloaded.getUnresolvedTransaction(pid).state() == ProjectionLoanStorage.TxState.UNCERTAIN, "UNCERTAIN lost after save/load");

        MockApiV1.throwOnExtract = false;
        int callsBefore = MockApiV1.extractCalls;
        ServerSculptEngine.RepayOutcome blocked = ServerSculptEngine.executeRepaySettlement(player, reloaded, "", "req-pp-retry");
        check(blocked.paused() && blocked.totalPaid() == 0 && MockApiV1.extractCalls == callsBefore, "Blind retry was not blocked!");

        reloaded.reconcileClearTransaction(pid);
        ServerSculptEngine.RepayOutcome finalOut = ServerSculptEngine.executeRepaySettlement(player, reloaded, "", "req-pp-final");
        check(!finalOut.paused() && finalOut.totalPaid() == 6 && reloaded.getTotalDebt(pid) == 0, "Post-reconcile repay failed: " + finalOut);

        // 7. v2.0.1 single-pass batch stock breakdown (available vs locked/frozen) + safe Chinese warning
        MockApiV1.reset();
        player.getInventory().offhand.set(0, ItemStack.EMPTY);
        // Frozen page has 64 stone (locked=true), unlocked page has 0 stone -> available=0, locked=64, total=64!
        MockApiV1.STORE.add(new MockApiV1.MutableSlot(3, 9, true, new ItemStack(Items.STONE, 64)));
        // Mixed: 12 unlocked + 5 locked + 3 in offhand -> available=15, locked=5, total=20
        MockApiV1.STORE.add(new MockApiV1.MutableSlot(0, 9, false, new ItemStack(Items.OAK_PLANKS, 12)));
        MockApiV1.STORE.add(new MockApiV1.MutableSlot(2, 9, true, new ItemStack(Items.OAK_PLANKS, 5)));
        player.getInventory().offhand.set(0, new ItemStack(Items.OAK_PLANKS, 3));

        PlayerInventoryHelper.BatchCountResult batch = PlayerInventoryHelper.countPlainItemsBatch(
                player, java.util.Set.of(Items.STONE, Items.OAK_PLANKS, Items.DIRT));
        check(batch.status() == PlayerInventoryHelper.Status.OK, "Batch stock count failed: " + batch);
        PocketPagesAdapter.StockBreakdown stoneStock = batch.stockByItem().get(Items.STONE);
        check(stoneStock != null && stoneStock.total() == 64 && stoneStock.available() == 0 && stoneStock.locked() == 64,
                "Frozen page stone must report total=64, available=0, locked=64, got: " + stoneStock);
        PocketPagesAdapter.StockBreakdown planksStock = batch.stockByItem().get(Items.OAK_PLANKS);
        check(planksStock != null && planksStock.total() == 20 && planksStock.available() == 15 && planksStock.locked() == 5,
                "Mixed planks stock mismatch: " + planksStock);
        check(!batch.stockByItem().containsKey(Items.DIRT), "Missing item should not appear in batch stock");

        String safeWarn = PocketPagesAdapter.describeThrowable(new IllegalStateException("Unreadable saved stack 5/9"));
        check(safeWarn.contains("第 6 页") && safeWarn.contains("备份存档") && !safeWarn.contains("切回即可清理"),
                "Unreadable warning must advise backup/mod-check instead of blind cleanup: " + safeWarn);

        // 8. PocketPages 3.1.2 isolation, countBatch, inspectRecoveryIssues & SurvivalProjectionFill error propagation
        MockApiV12.reset();
        PocketPagesAdapter.configureForTest(() -> true, MockApiV12.class.getName(), PocketPagesAdapterTest.class.getClassLoader(), true);
        player.getInventory().clearContent();
        // Player has 1 isolated uninstalled-mod entry (non-blocking) + 5 healthy unlocked stone + 4 locked stone
        MockApiV12.ISSUES.add(new MockApiV12.RecoveryIssue("unreadableStacks", 4, 12, "oldmod:mystic_brick", 32, false,
                "未注册物品（可能已卸载模组）", "安装原模组后自动恢复，正常材料不受影响"));
        MockApiV12.STORE.add(new MockApiV1.MutableSlot(0, 9, false, new ItemStack(Items.STONE, 5)));
        MockApiV12.STORE.add(new MockApiV1.MutableSlot(2, 9, true, new ItemStack(Items.STONE, 4)));

        PlayerInventoryHelper.BatchCountResult isoBatch = PlayerInventoryHelper.countPlainItemsBatch(
                player, java.util.Set.of(Items.STONE));
        check(isoBatch.status() == PlayerInventoryHelper.Status.OK, "Isolated missing-mod entry must NOT fail batch count: " + isoBatch);
        check(isoBatch.stockByItem().get(Items.STONE).available() == 5
                && isoBatch.stockByItem().get(Items.STONE).locked() == 4
                && isoBatch.stockByItem().get(Items.STONE).total() == 9, "Isolated batch stock mismatch: " + isoBatch.stockByItem());
        check(isoBatch.advisory() != null && isoBatch.advisory().contains("隔离") && isoBatch.advisory().contains("/ws invcheck"),
                "Expected non-blocking isolation advisory, got: " + isoBatch.advisory());

        // Survival fill with anomalous isolated backpack: healthy 5 stone used first, remaining 3 borrowed within credit limit!
        ProjectionLoanStorage isoLoans = new ProjectionLoanStorage();
        isoLoans.setCreditLimit(2); // credit cap 2 -> 5 paid + 2 borrowed + 1 missing
        List<SurvivalProjectionFill.Target> isoTargets = new ArrayList<>();
        for (int i = 0; i < 8; i++) {
            isoTargets.add(new SurvivalProjectionFill.Target(
                    new SurvivalProjectionFill.Cell(new BlockPos(i, 72, 0), net.minecraft.world.level.block.Blocks.STONE.defaultBlockState()), null, 1));
        }
        SurvivalProjectionFill.Bill isoBill = new SurvivalProjectionFill.Bill();
        String isoErr = isoBill.settle(player, isoLoans, Level.OVERWORLD, isoTargets, true, t -> true);
        check(isoErr == null, "Healthy items must fill despite isolated missing-mod entry: " + isoErr);
        check(isoBill.paid == 5 && isoBill.borrowed == 2 && isoBill.placed == 7 && isoBill.missing("minecraft:stone") == 1,
                "Unexpected isolated fill counts: paid=" + isoBill.paid + " borrowed=" + isoBill.borrowed + " placed=" + isoBill.placed);

        // Empty stock with no loan vs loan
        SurvivalProjectionFill.Bill emptyNoLoan = new SurvivalProjectionFill.Bill();
        check(emptyNoLoan.settle(player, isoLoans, Level.OVERWORLD, List.of(isoTargets.get(7)), false, t -> true) == null, "Empty no-loan should not error");
        check(emptyNoLoan.placed == 0 && emptyNoLoan.missing("minecraft:stone") == 1, "Empty no-loan must report 1 missing");

        // Blocking valid pending recovery item -> fail-closed with full readable reason (zero false loan!)
        MockApiV12.blockingPending = true;
        SurvivalProjectionFill.Bill blockedBill = new SurvivalProjectionFill.Bill();
        String blockedErr = blockedBill.settle(player, isoLoans, Level.OVERWORLD, List.of(isoTargets.get(7)), true, t -> true);
        check(blockedErr != null && blockedErr.contains("待恢复") && blockedErr.contains("/ws invcheck"),
                "Blocking pending recovery must return detailed Chinese error: " + blockedErr);
        check(blockedBill.placed == 0 && blockedBill.borrowed == 0, "Blocking recovery must not place or create false loans!");

        // Post-recovery settlement: once blocking clears and player gets stone, repayment settles cleanly!
        MockApiV12.blockingPending = false;
        MockApiV12.STORE.add(new MockApiV1.MutableSlot(1, 9, false, new ItemStack(Items.STONE, 10)));
        ServerSculptEngine.RepayOutcome postRecOut = ServerSculptEngine.executeRepaySettlement(player, isoLoans, "", "req-post-rec");
        check(!postRecOut.paused() && postRecOut.totalPaid() == 2 && isoLoans.getTotalDebt(pid) == 0,
                "Post-recovery repayment failed: " + postRecOut);

        // Inspect recovery issues API reflection check
        var issuesRes = PocketPagesAdapter.inspectRecoveryIssues(player);
        check(issuesRes != null && issuesRes.size() == 1
                && "oldmod:mystic_brick".equals(issuesRes.get(0).itemId()), "inspectRecoveryIssues mismatch: " + issuesRes);

        // 9. v3.1.2: Legacy unpayable plant debt (twisting_vines_plant) auto-repays with twisting_vines + clearPlayerDebt
        MockApiV12.reset();
        player.getInventory().clearContent();
        ProjectionLoanStorage plantLoans = new ProjectionLoanStorage();
        // Simulate legacy debt recorded under minecraft:twisting_vines_plant (asItem() == AIR!)
        plantLoans.recordLoan(pid, Level.OVERWORLD, new BlockPos(10, 64, 10), "minecraft:twisting_vines_plant", 3, 0, null);
        // Simulate new canonical debt under minecraft:glow_berries (from cave_vines_plant)
        plantLoans.recordLoan(pid, Level.OVERWORLD, new BlockPos(11, 64, 10), "minecraft:glow_berries", 2, 0, null);
        // Player holds twisting_vines in PocketPages -> must repay the legacy twisting_vines_plant debt!
        MockApiV12.STORE.add(new MockApiV1.MutableSlot(0, 9, false, new ItemStack(Items.TWISTING_VINES, 5)));
        ServerSculptEngine.RepayOutcome plantRepay = ServerSculptEngine.executeRepaySettlement(player, plantLoans, "", "req-plant-1");
        check(!plantRepay.paused() && plantRepay.totalPaid() == 3 && plantLoans.getTotalDebt(pid) == 2,
                "Legacy twisting_vines_plant debt must be repaid using Items.TWISTING_VINES: " + plantRepay);
        check(!plantLoans.outstanding(Level.OVERWORLD, new BlockPos(10, 64, 10)), "Repaid twisting_vines_plant block must be released");

        // OP / Creative clearPlayerDebt clears remaining debts, block markers & stuck transactions
        plantLoans.beginTransaction(pid, "tx-stuck", "REPAY", "minecraft:glow_berries", 2);
        int clearedUnits = plantLoans.clearPlayerDebt(pid);
        check(clearedUnits == 2 && plantLoans.getTotalDebt(pid) == 0
                && !plantLoans.outstanding(Level.OVERWORLD, new BlockPos(11, 64, 10))
                && plantLoans.getUnresolvedTransaction(pid) == null,
                "clearPlayerDebt failed: cleared=" + clearedUnits);

        PocketPagesAdapter.resetTestHooks();
        System.out.println("POCKETPAGES_ADAPTER_TEST_PASSED");
    }

    public static final class MockApiV12 {
        public record Slot(int page, int slot, boolean locked, ItemStack stack) {}
        public record Stock(long total, long available, long unavailable) {}
        public record RecoveryIssue(String source, int page, int slot, String itemId, int count, boolean blocking, String reason, String hint) {}

        static final List<MockApiV1.MutableSlot> STORE = new ArrayList<>();
        static final List<RecoveryIssue> ISSUES = new ArrayList<>();
        static boolean blockingPending = false;

        static void reset() {
            STORE.clear();
            ISSUES.clear();
            blockingPending = false;
        }

        public static int getApiVersion() { return 1; }
        public static int getPageCount(ServerPlayer p) { return 20; }

        public static List<Slot> snapshot(ServerPlayer p) {
            if (blockingPending) throw new IllegalStateException("Pending item recovery");
            List<Slot> out = new ArrayList<>();
            for (var ms : STORE) {
                if (!ms.stack.isEmpty()) out.add(new Slot(ms.page, ms.slot, ms.locked, ms.stack.copy()));
            }
            return List.copyOf(out);
        }

        public static void forEachStack(ServerPlayer p, Consumer<ItemStack> action) {
            for (Slot s : snapshot(p)) action.accept(s.stack());
        }

        public static long count(ServerPlayer p, Predicate<ItemStack> filter) {
            if (blockingPending) throw new IllegalStateException("Pending item recovery");
            long sum = 0;
            for (var ms : STORE) if (!ms.stack.isEmpty() && filter.test(ms.stack.copy())) sum += ms.stack.getCount();
            return sum;
        }

        public static <K> java.util.Map<K, Stock> countBatch(
                ServerPlayer p, java.util.function.Function<ItemStack, K> classifier) {
            if (blockingPending) throw new IllegalStateException("Pending item recovery");
            java.util.Map<K, long[]> acc = new java.util.LinkedHashMap<>();
            for (var ms : STORE) {
                if (ms.stack.isEmpty()) continue;
                K key = classifier.apply(ms.stack.copy());
                if (key == null) continue;
                long[] c = acc.computeIfAbsent(key, k -> new long[2]);
                if (ms.locked) c[1] += ms.stack.getCount(); else c[0] += ms.stack.getCount();
            }
            java.util.Map<K, Stock> out = new java.util.LinkedHashMap<>();
            acc.forEach((k, c) -> out.put(k, new Stock(c[0] + c[1], c[0], c[1])));
            return out;
        }

        public static List<RecoveryIssue> inspectRecoveryIssues(ServerPlayer p) {
            return List.copyOf(ISSUES);
        }

        public static int simulateExtract(ServerPlayer p, Predicate<ItemStack> filter, int amount) {
            if (blockingPending) throw new IllegalStateException("Pending item recovery");
            int left = amount;
            for (var ms : STORE) {
                if (ms.locked || ms.stack.isEmpty()) continue;
                if (!filter.test(ms.stack.copy())) continue;
                int take = Math.min(left, ms.stack.getCount());
                left -= take;
                if (left == 0) break;
            }
            return amount - left;
        }

        public static int extract(ServerPlayer p, Predicate<ItemStack> filter, int amount) {
            if (blockingPending) throw new IllegalStateException("Pending item recovery");
            if (simulateExtract(p, filter, amount) < amount) return 0;
            int left = amount;
            for (var ms : STORE) {
                if (ms.locked || ms.stack.isEmpty()) continue;
                if (!filter.test(ms.stack.copy())) continue;
                int take = Math.min(left, ms.stack.getCount());
                if (take == ms.stack.getCount()) ms.stack = ItemStack.EMPTY;
                else ms.stack = ms.stack.copyWithCount(ms.stack.getCount() - take);
                left -= take;
                if (left == 0) break;
            }
            return amount;
        }
    }
}
