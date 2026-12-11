package com.z2l.leakfix;

import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * 全部通过反射访问 Minecraft / 模组类，避免编译期依赖。
 * 维度切换后会在 2s/5s/10s/20s 各清理一次，覆盖延迟注册的缓存。
 */
public final class LeakCleaner {
    private static final Logger LOGGER = LoggerFactory.getLogger("z2l-leakfix");

    private static final int[] CLEAN_DELAYS_MS = {2000, 5000, 10000, 20000};
    private static final ScheduledExecutorService SCHEDULER =
            Executors.newSingleThreadScheduledExecutor(r -> {
                Thread t = new Thread(r, "z2l-leakfix-clean");
                t.setDaemon(true);
                return t;
            });
    private static final List<ScheduledFuture<?>> PENDING = new ArrayList<>();

    private static String lastWatchFailure;

    private static final String[][] STALE_PLAYER_MAPS = {
            {"slimeknights.mantle.util.OffhandCooldownTracker", "TRACKERS"},
            {"slimeknights.tconstruct.tools.logic.EquipmentChangeWatcher", "CLIENT_WATCHERS"}
    };

    private static final String[][] STALE_STATIC_FIELDS = {
            {"net.p3pp3rf1y.sophisticatedcore.client.LinkerCraftingDiagnostics", "lastRequestedMenu"}
    };

    private LeakCleaner() {
    }

    private static void log(String msg) {
        LOGGER.info(msg);
    }

    private static void debug(String msg) {
        LOGGER.debug(msg);
    }

    private static void warn(String msg) {
        LOGGER.warn(msg);
    }

    public static void watchLoop() {
        Object lastLevel = null;
        while (true) {
            try {
                Thread.sleep(500L);
                Class<?> mcClass = Class.forName("net.minecraft.client.Minecraft");
                Object mc = mcClass.getMethod("getInstance").invoke(null);
                if (mc == null) {
                    continue;
                }
                Object level = mcClass.getField("level").get(mc);
                if (level != lastLevel) {
                    lastLevel = level;
                    scheduleCleanups(mc, mcClass, level);
                }
            } catch (Throwable t) {
                logWatchFailure(t);
            }
        }
    }

    /** 世界变化时重新排一批清理任务，先取消上一批，避免快速切换时任务叠加 */
    private static void scheduleCleanups(Object mc, Class<?> mcClass, Object level) {
        cancelPending();
        for (int delay : CLEAN_DELAYS_MS) {
            try {
                ScheduledFuture<?> future = SCHEDULER.schedule(() -> {
                    try {
                        mcClass.getMethod("execute", Runnable.class)
                                .invoke(mc, (Runnable) () -> clean(mc, level));
                    } catch (Throwable t) {
                        debug("clean dispatch failed: " + t);
                    }
                }, delay, TimeUnit.MILLISECONDS);
                synchronized (PENDING) {
                    PENDING.add(future);
                }
            } catch (Throwable t) {
                debug("schedule failed: " + t);
            }
        }
    }

    private static void cancelPending() {
        synchronized (PENDING) {
            for (ScheduledFuture<?> future : PENDING) {
                future.cancel(false);
            }
            PENDING.clear();
        }
    }

    /** 同一个错误只报一次，避免轮询线程每 500ms 刷一条 WARN */
    private static void logWatchFailure(Throwable t) {
        String message = t.getClass().getName() + ": " + t.getMessage();
        if (!message.equals(lastWatchFailure)) {
            lastWatchFailure = message;
            warn("watcher error: " + message);
        }
        LOGGER.debug("watcher error", t);
    }

    private static void clean(Object mc, Object currentLevel) {
        Object level = currentLevel;
        try {
            level = mc.getClass().getField("level").get(mc);
        } catch (Throwable ignored) {
        }
        debug("clean start, level=" + System.identityHashCode(level));
        for (String[] p : STALE_PLAYER_MAPS) {
            clearStalePlayers(p[0], p[1], mc);
        }
        for (String[] p : STALE_STATIC_FIELDS) {
            clearStaleObject(p[0], p[1], mc, level);
        }
        clearXaeroRadar(level);
        clearTouhouMaid();
        clearQuarkToretoise(mc, level);
        clearPresenceFootsteps(level);
        clearFlywheelLevelCaches(level);
        clearYsmPlayerCache(mc);
        clearServerWorldStates(mc);
        clearYsmPreviewModels(level);
        clearTouhouMaidRenderer(mc, level);
        clearXaeroWriterPrevWorld(level);
        clearImmersiveMelodies(level);
    }

