package com.worldsculpt.server;

import com.worldsculpt.common.TransformUtil;
import com.worldsculpt.network.S2CFillReport;
import com.worldsculpt.network.SculptNetwork;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.BlockItem;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.block.*;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.*;
import net.minecraft.world.phys.shapes.CollisionContext;
import net.minecraftforge.common.util.BlockSnapshot;
import java.util.*;

/** Server-owned projection, bottom up. Never carry a debit, snapshot or placement across ticks. */
final class SurvivalProjectionFill implements LargeEditScheduler.TickTask {
    private final String taskId;
    private final ServerPlayer player;
    private final ServerLevel level;
    private final SculptClipboard source;
    private final ProjectionLoanStorage loans;
    private final int projection, rotation, end, begin;
    private final boolean flipX,flipZ,borrow;
    private final BlockPos origin;
    private final List<LargeEditScheduler.RegionLease> leases;
    private int cursor;
    private boolean finished = false;
    private final Bill bill=new Bill();
    private final Map<Block,List<Target>> pending=new LinkedHashMap<>();
    record Cell(BlockPos pos,BlockState state) {}
    record Target(Cell first,Cell second,int cost) {}

    static int[] bounds(int mode,int layer,int height) {
        int y=Math.max(0,Math.min(height-1,layer));
        return new int[]{mode==1?y:0,mode==0?height:y+1};
    }

    static void start(ServerPlayer player,ServerSculptEngine.PlayerSession session,CompoundTag request) {
        var id=player.getUUID();
        String req=request.getString("reqId");
        int mode=request.getInt("mode");
        if (player.gameMode.getGameModeForPlayer()!=GameType.SURVIVAL || !request.getBoolean("survival")
                || req.isEmpty() || req.length()>64 || mode<0 || mode>2) {
            ServerEvents.syncPlayerState(player,"请在生存模式打开生存填充面板",true);
            return;
        }
        if (session.projectionSource==null || request.getInt("projection")!=session.projectionId
                || session.projectionSource!=session.clipboard) {
            ServerEvents.syncPlayerState(player,"投影已变更，请重新载入蓝图再填充",true);
            return;
        }
        var loans=ProjectionLoanStorage.get(player.serverLevel().getServer());
        if (loans.getUnresolvedTransaction(id)!=null || loans.isRequestReplayed(id,req)) {
            ServerEvents.syncPlayerState(player,"重复请求或存在未对账事务，已停止填充",true);
            return;
        }
        var task=new SurvivalProjectionFill(player,session,request,loans);
        try {
            if (!LargeEditScheduler.enqueue(id,task)) {
                ServerEvents.syncPlayerState(player,"已有任务进行中，请等待结算",true);
                return;
            }
        } catch (IllegalStateException conflict) {
            ServerEvents.syncPlayerState(player,conflict.getMessage(),true);
            return;
        }
        loans.recordCompletedRequestId(id,req);
        ServerEvents.syncPlayerState(player,"开始按层补齐投影，优先使用背包库存",false);
    }

    private SurvivalProjectionFill(ServerPlayer p,ServerSculptEngine.PlayerSession session,CompoundTag t,ProjectionLoanStorage ledger) {
        taskId="sfill-"+UUID.randomUUID().toString().substring(0,8);
        player=p;
        level=p.serverLevel();
        loans=ledger;
        source=session.projectionSource;
        projection=session.projectionId;
        borrow=t.getBoolean("loan");
        rotation=Math.floorMod(t.getInt("rotY"),4);
        flipX=t.getBoolean("flipX");
        flipZ=t.getBoolean("flipZ");
        origin=new BlockPos(t.getInt("originX"),t.getInt("originY"),t.getInt("originZ"));
        int[] range=bounds(t.getInt("mode"),t.getInt("layerY"),source.sizeY);
        int area=source.sizeX*source.sizeZ;
        begin=cursor=range[0]*area;
        end=range[1]*area;
        BlockPos minCorner=TransformUtil.computeMinTransformedCorner(source.sizeX,source.sizeY,source.sizeZ,rotation,flipX,flipZ).offset(origin);
        BlockPos size=TransformUtil.computeTransformedSize(source.sizeX,source.sizeY,source.sizeZ,rotation);
        BlockPos maxCorner=minCorner.offset(size.getX()-1,size.getY()-1,size.getZ()-1);
        leases=List.of(new LargeEditScheduler.RegionLease(
                taskId,p.getUUID(),level.dimension(),
                minCorner.getX(),minCorner.getY(),minCorner.getZ(),
                maxCorner.getX(),maxCorner.getY(),maxCorner.getZ(),"SURVIVAL_FILL"));
    }

