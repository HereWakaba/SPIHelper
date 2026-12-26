# SPIFix · Forge 1.20.1

**[按步骤实现平铺单 JAR](SPIFix-flat.md)**

同一个 JAR 可以同时提供启动服务和普通 `@Mod`。一份根级 `module-info.class` 声明 SERVICE 模块，自己的 `IModLocator` 再从原路径创建 GAME 视图。玩家只装一份文件，无需 Agent、自附加或修改其他模组。此仓库记录模组作者的适配方法，没有发布公共 API。

## 一份文件，两次读取

```text
mods/spihelper-1.0.0.jar
  ├─ Forge 早期发现 → module-info.class → SERVICE · spihelper.spi
  │                                      ├─ LoadITransformerService
  │                                      └─ SelfLocator.scanMods()
  └─ SelfLocator 读取同一物理路径
       └─ 过滤描述符和服务目录 → 清单中的自动模块名 → GAME · spihelper
                                                       └─ ModMain
```

1. ModDirTransformerDiscoverer 读取 `provides`，每命中一种早期接口就记录一条 `NamedPath`。这个名字是接口名。构建 SERVICE 时，ModuleLayerHandler 从 `SecureJar.name()` 取实际模块名。
2. ModsFolderLocator 按 `found` 中的路径跳过原文件。ModDiscoverer 仍会加载其他定位器并调用它们的 `scanMods()`。本例保留排除机制，让自己的定位器只提交本模组。
3. 传给 `ModFileFactory` 的 `SecureJar` 看不到 `module-info.class` 和服务包。清单的 `Automatic-Module-Name` 决定 GAME 模块名，随后与 mods.toml 的首个 modId 做一致性检查。这条路径使用自建的元数据，和 Forge 默认创建 ModJarMetadata 有区别。
4. SERVICE 可以看见整份 JAR，但描述符仅导出服务包。GAME 只定义业务类，引用服务类型时委派给 SERVICE。两个名字解决模块重名，**导出和过滤规则**解决重复包与类身份问题。

## 正式客户端验证

使用本机安装的 Minecraft 1.20.1 客户端、Forge 库和资源，启动目标为 `forgeclient`。每次单独创建临时游戏目录，以离线测试身份启动。未加载额外的原生 Agent、Java Agent 或旧配置，未改动原实例的模组和存档。

所有场景使用同一个经 `reobfJar` 处理的测试包，运行环境为 Zulu Java 17.0.19、ModLauncher 10.0.9、SecureJarHandler 2.1.10、ForgeSPI 7.0.1。测试包在文档示例上加了客户端断言和自动退出逻辑。这个退出逻辑只用于这次验证。

| 本机实例 | 测试条件 | 主菜单 | 退出码 |
| --- | --- | --- | --- |
| `1.20.1-Test` · Forge 47.4.26 | 默认早期窗口，单独安装 | 通过 | 0 |
| `1.20.1-Test` · Forge 47.4.26 | 关闭早期窗口，单独安装 | 通过 | 0 |
| `1.20.1-Forge_47.4.32` | 改名为 `renamed-example-1.0.0.jar` | 通过 | 0 |
| `1.20.1-Forge_47.4.32` | 和来自该实例的 11 个其他 JAR 一起安装 | 通过 | 0 |

**通过标准**是 `@Mod` 构造一次，转换服务与定位器类属于 SERVICE，GAME 中没有本地副本，普通模组能读到服务初始化后的静态值。`IModFile` 指向原 JAR，过滤视图保留 `mods.toml` 和样例资源文件。最后在无加载覆盖层时累计收到 12 次 `TitleScreen` 渲染后事件，再调用正常的客户端停止流程。

以下是默认早期窗口场景的实测日志。末两行来自测试专用断言，普通集成只需核对前三行。

```text
[SPIFix] initialized module spihelper.spi
[SPIFix] spihelper.spi located spihelper
[SPIFix] module spihelper.spi -> module spihelper via TRANSFORMER shared=true
[SPIFix] CHECK constructor=1 path=spihelper-1.0.0.jar locatorShared=true gamePackages=[wakabahiiro.spihelper] gameServices=[] assets=true
[SPIFix] PASS TitleScreen frames=12 overlay=none mods=3
```