    /** Xaero：lastModuleSessionPassed/radarSession/stateUpdater 都声明在父类，必须沿继承链找字段 */
    private static void clearXaeroRadar(Object currentLevel) {
        try {
            Object session = staticField("xaero.common.core.XaeroMinimapCore", "currentSession");
            Object wp = field(session, "lastModuleSessionPassed");
            Object radar = field(wp, "radarSession");
            Object updater = field(radar, "stateUpdater");
            if (updater == null) {
                return;
            }
            Object entity = field(updater, "lastRenderEntity");
            if (entity != null && !isCurrentLevel(entity, currentLevel)) {
                setField(updater, "lastRenderEntity", null);
                log("xaero lastRenderEntity cleared");
            }
        } catch (Throwable t) {
            warn("FAIL xaero: " + t);
        }
    }

    private static Object staticField(String className, String fieldName) throws Exception {
        Class<?> c = load(className);
        if (c == null) {
            return null;
        }
        Field f = findField(c, fieldName);
        f.setAccessible(true);
        return f.get(null);
    }

    /** 沿继承链查找字段（Xaero 的字段大多声明在父类里） */
    private static Field findField(Class<?> type, String fieldName) throws NoSuchFieldException {
        Class<?> c = type;
        while (c != null) {
            try {
                return c.getDeclaredField(fieldName);
            } catch (NoSuchFieldException e) {
                c = c.getSuperclass();
            }
        }
        throw new NoSuchFieldException(fieldName + " on " + type.getName());
    }

    /** 沿继承链查找方法（MinecraftServer.execute 声明在父类里） */
    private static Method findMethod(Class<?> type, String name, Class<?>... params)
            throws NoSuchMethodException {
        Class<?> c = type;
        while (c != null) {
            try {
                return c.getDeclaredMethod(name, params);
            } catch (NoSuchMethodException e) {
                c = c.getSuperclass();
            }
        }
        throw new NoSuchMethodException(name + " on " + type.getName());
    }

    private static Object field(Object target, String fieldName) throws Exception {
        if (target == null) {
            return null;
        }
        Field f = findField(target.getClass(), fieldName);
        f.setAccessible(true);
        return f.get(target);
    }

    private static void setField(Object target, String fieldName, Object value) throws Exception {
        if (target == null) {
            return;
        }
        Field f = findField(target.getClass(), fieldName);
        f.setAccessible(true);
        f.set(target, value);
    }

    private static boolean isCurrentLevel(Object entity, Object currentLevel) {
        if (entity == null || currentLevel == null) {
            return false;
        }
        try {
            Method m = entity.getClass().getMethod("level");
            return m.invoke(entity) == currentLevel;
        } catch (Throwable t) {
            try {
                return field(entity, "level") == currentLevel;
            } catch (Throwable t2) {
                return false;
            }
        }
    }

    private static Class<?> load(String name) {
        try {
            return Class.forName(name, false, LeakCleaner.class.getClassLoader());
        } catch (Throwable t) {
            return null;
        }
    }

    private static Object playerOf(Object mc) {
        try {
            return mc.getClass().getField("player").get(mc);
        } catch (Throwable t) {
            return null;
        }
    }

    private static void clearStalePlayers(String className, String fieldName, Object mc) {
        Class<?> c = load(className);
        if (c == null) {
            debug("skip " + className + " (class missing)");
            return;
        }
        try {
            Field f = findField(c, fieldName);
            f.setAccessible(true);
            Object o = f.get(null);
            if (!(o instanceof Map<?, ?> map)) {
                debug("skip " + className + "." + fieldName + " (not map)");
                return;
            }
            Object player = playerOf(mc);
            int before = map.size();
            map.entrySet().removeIf(e -> {
                Object k = e.getKey();
                if (k == null || k == player) {
                    return false;
                }
                return k.getClass().getName().equals("net.minecraft.client.player.LocalPlayer");
            });
            debug("map " + fieldName + ": " + before + " -> " + map.size());
        } catch (Throwable t) {
            warn("FAIL " + className + "." + fieldName + ": " + t);
        }
    }

