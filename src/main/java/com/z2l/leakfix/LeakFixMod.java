package com.z2l.leakfix;

import net.neoforged.api.distmarker.Dist;
import net.neoforged.fml.common.Mod;

/**
 * Z2L's leakfix：客户端泄漏修复。
 * 用守护线程轮询 Minecraft.level，变化后在客户端主线程清理已知的静态缓存；
 * 服务端侧静态表通过 MinecraftServer.execute 投递到服务端线程清理。
 * 不触碰 Create contraption 与 Xaero 传送逻辑。
 */
@Mod(value = "z2l_leakfix", dist = Dist.CLIENT)
public class LeakFixMod {
    public LeakFixMod() {
        Thread t = new Thread(LeakCleaner::watchLoop, "z2l-leakfix-watch");
        t.setDaemon(true);
        t.start();
    }
}
