package io.github.xiaod.deepseekcompanion.bot;

import io.github.xiaod.deepseekcompanion.DeepseekCompanionClient;
import io.github.xiaod.deepseekcompanion.config.CompanionConfig;
import net.minecraft.block.BlockState;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.network.ClientPlayerEntity;
import net.minecraft.command.argument.EntityAnchorArgumentType;
import net.minecraft.item.BlockItem;
import net.minecraft.item.ItemStack;
import net.minecraft.registry.tag.FluidTags;
import net.minecraft.screen.slot.SlotActionType;
import net.minecraft.util.Hand;
import net.minecraft.util.hit.BlockHitResult;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Direction;
import net.minecraft.util.math.Vec3d;

/**
 * 天黑避难：挖三填一。
 *
 * <p>经典做法——垂直往下挖 3 格，落进 1×1 竖井里，把头顶那一格用随身方块堵上，
 * 僵尸进不来，天亮再出去。比"回家找床"便宜得多，随时能用，也不需要提前准备。</p>
 *
 * <p>出口是这套里最容易翻车的部分：1×1 竖井里 Baritone 爬不上去，所以天亮后
 * 先拆封口，再原地"跳 + 垫脚石"垫 3 格爬出来（原版垫柱子那套），垫完把石头
 * 顺路留在地里就行。任何一步超时都会走 {@link #abort} 兜底：先垫脚逃出去，
 * 逃不掉就老老实实报错，绝不把机器人卡死在洞里。</p>
 *
 * <p>触发条件：夜里 + 手上没活 + 站在露天的坚实地面上 + 附近有敌对生物或血量偏低。
 * 正在挖矿/合成/跑计划的机器人不会为了天黑停下来。</p>
 */
public final class NightShelter {
    private enum Phase { IDLE, DIG, SEAL, WAIT, UNSEAL, LEAVE }

    /** 挖一格最多等多久（碰到花岗岩之类也够）。 */
    private static final long DIG_TIMEOUT_MS = 20_000L;
    /** 封口最多试多久。 */
    private static final long SEAL_TIMEOUT_MS = 12_000L;
    /** 天亮后拆封口 + 逃出去的上限。 */
    private static final long LEAVE_TIMEOUT_MS = 40_000L;
    /** 一次避难最多熬多久（防止天亮判定失效时永远待机）。 */
    private static final long MAX_WAIT_MS = 15 * 60_000L;

    private static final int DIG_DEPTH = 3;

    private static Phase phase = Phase.IDLE;
    private static long phaseSince;
    private static long startedAt;
    private static int dug;
    private static int startFeetY;
    private static BlockPos digTarget;
    private static BlockPos sealPos;
    private static int escapeAttempts;

    private NightShelter() {
    }

    public static boolean isActive() {
        return phase != Phase.IDLE;
    }

    /** 诊断/状态栏用。 */
    public static String status() {
        return switch (phase) {
            case IDLE -> "";
            case DIG -> "挖三填一：往下挖 " + (dug + 1) + "/" + DIG_DEPTH;
            case SEAL -> "挖三填一：封口";
            case WAIT -> "挖三填一：在洞里过夜";
            case UNSEAL -> "挖三填一：天亮了，拆封口";
            case LEAVE -> "挖三填一：爬出去";
        };
    }

    public static void cancel(MinecraftClient mc) {
        if (phase != Phase.IDLE) {
            DeepseekCompanionClient.LOGGER.info("[XiaoD] shelter cancelled ({})", phase);
        }
        phase = Phase.IDLE;
        digTarget = null;
        sealPos = null;
        dug = 0;
        escapeAttempts = 0;
    }

    /** 手动触发（{@code .xd shelter}）：不用等到天黑，条件满足就开始。 */
    public static boolean forceStart(MinecraftClient mc) {
        if (mc.player == null || mc.world == null) {
            return false;
        }
        if (phase != Phase.IDLE) {
            return true;
        }
        if (!canDigHere(mc)) {
            BotBrain.tell("这里挖不了竖井（脚下不是实心方块 / 是水或基岩 / 在家保护区里）");
            return false;
        }
        if (findBlockSlot(mc) < 0) {
            BotBrain.tell("身上没有能堵口的方块（泥土、石头、木板都行）");
            return false;
        }
        start(mc, "手动");
        return true;
    }