    private static void clearStaleObject(String className, String fieldName, Object mc, Object currentLevel) {
        Class<?> c = load(className);
        if (c == null) {
            debug("skip " + className + " (class missing)");
            return;
        }
        try {
            Field f = findField(c, fieldName);
            f.setAccessible(true);
            Object cur = f.get(null);
            if (cur == null) {
                return;
            }
            Object player = playerOf(mc);
            String cn = cur.getClass().getName();
            boolean stale;
            Class<?> menuClass = load("net.minecraft.world.inventory.AbstractContainerMenu");

            if (cur == player) {
                stale = false;
            } else if (cn.equals("net.minecraft.client.player.LocalPlayer")) {
                stale = true;
            } else if (menuClass != null && menuClass.isInstance(cur)) {
                try {
                    stale = field(cur, "owner") != player;
                } catch (Throwable t) {
                    stale = true;
                }
            } else if (isEntity(cur)) {
                try {
                    Method m = cur.getClass().getMethod("level");
                    stale = m.invoke(cur) != currentLevel;
                } catch (Throwable t) {
                    stale = true;
                }
            } else {
                return;
            }
            if (stale) {
                f.set(null, null);
                log("cleared " + className + "." + fieldName + " (" + cn + ")");
            }
        } catch (Throwable t) {
            warn("FAIL " + className + "." + fieldName + ": " + t);
        }
    }

    private static boolean isEntity(Object o) {
        try {
            Class<?> ec = load("net.minecraft.world.entity.Entity");
            return ec != null && ec.isInstance(o);
        } catch (Throwable t) {
            return false;
        }
    }

    private static void clearTouhouMaid() {
        Class<?> c = load("com.github.tartaricacid.touhoulittlemaid.client.animation.gecko.AnimationManager");
        if (c == null) {
            debug("skip AnimationManager (class missing)");
            return;
        }
        try {
            Field f = c.getDeclaredField("MANAGER");
            f.setAccessible(true);
            Object mgr = f.get(null);
            if (mgr == null) {
                return;
            }
            int n = 0;
            for (Field mf : mgr.getClass().getDeclaredFields()) {
                if (mf.getType().getName().contains("AnimationEvent")) {
                    mf.setAccessible(true);
                    if (mf.get(mgr) != null) {
                        mf.set(mgr, null);
                        n++;
                    }
                }
            }
            if (n > 0) {
                log("touhoumaid cleared " + n + " animation fields");
            }
        } catch (Throwable t) {
            warn("FAIL touhoumaid: " + t);
        }
    }

    /** Quark：单例渲染器的 ToretoiseModel.entity 会一直抓着上次渲染的 Toretoise（进而抓着旧世界） */
    private static void clearQuarkToretoise(Object mc, Object currentLevel) {
        try {
            Object dispatcher = mc.getClass().getMethod("getEntityRenderDispatcher").invoke(mc);
            Object renderersObj = field(dispatcher, "renderers");
            if (!(renderersObj instanceof Map<?, ?> renderers)) {
                debug("skip quark (no renderers map)");
                return;
            }
            int n = 0;
            for (Object renderer : renderers.values()) {
                if (renderer == null || !renderer.getClass().getName()
                        .equals("org.violetmoon.quark.content.mobs.client.render.entity.ToretoiseRenderer")) {
                    continue;
                }
                Object model = field(renderer, "model");
                if (model == null) {
                    continue;
                }
                Object entity = field(model, "entity");
                if (entity != null && !isCurrentLevel(entity, currentLevel)) {
                    setField(model, "entity", null);
                    n++;
                }
            }
            if (n > 0) {
                log("quark ToretoiseModel.entity cleared " + n);
            }
        } catch (Throwable t) {
            warn("FAIL quark: " + t);
        }
    }