    @Override public String taskId() { return taskId; }
    @Override public List<LargeEditScheduler.RegionLease> leases() { return leases; }
    @Override public int percent() { return (int)(100L*(cursor-begin)/Math.max(1,end-begin)); }
    @Override public void onAbort(MinecraftServer server) {
        if (!finished) {
            finish("生存填充任务已中断（已完成批次已独立结算，未跨帧保留扣款）");
        }
    }

    @Override public boolean step(MinecraftServer server) {
        var session=ServerSculptEngine.getSession(player);
        if (!player.isAlive() || player.serverLevel()!=level || player.gameMode.getGameModeForPlayer()!=GameType.SURVIVAL
                || session.projectionId!=projection || session.clipboard!=source) return finish("投影或玩家状态已变化，填充中止");
        if (loans.getUnresolvedTransaction(player.getUUID())!=null) return finish("存在未对账事务，填充暂停");
        long until=System.nanoTime()+6_000_000L;
        int batches=0;
        do {
            if (pending.isEmpty()) {
                if (cursor>=end) return finish(bill.skipped==0?"结算完成":"跳过占用、未加载、受保护或需手放的位置");
                scan();
            }
            if (!pending.isEmpty()) {
                var iter=pending.values().iterator();
                var group=iter.next();
                iter.remove();
                String error=bill.settle(player,loans,level.dimension(),group,borrow,this::place);
                if (error!=null) return finish(error);
                batches++;
            }
        } while (System.nanoTime()<until && batches<4);
        if (server.getTickCount()%10==0)
            player.displayClientMessage(Component.literal("生存填充 "+percent()+"% · 已放 "+bill.placed+" 格"),true);
        return false;
    }

    static int cost(BlockState state) {
        return com.worldsculpt.common.BlockItemResolver.cost(state);
    }

    private Cell cell(int x,int y,int z) {
        var state=TransformUtil.transformBlockState(source.getBlock(x,y,z),rotation,flipX,flipZ);
        var pos=origin.offset(TransformUtil.apply(x,y,z,rotation,flipX,flipZ));
        return new Cell(pos,state);
    }

    private boolean free(Cell c) {
        var p=c.pos;
        return level.isInWorldBounds(p) && level.isLoaded(p) && level.getWorldBorder().isWithinBounds(p)
                && !LargeEditScheduler.isLockedByOther(level.dimension(),p,player.getUUID())
                && level.getBlockState(p).isAir() && !loans.outstanding(level.dimension(),p)
                && level.mayInteract(player,p) && level.isUnobstructed(c.state,p,CollisionContext.empty());
    }

    private void scan() {
        int area=source.sizeX*source.sizeZ;
        int stop=Math.min(end,Math.min(cursor+4096,(cursor/area+1)*area));
        int count=0;
        while (cursor<stop && count<128) {
            int i=cursor++;
            int x=i%source.sizeX,z=i/source.sizeX%source.sizeZ,y=i/area;
            if (source.isAirAt(x,y,z)) continue;
            var local=source.getBlock(x,y,z);
            var first=cell(x,y,z);
            var block=first.state.getBlock();
            if (level.isLoaded(first.pos) && level.getBlockState(first.pos).equals(first.state)) continue;
            var item=com.worldsculpt.common.BlockItemResolver.resolveSurvivalItem(block,level.enabledFeatures());
            if (item==net.minecraft.world.item.Items.AIR || !free(first)
                    || first.state.hasProperty(BlockStateProperties.WATERLOGGED) && first.state.getValue(BlockStateProperties.WATERLOGGED)) {
                bill.skipped++;
                continue;
            }
            Cell second=null;
            if (block instanceof DoorBlock || block instanceof DoublePlantBlock) {
                if (local.getValue(BlockStateProperties.DOUBLE_BLOCK_HALF)==DoubleBlockHalf.UPPER) {
                    if (y*area==begin) bill.skipped++;
                    continue;
                }
                if ((y+1)*area>=end || !source.getBlock(x,y+1,z).equals(local.setValue(BlockStateProperties.DOUBLE_BLOCK_HALF,DoubleBlockHalf.UPPER))) {
                    bill.skipped++; continue;
                }
                second=cell(x,y+1,z);
            } else if (block instanceof BedBlock) {
                if (local.getValue(BedBlock.PART)==BedPart.HEAD) continue;
                var dir=local.getValue(BedBlock.FACING);
                int tx=x+dir.getStepX(),tz=z+dir.getStepZ();
                if (!source.inBounds(tx,y,tz) || !source.getBlock(tx,y,tz).equals(local.setValue(BedBlock.PART,BedPart.HEAD))) {
                    bill.skipped++; continue;
                }
                second=cell(tx,y,tz);
            }
            if (second!=null && !free(second)) { bill.skipped++; continue; }
            pending.computeIfAbsent(block,k->new ArrayList<>()).add(new Target(first,second,cost(first.state)));
            count++;
        }
    }

