# SPIHelper · Forge 1.20.1 启动服务指南

想在 Forge 扫描模组前运行一段代码，优先看 [ITransformationService.initialize()](#itransformationservice)。想在客户端更早接手加载窗口，看 [ImmediateWindowProvider](#immediatewindowprovider)。想让 Forge 发现额外的模组或依赖，分别看 [IModLocator](#imodlocator) 和 [IDependencyLocator](#idependencylocator)。

本文面向模组作者，覆盖 ModDirTransformerDiscoverer 从 `mods/` 识别的全部四种 SPI。代码以 Java 17、Minecraft 1.20.1、Forge 47.4.32、ModLauncher 10.0.9、ForgeSPI 7.0.1 和 SecureJarHandler 2.1.10 为准。可以把需要的实现放进自己的项目，无需依赖 SPIHelper。

**本仓库的 `src/main`** 只[注册了早期窗口服务](src/main/resources/META-INF/services/net.minecraftforge.fml.loading.ImmediateWindowProvider)，演示[一次性早期加载与 SelfClean](#一次性早期加载与-selfclean)。下文的[常规实现](#从零注册服务)使用独立的示例 JAR，四种服务可以分别使用。

## 四种 SPI 的作用和优先级

这四个接口都没有可调的数字优先级。表中顺序表示一次正常客户端启动里，加载器**最早开始处理**各类服务的顺序。不同服务的回调会交错。

| 顺序 | 接口 | 适用场景 | 多个实现怎么选 |
| --- | --- | --- | --- |
| 1 | [`ImmediateWindowProvider`](#immediatewindowprovider) | 创建早期窗口、显示加载进度、把窗口交给游戏 | 仅启用早期窗口的客户端会查找。取第一个 `name()` 与配置完全相同的实现 |
| 2 | [`ITransformationService`](#itransformationservice) | 检查启动环境、处理启动参数、提前初始化、提供模块资源或字节码转换器 | 所有有效服务参与。按 `name()` 建表，重名会导致启动失败，同阶段先后无保证 |
| 3 | [`IModLocator`](#imodlocator) | 从额外目录、自定义路径等来源提交首批模组候选 | 依次调用全部定位器，保留服务枚举顺序 |
| 4 | [`IDependencyLocator`](#idependencylocator) | 根据已发现的文件补充依赖，如 Jar-in-Jar | 首轮去重成功后依次调用。后面的定位器能看到前面补进来的文件 |

### 同类服务谁先执行

- JDK 17 的 `ServiceLoader.load(layer, type)` 先查当前层，再深度优先查父层。从 SERVICE 开始时，SERVICE 里的实现先于 BOOT 里的实现被枚举。
- **同一层的不同模块之间没有固定顺序。** 同一模块给同一接口声明多个实现时，按模块描述符中的实现列表枚举。例如 `provides S with A, B` 先枚举 A 再枚举 B。自动模块看服务文件生成的列表。
- 两类定位器保留上述顺序。ModLauncher 把转换服务按名称存入 `serviceLookup`，不能用枚举顺序推算它们的回调顺序。自己的两步操作如果需要严格先后，可以放在同一个回调中依次执行。
- `mods.toml` 的 `BEFORE` / `AFTER`、事件总线的 `EventPriority` 和 JAR 文件名前缀都不能给这四种 SPI 排序。`ModsFolderLocator` 的文件名排序只影响它自己返回的普通模组候选。

### 启动时序

```text
BOOT 中的 ITransformerDiscoveryService.candidates()
  └─ ModDirTransformerDiscoverer 扫描 mods/，记录 found
构建 SERVICE 层
  ├─ earlyInitialization() → 按条件选择并初始化早期窗口
  └─ 枚举 ITransformationService，按 name() 收集
转换服务按阶段执行，一个阶段全部完成后再进入下一阶段
  onLoad() → 校验 → arguments() → 解析参数 → argumentValues() → initialize()
  beginScanning()
    └─ 其中一个服务是 fml，它的 beginScanning() 进入模组发现
       ① 实例化全部 IModLocator，调用各自的 initArguments()
       ② 实例化全部 IDependencyLocator，调用各自的 initArguments()
       ③ IModLocator.scanMods() → 第一次去重
       ④ 去重成功 → IDependencyLocator.scanMods(快照) → 再次去重
构建 PLUGIN 层 → completeScan() → 汇总 GAME 资源 → transformers()
构建 GAME 层 → 启动游戏，按需转换被加载的类
```

**如果代码必须先于模组扫描执行，放在转换服务的 `initialize()`。** ModLauncher 完成所有转换服务的初始化后才开始扫描。Forge 自己的 `FMLServiceProvider` 也实现了 `ITransformationService`，名称是 `fml`。你的 `beginScanning()` 可能排在它前面，也可能排在两类定位器都跑完之后。同理，在自己的 `initialize()` 内也不能假设 `fml.initialize()` 已经执行。

完整启动流程见 Launcher.run。转换服务的阶段划分见 TransformationServicesHandler。跟进 FML 的扫描逻辑时，可以从 FMLLoader.beginModScan 读到 ModDiscoverer。

## 从零注册服务

Java 的 SPI（Service Provider Interface，服务提供者接口）机制让加载器能按接口找到实现。Forge 和 ModLauncher 已经提供接口并负责调用。作者编写实现类，把声明打进 JAR，启动时由 `ServiceLoader` 查找实现。纯服务 JAR 无需 `@Mod` 或 `mods.toml`。

### 1. 选择打包方式

| 目标 | 做法 |
| --- | --- |
| 只提供启动服务 | 用下文的独立服务 JAR。已有纯服务项目可以直接用 `src/main` |
| 同时发布启动服务和普通模组 | 可把两者拆成两个 JAR，分别放进 `mods/`，普通模组保留自己的 `mods.toml` 和 `@Mod` |
| 同一个 JAR 只需要做一次早期工作，随后作为普通模组加载 | 见[本仓库的 SelfClean 用法](#一次性早期加载与-selfclean) |
| 同一个 JAR 要同时保留服务与普通模组 | 见 [SPIFix 原理与验证](SPIFix.md) 和[平铺单 JAR 适配步骤](SPIFix-flat.md) |

为什么要区分这几种做法？`ModDirTransformerDiscoverer` 只扫 `mods/` 直属的非空、以小写 `.jar` 结尾的普通文件。它通过 `SecureJar` 读取模块描述符的 `provides`，每命中一种支持的接口，就把接口名和路径记入 `found`。此时只读取声明，尚未调用实现。

没有显式描述符时，SecureJarHandler 在内存中构造自动模块描述符，原 JAR 不会被改写。`ModuleLayerHandler` 取 JAR 的模块名建立 SERVICE 层。`NamedPath` 里的接口名、Java 模块名、服务的 `name()` 和普通模组的 `modId` 各有用途。

随后 `ModsFolderLocator` 会按 `allExcluded()` 跳过这些路径。**只要服务声明命中，即使窗口实现没被选中，同一个 JAR 里的 `mods.toml` 也会被默认目录扫描跳过。** 仅改模块名或添加 `@Mod` 无法改变这一步。

模块层的父子关系决定了依赖方向。SERVICE 和 PLUGIN 的父层都是 BOOT，GAME 的父层是 PLUGIN 和 SERVICE。早期实现应只直接引用当时可见的类，把 Minecraft 游戏类和普通模组逻辑留在 GAME。

### 2. 新建示例源码集

要在本项目复现，先在测试副本的 [build.gradle](build.gradle) 末尾追加以下 Groovy 配置。它复用 Forge 的编译依赖，`spiDemoJar` 只打包 `src/spiDemo`，不会混入 `src/main` 的服务或普通模组资源。

```groovy
def spiDemo = sourceSets.create('spiDemo') {
    compileClasspath += sourceSets.main.compileClasspath
}

tasks.register('spiDemoJar', Jar) {
    archiveClassifier = 'services'
    from spiDemo.output
    manifest.attributes('Automatic-Module-Name': 'spihelper.demo')
}
```

按下面的目录放文件。四个 Java 文件的完整内容见下一节。只用一种服务时，保留对应的 Java 文件和注册文件即可。

```text
src/spiDemo/
├─ java/example/spi/
│  ├─ DemoWindow.java
│  ├─ DemoTransform.java
│  ├─ DemoModLocator.java
│  └─ DemoDependencyLocator.java
└─ resources/META-INF/services/
   ├─ net.minecraftforge.fml.loading.ImmediateWindowProvider
   ├─ cpw.mods.modlauncher.api.ITransformationService
   ├─ net.minecraftforge.forgespi.locating.IModLocator
   └─ net.minecraftforge.forgespi.locating.IDependencyLocator
```

### 3. 填写服务声明

每个文件的文件名是**接口全名**，内容是**实现类全名**。下面右列每一项都单独写入左列对应的文件。

| `META-INF/services/` 下的文件名 | 文件内容 |
| --- | --- |
| `net.minecraftforge.fml.loading.ImmediateWindowProvider` | `example.spi.DemoWindow` |
| `cpw.mods.modlauncher.api.ITransformationService` | `example.spi.DemoTransform` |
| `net.minecraftforge.forgespi.locating.IModLocator` | `example.spi.DemoModLocator` |
| `net.minecraftforge.forgespi.locating.IDependencyLocator` | `example.spi.DemoDependencyLocator` |

- 本例使用自动模块。实现类声明为 `public`，提供公开无参构造器。示例没有显式构造器，编译器会生成一个。
- 注册文件使用 UTF-8 无 BOM，文件名不加 `.txt`，类名不加 `.class`。同一接口有多个实现时每行一个，合并 JAR 时保留所有需要的行。
- 如果已经有根级 `module-info.class`，在 `module-info.java` 里声明所需的 `requires` 和每项 `provides`，例如 `provides cpw.mods.modlauncher.api.ITransformationService with example.spi.DemoTransform;`。此版本读取显式描述符时不会再合并服务文件。完整的显式模块构建例子见 [SPIFix-flat.md](SPIFix-flat.md)。
- `ITransformerDiscoveryService` 在 BOOT 层查找。`ILaunchPluginService` 与单独注册的 `ITransformer` 也不在这四项中。仅写它们的服务文件无法让 `mods/` 下的 JAR 进入这条发现路径。

## 四种 SPI 的完整示例

### ImmediateWindowProvider

**入口**　`ImmediateWindowHandler.load()` 在 SERVICE 建好后、枚举转换服务前运行。它只在 `forgeclient`、`forgeclientuserdev`、`forgeclientdev` 且启用早期窗口时查找实现。专用服务器和数据生成不会走这个入口。

**选择规则**　要让下面的实现真正接管窗口，在实例的 `config/fml.toml` 中设置这两个已有配置项。默认提供者名为 `fmlearlywindow`。

```toml
earlyWindowControl = true
earlyWindowProvider = "spi_demo_window"
```

Forge 先实例化候选，再比较 `name()`，找到第一个匹配项就停止。未匹配的类可能已经执行静态初始化和构造器，只有选中的实现会收到窗口的 `initialize()`。关闭、跳过或找不到匹配项时使用 `DummyProvider`。

`DemoWindow.java` 复用了 Forge 47.4.32 的 `DisplayWindow`。仅在选中后创建实际窗口，返回有效的 `Runnable`，并委托窗口接管、帧缓冲、加载覆盖层和模块可读性等操作。若要做客户端早期准备，可以从 `initialize()` 的日志位置开始。

```java
package example.spi;

import net.minecraftforge.fml.earlydisplay.DisplayWindow;
import net.minecraftforge.fml.loading.ImmediateWindowProvider;
import java.util.Optional;
import java.util.function.*;

public final class DemoWindow implements ImmediateWindowProvider {
    private DisplayWindow window;

    @Override public String name() { return "spi_demo_window"; }

    @Override public Runnable initialize(String[] args) {
        System.out.println("[SPI] window.initialize");
        window = new DisplayWindow();
        return window.initialize(args);
    }

    @Override public long setupMinecraftWindow(IntSupplier width, IntSupplier height,
            Supplier<String> title, LongSupplier monitor) {
        return window.setupMinecraftWindow(width, height, title, monitor);
    }

    @Override public boolean positionWindow(Optional<Object> monitor, IntConsumer width,
            IntConsumer height, IntConsumer x, IntConsumer y) {
        return window.positionWindow(monitor, width, height, x, y);
    }

    @Override public void updateFramebufferSize(IntConsumer width, IntConsumer height) {
        window.updateFramebufferSize(width, height);
    }

    @Override public <T> Supplier<T> loadingOverlay(Supplier<?> mc, Supplier<?> resources,
            Consumer<Optional<Throwable>> onError, boolean fade) {
        return window.loadingOverlay(mc, resources, onError, fade);
    }

    @Override public void updateModuleReads(ModuleLayer layer) { window.updateModuleReads(layer); }
    @Override public void periodicTick() { window.periodicTick(); }
    @Override public String getGLVersion() { return window.getGLVersion(); }
}
```

### ITransformationService

**入口**　ModLauncher 在窗口选择后收集转换服务。给 `name()` 一个稳定、非空且唯一的名称，避免与内置的 `fml`、`mixin` 等重名。项目中的 [LoadITransformerService.java](src/main/java/wakabahiiro/spihelper/service/LoadITransformerService.java) 实现的接口全名是 `cpw.mods.modlauncher.api.ITransformationService`。

| 回调 | 该做什么 |
| --- | --- |
| `onLoad(env, services)` | 检查环境和其他服务名。遇到确实无法运行的组合可抛出 `IncompatibleEnvironmentException`，校验失败会终止启动 |
| `arguments(...)`、`argumentValues(...)` | 可选。先声明启动参数，再读取解析结果 |
| `initialize(env)` | 做扫描前必须完成的准备工作。只需要提前加载时，通常写在这里 |
| `beginScanning(env)` | 可提供目标为 PLUGIN 或 GAME 的 `Resource`。同一阶段内 FML 会发现模组 |
| `completeScan(layers)` | PLUGIN 已建好。此时还能补充 GAME 资源 |
| `transformers()` | 返回要注册的 `ITransformer` 列表。无需改类时返回 `List.of()`，避免返回 `null` |

`DemoTransform.java` 只记录各阶段，不添加模块资源或修改类。没有自定义扫描需求时可以省略两个扫描回调，沿用接口默认实现。

```java
package example.spi;

import cpw.mods.modlauncher.api.*;
import java.util.List;
import java.util.Set;

public final class DemoTransform implements ITransformationService {
    @Override public String name() { return "spi_demo_transform"; }

    @Override public void onLoad(IEnvironment env, Set<String> services) {
        System.out.println("[SPI] transform.onLoad");
    }

    @Override public void initialize(IEnvironment env) {
        System.out.println("[SPI] transform.initialize");
    }

    @Override public List<Resource> beginScanning(IEnvironment env) {
        System.out.println("[SPI] transform.beginScanning");
        return List.of();
    }

    @Override public List<Resource> completeScan(IModuleLayerManager layers) {
        System.out.println("[SPI] transform.completeScan");
        return List.of();
    }

    @Override public List<ITransformer> transformers() {
        System.out.println("[SPI] transform.transformers");
        return List.of();
    }
}
```

**转换器还有一套独立的执行规则。** `transformers()` 负责注册，实际修改发生在目标类加载时。`ClassTransformer.performVote()` 对同一目标的剩余转换器反复投票。每轮有 `REJECT` 就报错，`NO` 退出本次目标的处理，首个 `YES` 执行后移出并重新投票，`DEFER` 等待下一轮。只有等待者却无人同意执行时会报投票死锁。这个机制不影响 SPI 的发现顺序。

### IModLocator

**入口**　FML 先对所有普通定位器调用 `initArguments()`，再初始化依赖定位器，之后开始第一轮 `scanMods()`。适合已知候选路径、无需先看其他模组的情况。

`DemoModLocator.java` 在游戏目录下查找 `spi-demo/host.jar`。这里继承 Forge 的 AbstractJarFileModLocator，只需从 `scanCandidates()` 返回候选路径流。基类调用 `createMod()`，把每条路径变成 `ModFileOrException`。文件不存在时返回空流。

```java
package example.spi;

import net.minecraftforge.fml.loading.FMLPaths;
import net.minecraftforge.fml.loading.moddiscovery.AbstractJarFileModLocator;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.stream.Stream;

public final class DemoModLocator extends AbstractJarFileModLocator {
    @Override public String name() { return "spi_demo_host_locator"; }

    @Override public void initArguments(Map<String, ?> args) {
        System.out.println("[SPI] mod.initArguments");
    }

    @Override public Stream<Path> scanCandidates() {
        Path host = FMLPaths.GAMEDIR.get().resolve("spi-demo/host.jar");
        System.out.println("[SPI] mod.scanCandidates");
        return Files.isRegularFile(host) ? Stream.of(host) : Stream.empty();
    }
}
```

如果直接实现 `IModLocator`，`scanMods()` 需要返回 `List<ModFileOrException>`。此版本会检查成功结果是否为 Forge 的 `ModFile`。还要正确实现 `isValid()` 和 `scanFile()`。普通 JAR 可以复用 AbstractJarFileModProvider 的类文件遍历逻辑。

### IDependencyLocator

**入口**　`ModDiscoverer.discoverMods()` 在首轮唯一性检查成功后才执行依赖扫描。每个定位器收到调用当时的不可变文件快照，后一个能看到前一个加入的文件。**只返回新增的 `IModFile`**，没有新增就返回空列表。所有依赖定位器执行完毕后 Forge 再做一次去重。

`DemoDependencyLocator.java` 用 `modId` 检查宿主和附加模组。仅当发现 `spi_demo_host`、尚未发现 `spi_demo_addon` 且文件存在时，才提交 `spi-demo/addon.jar`。Forge 自带的 JarInJarDependencyLocator 则展示了如何发现内嵌依赖。

```java
package example.spi;

import net.minecraftforge.fml.loading.FMLPaths;
import net.minecraftforge.fml.loading.moddiscovery.AbstractJarFileDependencyLocator;
import net.minecraftforge.forgespi.locating.IModFile;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

public final class DemoDependencyLocator extends AbstractJarFileDependencyLocator {
    @Override public String name() { return "spi_demo_addon_locator"; }

    @Override public void initArguments(Map<String, ?> args) {
        System.out.println("[SPI] dependency.initArguments");
    }

    @Override public List<IModFile> scanMods(Iterable<IModFile> loadedMods) {
        boolean hasHost = false;
        boolean hasAddon = false;
        for (IModFile file : loadedMods) {
            var info = file.getModFileInfo();
            if (info == null) continue;
            for (var mod : info.getMods()) {
                hasHost |= "spi_demo_host".equals(mod.getModId());
                hasAddon |= "spi_demo_addon".equals(mod.getModId());
            }
        }

        System.out.println("[SPI] dependency.scanMods host=" + hasHost);
        Path addon = FMLPaths.GAMEDIR.get().resolve("spi-demo/addon.jar");
        if (!hasHost || hasAddon || !Files.isRegularFile(addon)) return List.of();

        var result = createMod(addon);
        if (result.ex() != null) throw result.ex();
        return List.of(result.file());
    }
}
```

这里的 `loadedMods` 包含各种文件。实测有文件的 `getModFileInfo()` 返回 `null`，直接调用 `ModFile.getModInfos()` 会触发空指针。按模组 ID 筛选时先跳过缺少元数据的文件。示例对存在但解析失败的附加包抛出原始错误，方便定位问题。

## 构建与验证

在项目根目录执行。下面的 `spiDemoJar` 任务来自本文的 Gradle 片段。直接在原项目执行 `.\gradlew.bat jar` 构建的是现有的 `src/main` 示例。

```powershell
.\gradlew.bat spiDemoJar
jar --describe-module --file .\build\libs\spihelper-1.0.0-services.jar
jar tf .\build\libs\spihelper-1.0.0-services.jar
```

1. 确认模块名是 `spihelper.demo`，输出中的 `provides` 与你保留的服务一一对应。检查 JAR 根目录下有 `META-INF/services/` 和 `example/spi/`。
2. 把 `spihelper-1.0.0-services.jar` 放进测试实例的 `mods/`。只观察回调时，不必准备其他模组。要试自定义窗口，按[窗口配置](#immediatewindowprovider)修改 `config/fml.toml`。
3. 要验证定位器确实能加载模组，在游戏目录下额外准备两个普通 Forge 模组。图中的两个测试模组需自行构建，分别包含匹配的 `META-INF/mods.toml` 和入口类。不要再把它们重复放进 `mods/`。
4. 启动 Forge 正式客户端，查看启动器控制台的 `[SPI]` 输出。宿主存在时应看到 `dependency.scanMods host=true`。移走附加包后，宿主仍应正常加载。没有宿主时应看到 `host=false`，即使附加包存在也不会由本例提交。

```text
<游戏目录>/
├─ config/fml.toml
├─ mods/spihelper-1.0.0-services.jar
└─ spi-demo/
   ├─ host.jar     （modId = spi_demo_host）
   └─ addon.jar    （modId = spi_demo_addon）
```

### 本机客户端实测

使用本机 Minecraft 1.20.1、Forge 47.4.32 的 `forgeclient`，在独立游戏目录运行上述四种常规实现。用测试宿主在主菜单读取 `ModList`，三组均进入主菜单并正常退出，退出码为 0。下表只记录独立服务示例。

| 早期窗口配置 | 提供的普通模组文件 | 示例窗口 `initialize()` | 游戏实际加载 |
| --- | --- | --- | --- |
| 开启，选中 `spi_demo_window` | host、addon | 调用 | host、addon |
| 开启，使用 `fmlearlywindow` | 只有 host | 跳过 | 只有 host |
| 关闭，仍配置 `spi_demo_window` | host、addon | 跳过 | host、addon |

第一组的控制台节选如下。注意这一次 `transform.beginScanning` 出现在 `dependency.scanMods` 后面。换一组转换服务，这两者的先后可能变化。

```text
[SPI] window.initialize
[SPI] transform.onLoad
[SPI] transform.initialize
[SPI] mod.initArguments
[SPI] dependency.initArguments
[SPI] mod.scanCandidates
[SPI] dependency.scanMods host=true
[SPI] transform.beginScanning
[SPI] transform.completeScan
[SPI] transform.transformers
```

## 一次性早期加载与 SelfClean

如果只想用一个非 `IModLocator` 的服务提前加载自己的东西，工作做完后就可以在**自己早期逻辑的末尾**调用 [`SelfClean.clean()`](src/main/java/wakabahiiro/spihelper/service/util/SelfClean.java)。这个场景无需额外实现定位器。

当前 [LoadEarlyWindowService](src/main/java/wakabahiiro/spihelper/service/LoadEarlyWindowService.java) 在静态初始化块里打印 `Loading Early Window`，随后调用 `clean()`。它的 `name()` 返回空字符串，让默认窗口继续工作。这个入口利用了窗口候选在比较名称前就会被实例化的行为。

**本机验证**　单独构建本项目的 `src/main`，将 `build/libs/spihelper-1.0.0.jar` 放入测试实例的 `mods/`，启用早期窗口并保留 `fmlearlywindow`。在 Java 17.0.19、Forge 47.4.32 客户端上，控制台先输出 `Loading Early Window`，`logs/debug.log` 随后记录 `Found valid mod file spihelper-1.0.0.jar with {spihelper} mods`，最后 [ModMain](src/main/java/wakabahiiro/spihelper/ModMain.java) 输出 `Loading ModMain Clinit...`。客户端进入主菜单并正常退出。

`SelfClean` 在默认模组目录扫描前清理自身的发现记录和相关模块映射，让 Forge 可以按普通模组重新发现原 JAR。它依赖当前 Forge、ModLauncher 和 JDK 的内部实现，不会卸载 JVM 已加载的类。需要持续接管窗口或继续提供其他服务时，使用前面的独立服务 JAR 或 [SPIFix 的双模块方案](SPIFix-flat.md)。

项目里的 [LoadITransformerService](src/main/java/wakabahiiro/spihelper/service/LoadITransformerService.java)、[LoadIModLocatorService](src/main/java/wakabahiiro/spihelper/service/LoadIModLocatorService.java) 和 [LoadIDependencyLocatorService](src/main/java/wakabahiiro/spihelper/service/LoadIDependencyLocatorService.java) 保留为接口骨架，默认没有注册。两个定位器的扫描结果为空，`isValid()` 返回 `false`。要实际加载文件，可以直接参考上面的两个基类示例。

## 常见问题

| 现象 | 优先检查 |
| --- | --- |
| 只有实现类，启动时完全没有输出 | 用 `jar --describe-module` 看最终产物，检查 `provides`、注册文件名、实现全名、公开无参构造器和模块依赖 |
| 静态块执行了，窗口的 `initialize()` 没执行 | 核对启动目标、`earlyWindowControl` 和 `earlyWindowProvider`。枚举候选只说明 Forge 正在尝试匹配名称 |
| 添加服务文件后，原来的 `@Mod` 不再加载 | 检查 JAR 是否已进入 `found`，按[打包方式](#1-选择打包方式)选择服务与普通模组的组织方式 |
| `Duplicate key` 或转换服务加载失败 | 检查 `ITransformationService.name()` 是否重名，查看最早的服务加载异常 |
| `IDependencyLocator.initArguments()` 运行了，`scanMods()` 没运行 | 向前检查第一次模组去重是否失败，尤其是重复的 `modId` |
| 开发环境和正式客户端行为不同 | ClasspathTransformerDiscoverer 只在开发启动目标上额外查找 `ITransformationService` 和 `IModLocator`，并跳过目录及旧类路径中的条目。用正式实例的 `mods/` 验证最终 JAR |