    /**
     * Presence Footsteps：DelayedSoundPlayer.pending 是 List&lt;PendingSound&gt;，
     * 每个 PendingSound.location 是一个 LivingEntity（已用 1.12.0-beta.1 的 class 文件确认），
     * 因此可以用实体的 level() 判断是否属于旧世界。切世界后队列里剩下的必然全是旧实体，直接丢弃。
     */
    @SuppressWarnings("unchecked")
    private static void clearPresenceFootsteps(Object currentLevel) {
        Class<?> c = load("eu.ha3.presencefootsteps.PresenceFootsteps");
        if (c == null) {
            debug("skip PresenceFootsteps (class missing)");
            return;
        }
        try {
            Object instance = c.getMethod("getInstance").invoke(null);
            Object engine = field(instance, "engine");
            Object isolator = field(engine, "isolator");
            Object acoustics = field(isolator, "acoustics");
            Object soundPlayer = field(acoustics, "soundPlayer");
            Object pendingObj = field(soundPlayer, "pending");
            if (!(pendingObj instanceof List<?> pending)) {
                debug("skip PF pending (not a list)");
                return;
            }
            List<Object> keep = new ArrayList<>();
            int dropped = 0;
            for (Object sound : pending) {
                Object location;
                try {
                    location = field(sound, "location");
                } catch (Throwable t) {
                    location = null;
                }
                if (location != null && isCurrentLevel(location, currentLevel)) {
                    keep.add(sound);
                } else {
                    dropped++;
                }
            }
            if (dropped > 0) {
                List<Object> raw = (List<Object>) pendingObj;
                raw.clear();
                raw.addAll(keep);
                log("PF pending: dropped " + dropped + ", kept " + keep.size());
            }
        } catch (Throwable t) {
            warn("FAIL PresenceFootsteps: " + t);
        }
    }

    /**
     * Flywheel：LevelAttached 是强引用 Guava 缓存。Create 的 ClientContraption 会为每个机械装置创建
     * VirtualRenderWorld 作为 key，旧世界的条目永远不淘汰 → 拖住旧 ClientLevel。
     * 这里遍历所有 LevelAttached 实例，只清掉 key 不属于当前世界的条目。
     */
    private static void clearFlywheelLevelCaches(Object currentLevel) {
        try {
            Class<?> laClass = load("dev.engine_room.flywheel.lib.util.LevelAttached");
            if (laClass == null) {
                debug("skip flywheel (class missing)");
                return;
            }
            Object all = staticField("dev.engine_room.flywheel.lib.util.LevelAttached", "ALL");
            if (!(all instanceof Iterable<?> refs)) {
                debug("skip flywheel (no ALL deque)");
                return;
            }
            Class<?> cacheIface = load("com.google.common.cache.Cache");
            Class<?> vwClass = load("com.simibubi.create.foundation.virtualWorld.VirtualRenderWorld");
            Method asMap = cacheIface == null ? null : cacheIface.getMethod("asMap");
            Method invalidate = cacheIface == null ? null
                    : cacheIface.getMethod("invalidate", Object.class);
            List<Object> attachedList = new ArrayList<>();
            for (Object ref : refs) {
                if (ref instanceof java.lang.ref.Reference<?> r) {
                    Object attached = r.get();
                    if (attached != null) {
                        attachedList.add(attached);
                    }
                }
            }
            int removed = 0;
            for (Object attached : attachedList) {
                Object cache = field(attached, "cache");
                if (cache == null) {
                    continue;
                }
                Map<?, ?> map;
                try {
                    if (asMap != null && cacheIface.isInstance(cache)) {
                        map = (Map<?, ?>) asMap.invoke(cache);
                    } else {
                        Method m = cache.getClass().getMethod("asMap");
                        m.setAccessible(true);
                        map = (Map<?, ?>) m.invoke(cache);
                    }
                } catch (Throwable t) {
                    continue;
                }
                List<Object> keys = new ArrayList<>(map.keySet());
                for (Object key : keys) {
                    if (key == null || key == currentLevel) {
                        continue;
                    }
                    boolean stale = false;
                    if (vwClass != null && vwClass.isInstance(key)) {
                        Object backing = null;
                        try {
                            backing = field(key, "level");
                        } catch (Throwable ignored) {
                        }
                        stale = backing != currentLevel;
                    } else if (key.getClass().getName()
                            .equals("net.minecraft.client.multiplayer.ClientLevel")) {
                        stale = true;
                    }
                    if (!stale) {
                        continue;
                    }
                    try {
                        if (invalidate != null && cacheIface.isInstance(cache)) {
                            invalidate.invoke(cache, key);
                        } else {
                            Method m = cache.getClass().getMethod("invalidate", Object.class);
                            m.setAccessible(true);
                            m.invoke(cache, key);
                        }
                        removed++;
                    } catch (Throwable ignored) {
                    }
                }
            }
            if (removed > 0) {
                log("flywheel LevelAttached: removed " + removed + " stale entries");
            }
        } catch (Throwable t) {
            warn("FAIL flywheel: " + t);
        }
    }