    public static void tick(MinecraftClient mc, CompanionConfig cfg) {
        if (phase == Phase.IDLE) {
            if (!cfg.nightShelter || mc.player == null || mc.world == null || mc.interactionManager == null) {
                return;
            }
            if (!shouldStart(mc)) {
                return;
            }
            start(mc, "天黑");
            return;
        }
        ClientPlayerEntity p = mc.player;
        if (p == null || mc.world == null || mc.interactionManager == null) {
            cancel(mc);
            return;
        }
        long now = System.currentTimeMillis();
        switch (phase) {
            case DIG -> tickDig(mc, p, now);
            case SEAL -> tickSeal(mc, p, now);
            case WAIT -> tickWait(mc, p, now, cfg);
            case UNSEAL -> tickUnseal(mc, p, now);
            case LEAVE -> tickLeave(mc, p, now);
            default -> {
            }
        }
    }

    // ------------------------------------------------------------------ 触发

    private static boolean shouldStart(MinecraftClient mc) {
        ClientPlayerEntity p = mc.player;
        if (p == null || mc.world == null || mc.interactionManager == null) {
            return false;
        }
        if (mc.currentScreen != null || !mc.world.isNight()) {
            return false;
        }
        if (!p.isOnGround() || p.isTouchingWater() || p.isInLava()) {
            return false;
        }
        if (anyTaskBusy()) {
            return false;
        }
        // 只在地表（能看见天）才值得挖：已经在地下等于已经躲好了
        if (!mc.world.isSkyVisible(p.getBlockPos())) {
            return false;
        }
        CompanionConfig cfg = CompanionConfig.get();
        boolean threat = BotActions.nearestHostile(mc, 24.0) != null
                || p.getHealth() <= Math.max(4.0f, cfg.retreatHealth);
        if (!threat) {
            return false;
        }
        return canDigHere(mc) && findBlockSlot(mc) >= 0;
    }

    private static boolean anyTaskBusy() {
        return PlanRunner.isPlanning()
                || AcquireTask.isBusy()
                || MiningController.isBusy()
                || DigController.isBusy()
                || ContainerController.isBusy()
                || StorageController.isBusy()
                || PlacementController.isBusy()
                || CombatController.isHunting()
                || CombatController.isRetreating()
                || FleeController.isFleeing()
                || GiveController.isBusy()
                || InteractController.isBusy()
                || StationController.isBusy()
                || PortalController.isBusy()
                || TaskTracker.isBusy();
    }

    /** 脚下 3 格都能挖、不是水/熔岩/基岩，而且不在家保护区里。 */
    private static boolean canDigHere(MinecraftClient mc) {
        ClientPlayerEntity p = mc.player;
        if (p == null || mc.world == null) {
            return false;
        }
        BlockPos feet = p.getBlockPos();
        // 挖之前把身上要用的东西确认好：脚下每一格都得是能破的实心方块
        for (int i = 1; i <= DIG_DEPTH; i++) {
            BlockPos pos = feet.down(i);
            BlockState state = mc.world.getBlockState(pos);
            if (state.isAir() || !state.getFluidState().isEmpty()
                    || state.isOf(net.minecraft.block.Blocks.BEDROCK)
                    || state.isOf(net.minecraft.block.Blocks.BARRIER)
                    || state.getHardness(mc.world, pos) < 0.0f) {
                return false;
            }
            if (HomeZone.isProtected(pos)) {
                return false;
            }
        }
        return true;
    }

    private static void start(MinecraftClient mc, String why) {
        ClientPlayerEntity p = mc.player;
        if (p == null) {
            return;
        }
        int slot = findBlockSlot(mc);
        if (slot < 0) {
            DeepseekCompanionClient.LOGGER.info("[XiaoD] shelter skipped: no block to seal with");
            return;
        }
        startFeetY = p.getBlockPos().getY();
        dug = 0;
        escapeAttempts = 0;
        digTarget = null;
        sealPos = null;
        phase = Phase.DIG;
        phaseSince = System.currentTimeMillis();
        startedAt = phaseSince;
        DeepseekCompanionClient.LOGGER.info("[XiaoD] shelter start ({}): digging {} blocks down at {}",
                why, DIG_DEPTH, p.getBlockPos());
        BotBrain.tell("天黑了，我挖个坑躲一下");
    }