47.4.32 的混合测试包含 JEI、ProjectE、ProjectExtended、Draconic Evolution、BrandonsCore、CodeChickenLib、EntityCulling、Avaritia、Infernal Mobs、Vein Mining 和 Mezz Config。原实例中车万女仆本体处于禁用状态，因此临时目录没有加入依赖它的属性显示扩展。该次 Forge 共列出 17 个模组条目，含 Minecraft、Forge 和内嵌依赖。

这四次测试覆盖类加载、服务状态、资源文件可见性和启动到主菜单。未比较服务实例对象引用，未进世界、连接服务器或验证专用服务端。没有验证任意第三方模组组合。

## 为什么只换模块名还不够

| 对照做法 | 观察到的结果 |
| --- | --- |
| SERVICE 和 GAME 都是自动模块，只改成不同名字 | 同一个业务包仍被重复导出，解析失败 |
| 显式 SERVICE 不导出任何包，定位器直接返回完整 JAR | 可以启动，但主动让两层各自加载服务类后得到不同的 `Class` |
| 显式 SERVICE 又导出业务包 | 构建 GAME 时出现 `ResolutionException` |
| 定位器只交回过滤文件系统的 `getRootPath()` | 能启动并共享服务类，但 `IModFile.getFilePath()` 为 `/` |
| 显式 SERVICE 导出服务包，`ModFileFactory` 接收过滤后的原 JAR | 类身份一致，原路径保留，正式客户端通过 |

以上前四项来自隔离对照实验。JDK 17 的模块解析检查对自动模块使用全部包，对显式模块检查声明的导出表。SecureJarHandler 2.1.10 会把显式模块重建为开放模块，排查冲突时应看 `getDescriptor().exports()`。仅看 `Module.isExported()` 容易误判。

清单只固定本例的 GAME 模块名，JPMS 版本仍可能从文件名推断。Forge 的模组版本仍来自 `mods.toml`。若模组依赖自定义的模块元数据或 `usesServices`，需要另行验证。

## 备选方案 · 把普通模组嵌入服务 JAR

若必须让启动层无法直接读取普通模组类，可以把完整的普通模组作为资源嵌入外层。外层只保留 SPI 类，由它自己的定位器挂载内层。Forge 的默认 JarJar 定位器只检查已经发现的模组，所以仅在外层写 JarJar 元数据不够。

内嵌方案在 47.4.32 的 `forgedatauserdev` 环境中已验证构造器执行与打包结果。上面的四次正式客户端记录仅适用于平铺方案。

<details>
<summary>展开内嵌方案的实现与打包步骤（与平铺方案二选一）</summary>

### 1. 在服务包中增加定位器

新建 `src/main/java/wakabahiiro/spihelper/service/InnerLocator.java`。这里沿用 Forge 47.4.32 的 jij 文件系统挂载方式。挂载后要让文件系统保持打开，供 Forge 后续读取类和资源。

```java
package wakabahiiro.spihelper.service;

import net.minecraftforge.fml.loading.moddiscovery.AbstractJarFileModLocator;
import java.io.IOException;
import java.net.URI;
import java.net.URISyntaxException;
import java.nio.file.*;
import java.util.Map;
import java.util.Objects;
import java.util.stream.Stream;

public final class InnerLocator extends AbstractJarFileModLocator {
    private FileSystem inner;

    @Override public String name() { return "spihelper-inner"; }
    @Override public void initArguments(Map<String, ?> args) {}

    @Override
    public synchronized Stream<Path> scanCandidates() {
        try {
            if (inner == null) {
                var url = Objects.requireNonNull(InnerLocator.class.getResource(
                    "/META-INF/spihelper/game.jar"), "Missing embedded game.jar");
                Path p = Path.of(url.toURI());
                URI uri = URI.create("jij:" + p.toAbsolutePath().toUri()
                    .getRawSchemeSpecificPart()).normalize();
                inner = FileSystems.newFileSystem(uri, Map.of("packagePath", p));
            }
            return Stream.of(inner.getPath("/"));
        } catch (IOException | URISyntaxException e) {
            throw new IllegalStateException("Cannot mount spihelper game.jar", e);
        }
    }
}
```