    /** YesSteveModel：静态渲染器缓存了上一次渲染的 LocalPlayer 模型（安全可置空，渲染时会自动重建） */
    private static void clearYsmPlayerCache(Object mc) {
        Class<?> holder = load("com.elfmcys.yesstevemodel.oooO0Ooo0oOOOOooOoo00Oo0");
        if (holder == null) {
            debug("skip YSM (class missing)");
            return;
        }
        try {
            Object renderer = staticField(holder.getName(), "OO000o0ooOooooOOOOO0Ooo0");
            Object wrapper = field(renderer, "oOo0OO0O0o000OO0O000oo0o");
            if (wrapper == null) {
                return;
            }
            Object cachedPlayer = null;
            try {
                cachedPlayer = field(wrapper, "oOOO00ooO0oOOoOOo0OoOOOo");
            } catch (Throwable ignored) {
            }
            Object currentPlayer = playerOf(mc);
            if (cachedPlayer != currentPlayer) {
                setField(renderer, "oOo0OO0O0o000OO0O000oo0o", null);
                log("YSM cached player model cleared");
            }
        } catch (Throwable t) {
            warn("FAIL YSM: " + t);
        }
    }

    /**
     * 单机存档切换：旧的 IntegratedServer 被两个静态 Map 以 ServerLevel 为 key 钉住：
     * - Tom's Simple Storage: com.tom.storagemod.util.WorldStates.cableNetworks
     * - Create: New Age: org.antarcticgardens.cna...NetworkTicker.networks
     * 服务器还活着时在服务端线程上操作，只移除属于旧服务器的 Level；不在世界时直接全清。
     */
    private static void clearServerWorldStates(Object mc) {
        Object server = null;
        try {
            server = mc.getClass().getMethod("getSingleplayerServer").invoke(mc);
        } catch (Throwable ignored) {
        }
        final Object currentServer = server;
        final Runnable task = () -> clearServerMaps(currentServer);
        if (server != null) {
            boolean running = true;
            try {
                running = (Boolean) findMethod(server.getClass(), "isRunning").invoke(server);
            } catch (Throwable ignored) {
            }
            if (running) {
                try {
                    findMethod(server.getClass(), "execute", Runnable.class).invoke(server, task);
                    return;
                } catch (Throwable ignored) {
                }
            }
        }
        task.run();
    }

    private static void clearServerMaps(Object currentServer) {
        try {
            Class<?> ws = load("com.tom.storagemod.util.WorldStates");
            if (ws != null) {
                int levels = removeStaleLevels(staticField(ws.getName(), "cableNetworks"), currentServer);
                int trackers = 0;
                Object trackerMap = staticField(ws.getName(), "trackers");
                if (currentServer == null && trackerMap instanceof Map<?, ?> tm) {
                    trackers = tm.size();
                    tm.clear();
                }
                if (levels + trackers > 0) {
                    log("toms-storage: removed " + levels + " levels, " + trackers + " trackers");
                }
            }
        } catch (Throwable t) {
            warn("FAIL toms-storage: " + t);
        }
        try {
            Class<?> nt = load("org.antarcticgardens.cna.content.electricity.network.NetworkTicker");
            if (nt != null) {
                int levels = removeStaleLevels(staticField(nt.getName(), "networks"), currentServer);
                if (levels > 0) {
                    log("cna NetworkTicker: removed " + levels + " levels");
                }
            }
        } catch (Throwable t) {
            warn("FAIL cna: " + t);
        }
        try {
            Class<?> tunnel = load("com.simibubi.create.content.logistics.tunnel.BrassTunnelBlockEntity");
            if (tunnel != null) {
                int distributed = removeStaleTunnelEntries(
                        staticField(tunnel.getName(), "distributed"), currentServer);
                int full = removeStaleTunnelEntries(
                        staticField(tunnel.getName(), "full"), currentServer);
                if (distributed + full > 0) {
                    log("create BrassTunnel: removed " + distributed + " distributed, " + full + " full");
                }
            }
        } catch (Throwable t) {
            warn("FAIL create tunnel: " + t);
        }
    }