    // ------------------------------------------------------------------ 挖井

    private static void tickDig(MinecraftClient mc, ClientPlayerEntity p, long now) {
        if (dug >= DIG_DEPTH) {
            phase = Phase.SEAL;
            phaseSince = now;
            return;
        }
        if (now - phaseSince > DIG_TIMEOUT_MS) {
            abort(mc, "挖井超时");
            return;
        }
        if (digTarget == null) {
            BlockPos below = p.getBlockPos().down();
            BlockState state = mc.world.getBlockState(below);
            if (state.isAir()) {
                // 已经挖开：等自己掉下去再挖下一格
                if (p.getBlockPos().getY() <= below.getY()) {
                    dug++;
                    digTarget = null;
                    phaseSince = now;
                }
                return;
            }
            if (state.isOf(net.minecraft.block.Blocks.BEDROCK) || state.getHardness(mc.world, below) < 0.0f) {
                abort(mc, "脚下滑不动（基岩）");
                return;
            }
            digTarget = below.toImmutable();
            p.lookAt(EntityAnchorArgumentType.EntityAnchor.EYES, Vec3d.ofCenter(digTarget));
        }
        if (mc.world.getBlockState(digTarget).isAir()) {
            digTarget = null;
            return;
        }
        mc.interactionManager.updateBlockBreakingProgress(digTarget, Direction.UP);
        p.swingHand(Hand.MAIN_HAND);
    }

    // ------------------------------------------------------------------ 封口

    private static void tickSeal(MinecraftClient mc, ClientPlayerEntity p, long now) {
        if (sealPos == null) {
            sealPos = p.getBlockPos().up(2).toImmutable();
        }
        if (!mc.world.getBlockState(sealPos).isAir()) {
            DeepseekCompanionClient.LOGGER.info("[XiaoD] shelter sealed at {}", sealPos);
            phase = Phase.WAIT;
            phaseSince = now;
            return;
        }
        if (now - phaseSince > SEAL_TIMEOUT_MS) {
            abort(mc, "封口失败（没有能放的方块或打不到墙）");
            return;
        }
        if (findBlockSlot(mc) < 0) {
            abort(mc, "方块用完了");
            return;
        }
        placeSolidAt(mc, p, sealPos);
    }

    // ------------------------------------------------------------------ 过夜

    private static void tickWait(MinecraftClient mc, ClientPlayerEntity p, long now, CompanionConfig cfg) {
        if (cfg.retreatHealth > 0 && p.getHealth() <= cfg.retreatHealth) {
            BotActions.eat(mc, true);
        }
        if (mc.world.isDay()) {
            phase = Phase.UNSEAL;
            phaseSince = now;
            BotBrain.tell("天亮了，我爬出来");
            return;
        }
        if (now - startedAt > MAX_WAIT_MS) {
            abort(mc, "等太久天没亮");
        }
    }

    // ------------------------------------------------------------------ 拆封口

    private static void tickUnseal(MinecraftClient mc, ClientPlayerEntity p, long now) {
        if (sealPos == null) {
            sealPos = p.getBlockPos().up(2).toImmutable();
        }
        if (mc.world.getBlockState(sealPos).isAir()) {
            phase = Phase.LEAVE;
            phaseSince = now;
            return;
        }
        if (now - phaseSince > LEAVE_TIMEOUT_MS) {
            // 拆不掉就先垫脚往上顶，别在洞里耗死
            phase = Phase.LEAVE;
            phaseSince = now;
            return;
        }
        mc.interactionManager.updateBlockBreakingProgress(sealPos, Direction.UP);
        p.swingHand(Hand.MAIN_HAND);
    }

    // ------------------------------------------------------------------ 爬出去

    /** 原版垫柱子：跳起来在脚下放方块，一格一格顶上去。 */
    private static void tickLeave(MinecraftClient mc, ClientPlayerEntity p, long now) {
        if (p.getBlockPos().getY() >= startFeetY) {
            DeepseekCompanionClient.LOGGER.info("[XiaoD] shelter left at {}", p.getBlockPos());
            cancel(mc);
            return;
        }
        if (now - phaseSince > LEAVE_TIMEOUT_MS) {
            abort(mc, "爬不出去");
            return;
        }
        if (p.isOnGround()) {
            p.setVelocity(p.getVelocity().x, 0.42, p.getVelocity().z);
            return;
        }
        if (p.getVelocity().y < 0.15) {
            BlockPos under = BlockPos.ofFloored(p.getX(), p.getY() - 0.2, p.getZ());
            if (mc.world.getBlockState(under).isAir()) {
                placeSolidAt(mc, p, under);
            }
        }
    }