    static final class Bill {
        int placed,paid,borrowed,skipped;
        final Map<String,Integer> unfilled=new TreeMap<>(),debt=new TreeMap<>(),surplus=new HashMap<>();

        // A refunded piece can be offered in later batches. Count it only once, after the final batch.
        int missing(String key) {
            return Math.max(0,unfilled.getOrDefault(key,0)-surplus.getOrDefault(key,0));
        }

        String settle(ServerPlayer player,ProjectionLoanStorage loans,net.minecraft.resources.ResourceKey<net.minecraft.world.level.Level> dimension,
                      List<Target> group,boolean borrow,java.util.function.Predicate<Target> place) {
            var owner=player.getUUID();
            var block=group.get(0).first.state.getBlock();
            var resolvedItem=com.worldsculpt.common.BlockItemResolver.resolveItem(block);
            if (resolvedItem==net.minecraft.world.item.Items.AIR) {
                skipped+=group.size();
                return null;
            }
            String key=com.worldsculpt.common.BlockItemResolver.canonicalKey(block);
            int wanted=group.stream().mapToInt(Target::cost).sum();
            var tx=loans.beginTransaction(owner,null,"FILL",key,wanted);
            if (tx==null) return "存在未结事务，已暂停";
            try {
                var res=PlayerInventoryHelper.consumeForLoan(player,resolvedItem,wanted,true);
                if (res.status()==PlayerInventoryHelper.Status.INCOMPLETE) {
                    loans.abortIncompleteTransaction(owner,tx.txId());
                    String detail=(res.message()==null || res.message().isBlank()) ? "库存检测未完成" : res.message();
                    return "库存读取失败，已停止（未自动借款）：" + detail;
                }
                if (res.status()!=PlayerInventoryHelper.Status.OK || res.consumed()<0 || res.consumed()>wanted) {
                    loans.markTransactionUncertain(owner,tx.txId(),res.message());
                    String detail=(res.message()==null || res.message().isBlank()) ? "请打开贷款账本对账" : res.message();
                    return "扣款待对账，已停止：" + detail;
                }
                int remaining=res.consumed();
                for (var target:group) {
                    int fromStock=Math.min(remaining,target.cost);
                    int deficit=target.cost-fromStock;
                    if (deficit>0 && (!borrow || !loans.canBorrow(owner,deficit))) {
                        unfilled.merge(key,target.cost,Integer::sum);
                        continue;
                    }
                    if (!place.test(target)) { skipped++; continue; }
                    placed+=target.second==null?1:2;
                    if (deficit>0) {
                        loans.recordLoan(owner,dimension,target.first.pos,key,deficit,fromStock,
                                target.second==null?null:target.second.pos);
                        borrowed+=deficit;
                        debt.merge(key,deficit,Integer::sum);
                    }
                    remaining-=fromStock;
                    paid+=fromStock;
                }
                surplus.put(key,remaining);
                ServerSculptEngine.refundPlayerItems(player,resolvedItem,remaining);
                loans.completeTransaction(owner,tx.txId(),null);
                return null;
            } catch (RuntimeException error) {
                loans.markTransactionUncertain(owner,tx.txId(),error.toString());
                com.worldsculpt.WorldSculptMod.LOGGER.error("Projection settlement {}",tx.txId(),error);
                return "结算异常，已暂停等待对账";
            }
        }
    }

