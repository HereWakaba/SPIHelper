# Forge 1.20.1 平铺单 JAR 适配指南

让同一份 JAR 同时提供启动服务和普通 `@Mod`。**只放一个 `module-info.class`，保留 Forge 的 `found` 排除机制。** 由模组自己的 `IModLocator` 把同一路径以过滤后的形式交回 Forge。

本文面向能改自己源码和打包任务的作者。示例不需要玩家安装公共 API、Agent 或额外模组。Forge 47.4.26 和 47.4.32 正式客户端的四组结果见[验证记录](SPIFix.md)。当前项目只提供文档，下面的代码需要在目标模组内配置。

## 先定好两个名字

| 项目 | 示例值 | 谁读取 |
| --- | --- | --- |
| 启动模块名 | `spihelper.spi` | SERVICE 看见根目录的 `module-info.class` |
| 普通模块名 | `spihelper` | GAME 视图隐藏描述符后，SecureJarHandler 读取清单的 `Automatic-Module-Name` |
| 第一个 modId | `spihelper` | Forge 读取 `META-INF/mods.toml`，本例要求它等于普通模块名 |
| 启动服务包 | `wakabahiiro.spihelper.service` | 由 SERVICE 定义，从 GAME 的文件视图中排除 |
| 普通模组包 | `wakabahiiro.spihelper` | `ModMain` 由 GAME 的 `TransformingClassLoader` 加载 |

`spihelper.spi` 和 `spihelper` 必须不同。后者还必须与实例里的其他模块名区分开。启动模块可以看到整份 JAR，所以启动代码应只依赖 BOOT、SERVICE 已经提供的类型。把 Minecraft 类、普通模组类和仅在游戏期可用的依赖留给 GAME。

## 1. 注册启动服务

在 `src/spiModule/module-info.java` 放下面的描述符。第 4 步单独编译它，普通 Java 源码仍按原来的 ForgeGradle 类路径编译。

```java
module spihelper.spi {
    requires fmlloader;
    requires net.minecraftforge.forgespi;
    requires cpw.mods.modlauncher;
    requires cpw.mods.securejarhandler;

    exports wakabahiiro.spihelper.service;
    provides net.minecraftforge.forgespi.locating.IModLocator
        with wakabahiiro.spihelper.service.SelfLocator;
    provides cpw.mods.modlauncher.api.ITransformationService
        with wakabahiiro.spihelper.service.LoadITransformerService;
}
```

- `provides` 负责注册实现。把原来需要的早期服务逐个移到这里，在成品中移除对应的 `META-INF/services` 文件。第 4 步会排除 Forge 扫描的四类早期声明。本例只启用两类，窗口和依赖定位服务的占位实现不会被注册。
- 只无条件导出需要在两层共享的完整包。这里用 `exports wakabahiiro.spihelper.service`，不要改成 `exports … to spihelper`。SecureJarHandler 2.1.10 为父加载器建立包委派时需要无条件导出。
- 不要导出 `wakabahiiro.spihelper`。这会让 SERVICE 和 GAME 同时向其他模块导出普通模组包，实测在创建 GAME 时抛出 `ResolutionException`。
- Java 包不递归导出。若共享类放在单独的子包里，要逐个声明导出并同步更新过滤规则。本例的路径前缀会连同服务子目录下的资源一起过滤。

## 2. 提交自己的普通模组

在 `src/main/java/wakabahiiro/spihelper/service/SelfLocator.java` 添加下面的类。它只查自己所属模块的路径，用 `UnionFileSystem.getPrimaryPath()` 还原物理 JAR。继承的 `scanFile` 和 `isValid` 保留 Forge 原有的文件扫描行为。

