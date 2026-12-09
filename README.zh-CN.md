# Z2L's leakfix

[English](README.md) | **简体中文**

一个客户端侧的小型 NeoForge 模组：在切换维度、离开世界或切换存档时，清理已知会残留的静态缓存。
它是为一个特定的 Minecraft 1.21.1 整合包写的——在两个存档之间来回切换时，旧的 `ClientLevel` /
`LocalPlayer` / `IntegratedServer` 会缓慢累积，最终耗尽内存。

模组不改变游戏玩法。所有清理都基于反射，并用 `try/catch` 包裹；失败时只会输出一条
`z2l-leakfix` WARN 日志（`FAIL ...`），不会导致崩溃。

## 环境要求

- Minecraft 1.21.1
- NeoForge 21.1.x
- Java 21 或更高版本
- 仅客户端（单机 / 内置服务器）

## 修复内容

客户端缓存：

- **Presence Footsteps** —— 未加载世界遗留的延迟音效队列
- **Flywheel / Create** —— 以 `VirtualRenderWorld` 为 key 的 `LevelAttached` 缓存
- **Sophisticated Core** —— 静态 `lastRequestedMenu`
- **Quark** —— 单例渲染器上缓存的 `ToretoiseModel.entity`
- **Xaero's Minimap / World Map** —— `lastRenderEntity` 与 `MinimapWriter.prevWorld`
- **YesSteveModel** —— 静态玩家模型缓存，以及模型界面的 10 个静态预览模型
- **Touhou Little Maid** —— 单例渲染器上缓存的 `currentAnimatable`
- **Immersive Melodies** —— 静态 `MelodyProgressManager.progress` 表

内置服务器缓存（单机切换存档）：

- **Tom's Simple Storage** —— `WorldStates.cableNetworks` / `trackers`
- **Create: New Age** —— `NetworkTicker.networks`
- **Create** —— `BrassTunnelBlockEntity.distributed` / `full`

服务器运行时，服务端 Map 会在服务端线程上清理，且只删除属于旧服务器的条目；当前存档（包括它的
所有维度）的条目永远不会被触碰。

## 切换维度

切换维度（主世界、下界、末地或模组维度）时，内置服务器并不会重启，但 `Minecraft.level` 会换成
新的 `ClientLevel`。模组会把这次变化当作一次世界切换，清理仍指向旧维度的客户端缓存（Flywheel 的
虚拟世界、Xaero 的 `prevWorld` / `lastRenderEntity`、YesSteveModel 预览模型、女仆渲染器缓存、
Immersive Melodies 进度表、Presence Footsteps 待播放音效），让旧维度和其中的玩家可以被 GC 回收。

服务端缓存只清理属于旧服务器的条目，当前存档的其他维度不会被动到，因此跨维度机械装置和传送逻辑
不受影响。

## 工作原理

一个守护线程轮询 `Minecraft.level`。当它变化时——切换维度、回到标题界面或加载另一个存档——
模组等待 1.5 秒，然后在客户端线程执行一次清理；并在 5 秒、10 秒、20 秒时重复执行，以覆盖之后
才创建的对象。可选的服务端清理通过 `MinecraftServer.execute` 投递到服务端线程。

## 注意事项

- 字段名与开发时对应的模组版本绑定。模组更新后，某项清理可能失效；日志中会出现一条
  `z2l-leakfix` WARN 日志（`FAIL ...`），除此之外不会有其他影响。
- 本模组仅作用于客户端，不影响专用服务器。
- 不会触碰 Create 机械装置 / Create Aeronautics 跨维度列车，也不会改动 Xaero 地图传送。

## 构建

仓库已包含 Gradle wrapper 以及 `libs/` 下两个仅用于编译的 NeoForge API jar，可以离线构建：

```
./gradlew build
```

产物位于 `build/libs/z2l-leakfix-1.0.1.jar`。

构建需要 JDK 21 或更高版本；编译器目标为 Java 21 字节码（`--release 21`）。

## 许可证

MIT，见 [LICENSE](LICENSE)。