    /** 移除 Map 中属于旧服务器的 Level key（key 为 null 或取不到 server 时跳过） */
    private static int removeStaleLevels(Object mapObj, Object currentServer) {
        if (!(mapObj instanceof Map<?, ?> map)) {
            return 0;
        }
        int removed = 0;
        for (Object key : new ArrayList<>(map.keySet())) {
            if (key == null) {
                continue;
            }
            try {
                Object server = key.getClass().getMethod("getServer").invoke(key);
                if (server != currentServer) {
                    map.remove(key);
                    removed++;
                }
            } catch (Throwable ignored) {
            }
        }
        return removed;
    }

    /** YSM：模型选择界面的 10 个静态预览模型在构造时绑定了当时的 ClientLevel（fake player），切存档后重建 */
    private static void clearYsmPreviewModels(Object currentLevel) {
        if (currentLevel == null) {
            return;
        }
        Class<?> screen = load("com.elfmcys.yesstevemodel.O0o0Oo0Oo0Ooo0oO000o0OOO");
        if (screen == null) {
            return;
        }
        try {
            Object slotsObj = staticField(screen.getName(), "OO000o0ooOooooOOOOO0Ooo0");
            if (!(slotsObj instanceof Object[] slots) || slots.length == 0) {
                return;
            }
            Class<?> modelClass = load("com.elfmcys.yesstevemodel.OO0oooOoOo0OOOOoo0o0oo0o");
            if (modelClass == null) {
                return;
            }
            Constructor<?> ctor = modelClass.getDeclaredConstructor();
            ctor.setAccessible(true);
            int replaced = 0;
            for (int i = 0; i < slots.length; i++) {
                Object model = slots[i];
                boolean stale = model == null;
                if (!stale) {
                    Object fake = null;
                    try {
                        fake = field(model, "oOOO00ooO0oOOoOOo0OoOOOo");
                    } catch (Throwable ignored) {
                    }
                    stale = fake == null || !isCurrentLevel(fake, currentLevel);
                }
                if (stale) {
                    slots[i] = ctor.newInstance();
                    replaced++;
                }
            }
            if (replaced > 0) {
                log("YSM preview models replaced " + replaced);
            }
        } catch (Throwable t) {
            warn("FAIL YSM preview: " + t);
        }
    }

    /** 车万女仆：单例渲染器 currentAnimatable 缓存了上一次渲染的女仆（连同旧世界） */
    private static void clearTouhouMaidRenderer(Object mc, Object currentLevel) {
        try {
            Object dispatcher = mc.getClass().getMethod("getEntityRenderDispatcher").invoke(mc);
            Object renderersObj = field(dispatcher, "renderers");
            if (!(renderersObj instanceof Map<?, ?> renderers)) {
                return;
            }
            int cleared = 0;
            for (Object renderer : renderers.values()) {
                if (renderer == null || !renderer.getClass().getName().equals(
                        "com.github.tartaricacid.touhoulittlemaid.client.renderer.entity.EntityMaidRenderer")) {
                    continue;
                }
                Object gecko = field(renderer, "geckoEntityMaidRenderer");
                if (gecko == null) {
                    continue;
                }
                Object animatable = field(gecko, "currentAnimatable");
                if (animatable == null) {
                    continue;
                }
                Object entity = null;
                try {
                    entity = field(animatable, "entity");
                } catch (Throwable ignored) {
                    try {
                        entity = field(animatable, "maid");
                    } catch (Throwable ignored2) {
                    }
                }
                if (entity == null || !isCurrentLevel(entity, currentLevel)) {
                    setField(gecko, "currentAnimatable", null);
                    cleared++;
                }
            }
            if (cleared > 0) {
                log("touhoulittlemaid currentAnimatable cleared " + cleared);
            }
        } catch (Throwable t) {
            warn("FAIL touhoulittlemaid: " + t);
        }
    }