```java
package wakabahiiro.spihelper.service;

import cpw.mods.jarhandling.SecureJar;
import cpw.mods.niofs.union.UnionFileSystem;
import net.minecraftforge.fml.loading.moddiscovery.AbstractJarFileModProvider;
import net.minecraftforge.fml.loading.moddiscovery.ModFileParser;
import net.minecraftforge.forgespi.locating.IModLocator;
import net.minecraftforge.forgespi.locating.ModFileFactory;

import java.nio.file.Path;
import java.util.List;
import java.util.Map;

public final class SelfLocator extends AbstractJarFileModProvider implements IModLocator {
    @Override public String name() { return "spihelper-self"; }
    @Override public void initArguments(Map<String, ?> args) {}

    @Override
    public List<ModFileOrException> scanMods() {
        Module self = SelfLocator.class.getModule();
        var ref = self.getLayer().configuration()
            .findModule(self.getName()).orElseThrow().reference();
        Path root = Path.of(ref.location().orElseThrow());
        Path jar = root.getFileSystem() instanceof UnionFileSystem fs
            ? fs.getPrimaryPath() : root;

        SecureJar game = SecureJar.from(
            (path, base) -> !path.equals("module-info.class")
                && !path.startsWith("wakabahiiro/spihelper/service/"),
            jar);
        var mod = ModFileFactory.FACTORY.build(game, this, ModFileParser::modsTomlParser);
        var info = mod.getModFileInfo();
        if (info == null || !game.name().equals(info.moduleName())
                || game.name().equals(self.getName())) {
            throw new IllegalStateException("Check mods.toml and module names in " + jar);
        }
        System.out.println("[SPIFix] " + self.getName() + " located " + game.name());
        return List.of(new ModFileOrException(mod, null));
    }
}
```

这里保留原路径，只改变这次读取时哪些文件可见。隐藏 `module-info.class` 使 GAME 走自动模块分支，过滤服务包使 GAME 加载器复用 SERVICE 已定义的类。不要再额外提交原 JAR、清空 `found` 或手动调用第二次扫描。

如果沿用项目中的 `LoadIModLocatorService`，请相应修改类名及 `provides`，并移除原先空的 `scanFile()` 和返回 `false` 的 `isValid()`。只注册一个定位器。此方案不调用 `SelfClean`，未使用的实验代码可以从目标构建中去掉。

## 3. 验证跨层共享

下面是一个只做验证的转换服务。已有 `ITransformationService` 的作者可以把状态检查合并到现有实现，保留原来的转换器和回调。服务的 `name()` 在本次启动中应唯一。

`src/main/java/wakabahiiro/spihelper/service/LoadITransformerService.java`

```java
package wakabahiiro.spihelper.service;

import cpw.mods.modlauncher.api.IEnvironment;
import cpw.mods.modlauncher.api.ITransformationService;
import cpw.mods.modlauncher.api.ITransformer;
import java.util.List;
import java.util.Set;

public final class LoadITransformerService implements ITransformationService {
    private static volatile boolean ready;

    @Override public String name() { return "spihelper_transform"; }
    @Override public void onLoad(IEnvironment env, Set<String> otherServices) {}
    @Override public void initialize(IEnvironment env) {
        ready = true;
        System.out.println("[SPIFix] initialized " + getClass().getModule());
    }
    @Override public List<ITransformer> transformers() { return List.of(); }
    public static boolean isReady() { return ready; }
}
```

把下面的方法放到现有的 `@Mod("spihelper")` 入口 `ModMain` 中，在构造器里调用一次 `verifyLayers();`。检查同时覆盖实际类所属模块、GAME 本地是否重复定义、SERVICE 初始化的状态能否被 GAME 读到。

```java
private static void verifyLayers() {
    Module game = ModMain.class.getModule();
    Module spi = game.getLayer().findModule("spihelper.spi").orElseThrow();
    var service = wakabahiiro.spihelper.service.LoadITransformerService.class;
    if (!"spihelper".equals(game.getName()) || !game.getDescriptor().isAutomatic()
            || spi.getDescriptor().isAutomatic() || service.getModule() != spi
            || Class.forName(game, service.getName()) != null
            || !wakabahiiro.spihelper.service.LoadITransformerService.isReady()) {
        throw new IllegalStateException("Unexpected module or service identity");
    }
    System.out.println("[SPIFix] " + spi + " -> " + game
        + " via " + game.getClassLoader().getName() + " shared=true");
}
```

如果只需要 `IModLocator`，可以去掉转换服务及其 `provides`，并删掉以上针对它的验证。若 GAME 完全不引用启动层类型，也可以省去相应的 `exports`。这些精简配置不属于下面的双服务验收样例。

## 4. 在原构建上添加打包规则

适用于本项目的 Java 17、ForgeGradle 6、Gradle 8.8 和 Groovy DSL。保留原有的 `jar.finalizedBy 'reobfJar'`，把下段追加到原始 `build.gradle`。不要同时应用内嵌 JAR 方案。