只实现上面的三个方法即可。基类 会把候选路径转为 `ModFile`。如果选择直接改现有的 `LoadIModLocatorService`，请同步修改类名和注册文件，移除空的 `scanMods()`、`scanFile()` 以及返回 `false` 的 `isValid()`。

### 2. 注册服务

在 `src/main/resources/META-INF/services/` 下创建两个无扩展名的 UTF-8 文本文件，每个文件写一行实现类全名。

| 文件名 | 内容 |
| --- | --- |
| `net.minecraftforge.forgespi.locating.IModLocator` | `wakabahiiro.spihelper.service.InnerLocator` |
| `cpw.mods.modlauncher.api.ITransformationService` | `wakabahiiro.spihelper.service.LoadITransformerService` |

把 `LoadITransformerService.name()` 的返回值改成唯一的 `"spihelper_transform"`。如果自己的模组没有转换服务，删去第二项及其对应的打包规则。示例没有启用项目中的空窗口服务。若确实提供了窗口或依赖定位服务，把相应的注册文件和完整实现一起加入外层。不要依赖窗口初始化来发现内层，服务端和数据生成都可能跳过窗口。

### 3. 分别构建开发包和发布包

以下片段追加到本项目风格的 ForgeGradle 6 `build.gradle` 末尾，沿用已有的 `jar.finalizedBy 'reobfJar'`。示例按名字收录两个服务类及其内部类。移植时同时改包路径、服务清单、模块名和资源路径，补齐服务用到的其余独立包。模组自己的资源及其他普通 SPI 仍随内层打包。

```groovy
def spiClasses = 'wakabahiiro/spihelper/service/**'
def serviceDir = 'META-INF/services/'
def spiFiles = [
    'net.minecraftforge.forgespi.locating.IModLocator',
    'cpw.mods.modlauncher.api.ITransformationService'
].collect { serviceDir + it }

def gameJar = tasks.named('jar', Jar) {
    exclude spiClasses
    exclude spiFiles
    exclude serviceDir + 'net.minecraftforge.fml.loading.ImmediateWindowProvider'
    exclude serviceDir + 'net.minecraftforge.forgespi.locating.IDependencyLocator'
}

def devGame = tasks.register('devGame', Jar) {
    archiveClassifier = 'dev-game'
    from sourceSets.main.output
    exclude gameJar.get().excludes
}

def bundle = { String taskName, String classifier, inner, boolean production ->
    tasks.register(taskName, Jar) {
        dependsOn inner
        if (production) dependsOn 'reobfJar'
        archiveClassifier = classifier
        manifest { attributes 'Automatic-Module-Name': 'spihelper.spi' }
        from(sourceSets.main.output) {
            include 'wakabahiiro/spihelper/service/InnerLocator*.class'
            include 'wakabahiiro/spihelper/service/LoadITransformerService*.class'
            include spiFiles
        }
        from(inner.flatMap { it.archiveFile }) {
            into 'META-INF/spihelper'
            rename { 'game.jar' }
        }
    }
}
bundle('spiDebug', 'debug', devGame, false)
bundle('spiBundle', 'bundle', gameJar, true)
```

在项目根目录执行以下 PowerShell 命令。

```powershell
.\gradlew.bat spiDebug spiBundle
jar --describe-module --file .\build\libs\spihelper-1.0.0-bundle.jar
jar tf .\build\libs\spihelper-1.0.0-bundle.jar
```

- 开发环境只放 `*-debug.jar`，内层是开发映射的 `*-dev-game.jar`。
- 正式环境只放 `*-bundle.jar`，内层是完成 `reobfJar` 的普通模组。不要同时安装内层 JAR，否则会重复发现相同 modId。
- 检查外层应有两个服务声明及 `META-INF/spihelper/game.jar`，外层根目录下不应出现普通模组类或 `META-INF/mods.toml`。如果项目还有 Mixin、访问转换器或自定义清单属性，逐项核对内层开发包和发布包的资源与清单，尤其要把普通 `jar` 上额外配置的属性同步给 `devGame`。

</details>