    /** Xaero 世界地图：旧 WaypointWorld 的 MinimapWriter.prevWorld 仍引用旧 ClientLevel */
    private static void clearXaeroWriterPrevWorld(Object currentLevel) {
        try {
            Object support = staticField("xaero.map.mods.SupportMods", "xaeroMinimap");
            Object world = field(support, "mouseBlockWaypointWorld");
            Object container = fieldOrGetter(world, "container", "getContainer");
            Object session = field(container, "session");
            Object processor = field(session, "processor");
            Object writer = field(processor, "minimapWriter");
            Object prevWorld = field(writer, "prevWorld");
            if (prevWorld != null && prevWorld != currentLevel) {
                setField(writer, "prevWorld", null);
                log("xaero MinimapWriter.prevWorld cleared");
            }
        } catch (Throwable t) {
            warn("FAIL xaero writer: " + t);
        }
    }

    /** Immersive Melodies：静态进度表以 Entity 为 key，旧世界实体会一直被保留 */
    private static void clearImmersiveMelodies(Object currentLevel) {
        Class<?> mgrClass = load("immersive_melodies.client.MelodyProgressManager");
        if (mgrClass == null) {
            return;
        }
        try {
            Object manager = staticField(mgrClass.getName(), "INSTANCE");
            Object mapObj = field(manager, "progress");
            if (!(mapObj instanceof Map<?, ?> map) || map.isEmpty()) {
                return;
            }
            int removed = 0;
            for (Object key : new ArrayList<>(map.keySet())) {
                if (key == null || !isCurrentLevel(key, currentLevel)) {
                    map.remove(key);
                    removed++;
                }
            }
            if (removed > 0) {
                log("immersive_melodies progress cleared " + removed);
            }
        } catch (Throwable t) {
            warn("FAIL immersive_melodies: " + t);
        }
    }

    private static Object fieldOrGetter(Object target, String fieldName, String getterName) throws Exception {
        if (target == null) {
            return null;
        }
        try {
            return field(target, fieldName);
        } catch (NoSuchFieldException e) {
            Method m = findMethod(target.getClass(), getterName);
            m.setAccessible(true);
            return m.invoke(target);
        }
    }

    /** Create 黄铜隧道：静态 distributed/full 表以 (BlockEntity, Direction) Pair 为 key，会留下旧世界方块实体 */
    private static int removeStaleTunnelEntries(Object collectionObj, Object currentServer) {
        if (collectionObj instanceof Map<?, ?> map) {
            int removed = 0;
            for (Object key : new ArrayList<>(map.keySet())) {
                if (tunnelPairIsStale(key, currentServer)) {
                    map.remove(key);
                    removed++;
                }
            }
            return removed;
        }
        if (collectionObj instanceof java.util.Set<?> set) {
            int removed = 0;
            for (Object key : new ArrayList<>(set)) {
                if (tunnelPairIsStale(key, currentServer)) {
                    set.remove(key);
                    removed++;
                }
            }
            return removed;
        }
        return 0;
    }

    private static boolean tunnelPairIsStale(Object pair, Object currentServer) {
        if (pair == null) {
            return true;
        }
        Object blockEntity = null;
        try {
            blockEntity = findMethod(pair.getClass(), "getLeft").invoke(pair);
        } catch (Throwable ignored) {
        }
        if (blockEntity == null) {
            try {
                blockEntity = field(pair, "left");
            } catch (Throwable ignored) {
            }
        }
        if (blockEntity == null) {
            return false;
        }
        Object level = null;
        try {
            level = findMethod(blockEntity.getClass(), "getLevel").invoke(blockEntity);
        } catch (Throwable ignored) {
        }
        if (level == null) {
            try {
                level = field(blockEntity, "level");
            } catch (Throwable ignored) {
            }
        }
        if (level == null) {
            return true;
        }
        try {
            Object server = findMethod(level.getClass(), "getServer").invoke(level);
            return server != currentServer;
        } catch (Throwable t) {
            return false;
        }
    }
}