```groovy
def bootJars = configurations.compileClasspath.filter {
    it.name ==~ /(?:fmlloader|forgespi|securejarhandler|modlauncher|asm|asm-tree|jopt-simple|log4j-api|log4j-core)-[0-9].*\.jar/
}
def mainClasses = tasks.named('compileJava', JavaCompile).flatMap { it.destinationDirectory }
def spiInfo = tasks.register('compileSpiInfo', JavaCompile) {
    dependsOn 'compileJava'
    source 'src/spiModule/module-info.java'
    destinationDirectory = layout.buildDirectory.dir('spi-info')
    classpath = files()
    inputs.files(bootJars, mainClasses)
    options.release = 17
    options.incremental = false
    options.compilerArgs = [
        '--module-path', bootJars.asPath,
        '--patch-module', 'spihelper.spi=' + mainClasses.get().asFile.absolutePath
    ]
}

def flatLayout = { Jar task ->
    task.from(spiInfo)
    task.manifest.attributes('Automatic-Module-Name': mod_id)
    ['cpw.mods.modlauncher.api.ITransformationService',
     'net.minecraftforge.forgespi.locating.IModLocator',
     'net.minecraftforge.forgespi.locating.IDependencyLocator',
     'net.minecraftforge.fml.loading.ImmediateWindowProvider'].each {
        task.exclude 'META-INF/services/' + it
    }
}
tasks.named('jar', Jar) { flatLayout(delegate) }
tasks.register('flatDebug', Jar) {
    archiveClassifier = 'debug'
    from sourceSets.main.output
    flatLayout(delegate)
}
```

`--patch-module` 仅传给编译描述符的 `javac`，用于定位已编译好的服务类。启动客户端不需要这个参数。换版本后重新核对编译模块路径和模块名。若目标项目还依赖额外服务、Mixin 清单属性或自定义资源处理，开发包也要同步这些设置。

在项目根目录运行以下 PowerShell 命令。

```powershell
.\gradlew.bat flatDebug jar
$jar = '.\build\libs\spihelper-1.0.0.jar'
jar --validate --file $jar
jar --describe-module --file $jar
jar tf $jar
```

发布包应有一个根级 `module-info.class`、`META-INF/mods.toml`、普通类和服务类，没有第二个模组 JAR。直接查看描述符会看到 `spihelper.spi`，清单中另有 `Automatic-Module-Name: spihelper`。如需签名，在所有重映射、清单和打包操作完成后进行。

| 环境 | 只安装这一份 |
| --- | --- |
| 正式 Forge 客户端 | `build/libs/spihelper-1.0.0.jar`，已执行 `reobfJar` |
| ForgeGradle 开发映射 | `build/libs/spihelper-1.0.0-debug.jar`，同时避免再通过 `MOD_CLASSES` 加载同一份模组 |

## 5. 验收与排错

启动到主菜单，检查控制台。此示例应分别打印一次以下三行。第一次验证时建议用独立游戏目录，仅放发布包。

```text
[SPIFix] initialized module spihelper.spi
[SPIFix] spihelper.spi located spihelper
[SPIFix] module spihelper.spi -> module spihelper via TRANSFORMER shared=true
```

需要核对底层模块时，加 JVM 参数 `-Xlog:module=debug:file=modules.log`，看两个 `define_module()` 记录对应的物理 JAR。两次创建的 `union:` 文件系统编号可以不同。

| 现象 | 优先检查 |
| --- | --- |
| 只执行 SPI，没进普通模组构造器 | 查看 `debug.log` 中 `Found Mod Locators` 是否包含 `spihelper-self`。确认注册文件、`mods.toml`、模组类型和 `scanMods()` 返回值 |
| 两个模块同名或重命名文件后失效 | 查看包内清单、首个 modId 和过滤条件。清单缺失时自动模块名可能来自文件名 |
| `ResolutionException` 提示重复导出包 | 核对 SERVICE 的 `getDescriptor().exports()` 和 GAME 的 `getPackages()`。业务包不能由两边同时导出 |
| `isReady()` 为假、类身份不一致 | 检查服务包路径和尾部的 `/`，确认 GAME 无本地副本，父模块无条件导出所需包 |
| 资源不存在 | 服务目录内的非 class 文件也会被过滤。把游戏资源放在 `assets/<modid>/` 或 `data/<modid>/`，启动资源通过其所属类或模块读取 |

正常启动后的资源内容、具体 Mixin、第三方语言加载器和专用服务端需要按目标模组另测。本方案假设单版本 JAR，不覆盖 `META-INF/versions/` 内的版本化描述符。