    private boolean place(Target target) {
        if (!free(target.first) || target.second!=null && !free(target.second)) return false;
        if (level.captureBlockSnapshots || !target.first.state.canSurvive(level,target.first.pos)) return false;
        var cells=target.second==null?List.of(target.first):List.of(target.first,target.second);
        return placeChecked(player, level, cells);
    }

    // Use the same Forge snapshots, placement veto and rollback for all survival edits.
    static boolean placeSingle(ServerPlayer player, ServerLevel level, BlockPos pos,
                               BlockState state, BlockState replaceExpected) {
        if (level.captureBlockSnapshots || !level.isInWorldBounds(pos) || !level.isLoaded(pos)
                || !level.getWorldBorder().isWithinBounds(pos) || !level.mayInteract(player, pos)
                || LargeEditScheduler.isLockedByOther(level.dimension(), pos, player.getUUID())
                || ProjectionLoanStorage.get(level.getServer()).outstanding(level.dimension(), pos)) return false;
        BlockState current = level.getBlockState(pos);
        if (replaceExpected == null ? (!current.isAir() && !current.canBeReplaced())
                : !current.equals(replaceExpected)) return false;
        if (current.hasBlockEntity() || !state.canSurvive(level, pos)
                || !level.isUnobstructed(state, pos, CollisionContext.of(player))) return false;
        return placeChecked(player, level, List.of(new Cell(pos, state)));
    }

    private static boolean placeChecked(ServerPlayer player, ServerLevel level, List<Cell> cells) {
        int start=level.capturedBlockSnapshots.size();
        List<BlockSnapshot> snapshots;
        boolean written=true;
        level.captureBlockSnapshots=true;
        try {
            for (var c:cells) if (!level.setBlock(c.pos,c.state,Block.UPDATE_ALL)) { written=false; break; }
        } catch (RuntimeException failure) {
            written = false;
            com.worldsculpt.WorldSculptMod.LOGGER.warn("Placement failed, restoring snapshots", failure);
        } finally {
            level.captureBlockSnapshots=false;
            var captured=level.capturedBlockSnapshots.subList(start,level.capturedBlockSnapshots.size());
            snapshots=new ArrayList<>(captured);
            captured.clear();
        }
        boolean allowed=false;
        try {
            allowed=written && snapshots.size()==cells.size() && ServerEvents.allowProjectionPlace(player,snapshots)
                    && cells.stream().allMatch(c->level.getBlockState(c.pos).equals(c.state));
        } finally {
            if (!allowed) {
                level.restoringBlockSnapshots=true;
                try {
                    for (int i=snapshots.size()-1;i>=0;i--) snapshots.get(i).restore(true,false);
                } finally { level.restoringBlockSnapshots=false; }
            }
        }
        if (!allowed) return false;
        for (int i=0;i<cells.size();i++) {
            var c=cells.get(i);
            var old=snapshots.get(i).getReplacedBlock();
            c.state.onPlace(level,c.pos,old,false);
            level.markAndNotifyBlock(c.pos,level.getChunkAt(c.pos),old,c.state,Block.UPDATE_ALL,512);
        }
        return true;
    }

    private boolean finish(String status) {
        if (finished) return true;
        finished = true;
        var ids=new LinkedHashSet<>(bill.unfilled.keySet());
        ids.removeIf(key->bill.missing(key)==0);
        ids.addAll(bill.debt.keySet());
        var rows=ids.stream().map(id->new S2CFillReport.Row(id,bill.missing(id),bill.debt.getOrDefault(id,0))).toList();
        if (player.connection != null && !player.hasDisconnected()) {
            for (int i=0;i<Math.max(1,rows.size());i+=128) {
                int stop=Math.min(i+128,rows.size());
                SculptNetwork.sendToPlayer(player,new S2CFillReport(projection,i==0,stop==rows.size(),bill.placed,bill.paid,bill.borrowed,
                        bill.skipped,status,rows.subList(i,stop)));
            }
            ServerSculptEngine.syncLoanState(player,loans);
        }
        return true;
    }
}