    // ------------------------------------------------------------------ 工具

    /** 在 target 放一块随身方块：找一面能点的实心邻面，右键上去。 */
    private static boolean placeSolidAt(MinecraftClient mc, ClientPlayerEntity p, BlockPos target) {
        int slot = findBlockSlot(mc);
        if (slot < 0) {
            return false;
        }
        int hotbar = slot < 9 ? slot : pullToHotbar(mc, p, slot);
        if (hotbar < 0) {
            return false;
        }
        Hotbar.select(mc, hotbar);
        for (Direction face : new Direction[]{Direction.UP, Direction.NORTH, Direction.SOUTH,
                Direction.WEST, Direction.EAST, Direction.DOWN}) {
            BlockPos base = target.offset(face.getOpposite());
            BlockState state = mc.world.getBlockState(base);
            if (state.isAir() || !state.isSolidBlock(mc.world, base)) {
                continue;
            }
            Vec3d hit = Vec3d.ofCenter(base).add(Vec3d.of(face.getVector()).multiply(0.5));
            p.lookAt(EntityAnchorArgumentType.EntityAnchor.EYES, hit);
            boolean ok = mc.interactionManager.interactBlock(p, Hand.MAIN_HAND,
                    new BlockHitResult(hit, face, base, false)).isAccepted();
            p.swingHand(Hand.MAIN_HAND);
            return ok;
        }
        return false;
    }

    /** 身上有没有方块可堵：返回背包下标（0..35），没有返回 -1。 */
    private static int findBlockSlot(MinecraftClient mc) {
        ClientPlayerEntity p = mc.player;
        if (p == null) {
            return -1;
        }
        var inventory = p.getInventory();
        for (int slot = 0; slot < 36; slot++) {
            ItemStack stack = inventory.getStack(slot);
            if (stack.isEmpty() || !(stack.getItem() instanceof BlockItem)) {
                continue;
            }
            return slot;
        }
        return -1;
    }

    /** 把背包里的方块换到快捷栏空位（没有空位就换到当前选中格）。 */
    private static int pullToHotbar(MinecraftClient mc, ClientPlayerEntity p, int invSlot) {
        var inventory = p.getInventory();
        int hotbar = -1;
        for (int i = 0; i < 9; i++) {
            if (inventory.getStack(i).isEmpty()) {
                hotbar = i;
                break;
            }
        }
        if (hotbar < 0) {
            hotbar = inventory.getSelectedSlot();
        }
        int handlerSlot = handlerSlot(p, invSlot);
        if (handlerSlot < 0 || mc.interactionManager == null) {
            return -1;
        }
        mc.interactionManager.clickSlot(p.currentScreenHandler.syncId, handlerSlot, hotbar,
                SlotActionType.SWAP, p);
        Hotbar.select(mc, hotbar);
        return hotbar;
    }

    private static int handlerSlot(ClientPlayerEntity p, int invIndex) {
        for (var slot : p.currentScreenHandler.slots) {
            if (slot.inventory == p.getInventory() && slot.getIndex() == invIndex) {
                return slot.id;
            }
        }
        return -1;
    }

    /** 出事别把机器人坑在洞里：能垫脚就垫脚逃，逃不掉就大声说清楚。 */
    private static void abort(MinecraftClient mc, String why) {
        DeepseekCompanionClient.LOGGER.warn("[XiaoD] shelter failed: {} (phase {})", why, phase);
        MinecraftClient client = MinecraftClient.getInstance();
        ClientPlayerEntity p = client.player;
        boolean below = p != null && p.getBlockPos().getY() < startFeetY;
        cancel(mc);
        if (below && p != null) {
            // 还在洞里：重新进 LEAVE，目标是爬回地面
            phase = Phase.LEAVE;
            phaseSince = System.currentTimeMillis();
            escapeAttempts++;
            BotBrain.tell("躲雨没躲成（" + why + "），先爬出去");
            return;
        }
        BotBrain.tell("今晚不躲了（" + why + "）");
    }
}
