package wakabahiiro.spihelper.service.util;

import cpw.mods.cl.ModuleClassLoader;
import cpw.mods.modlauncher.Launcher;
import cpw.mods.modlauncher.api.IModuleLayerManager;
import cpw.mods.modlauncher.api.NamedPath;
import cpw.mods.niofs.union.UnionFileSystem;
import net.minecraftforge.fml.loading.ModDirTransformerDiscoverer;
import sun.misc.Unsafe;

import java.io.IOException;
import java.lang.module.Configuration;
import java.lang.module.ResolvedModule;
import java.lang.reflect.Field;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;


public final class SelfClean {
    private SelfClean() {}

    public static void clean() {
        Module self = SelfClean.class.getModule();
        ModuleLayer layer = self.getLayer();
        if (layer == null || Launcher.INSTANCE.findLayerManager()
                .flatMap(manager -> manager.getLayer(IModuleLayerManager.Layer.SERVICE)).orElse(null) != layer) {
            return;
        }

        try {
            ResolvedModule resolved = layer.configuration().findModule(self.getName()).orElseThrow();
            Path jar = jarPath(resolved);
            List<NamedPath> found = discoveredPaths();
            for (NamedPath entry : found) {
                if (entry.paths().length == 1 && Files.isSameFile(entry.paths()[0], jar)) {
                    detach(self, resolved, found, entry.paths()[0]);
                    return;
                }
            }
            throw new IllegalStateException("No Forge discovery entry for " + jar);
        } catch (ReflectiveOperationException | IOException e) {
            throw new IllegalStateException("Cannot return early service JAR to Forge: " + self.getName(), e);
        }
    }

    private static Path jarPath(ResolvedModule resolved) throws IOException {
        Path path = Path.of(resolved.reference().location().orElseThrow());
        if (path.getFileSystem() instanceof UnionFileSystem union) {
            path = union.getPrimaryPath();
        }
        return path.toRealPath();
    }

    @SuppressWarnings("unchecked")
    private static List<NamedPath> discoveredPaths() throws ReflectiveOperationException {
        Field field = ModDirTransformerDiscoverer.class.getDeclaredField("found");
        field.setAccessible(true);
        return (List<NamedPath>) field.get(null);
    }

    private static long offset(Unsafe unsafe, Class<?> owner, String name, Class<?> expected)
            throws NoSuchFieldException {
        Field field = owner.getDeclaredField(name);
        if (!expected.isAssignableFrom(field.getType())) {
            throw new IllegalStateException("Unexpected field type: " + field);
        }
        return unsafe.objectFieldOffset(field);
    }

    private static void detach(Module self, ResolvedModule resolved, List<NamedPath> found, Path path)
            throws ReflectiveOperationException {
        ModuleLayer layer = self.getLayer();
        Configuration config = layer.configuration();
        ModuleClassLoader loader = (ModuleClassLoader) self.getClassLoader();
        Field field = Unsafe.class.getDeclaredField("theUnsafe");
        field.setAccessible(true);
        Unsafe unsafe = (Unsafe) field.get(null);

        long modules = offset(unsafe, Configuration.class, "modules", Set.class);
        long byName = offset(unsafe, Configuration.class, "nameToModule", Map.class);
        long graph = offset(unsafe, Configuration.class, "graph", Map.class);
        long layerNames = offset(unsafe, ModuleLayer.class, "nameToModule", Map.class);
        long layerModules = offset(unsafe, ModuleLayer.class, "modules", Set.class);
        long catalog = offset(unsafe, ModuleLayer.class, "servicesCatalog", Object.class);
        Map<?, ?> roots = (Map<?, ?>) unsafe.getObject(loader,
                offset(unsafe, ModuleClassLoader.class, "resolvedRoots", Map.class));
        Map<?, ?> packages = (Map<?, ?>) unsafe.getObject(loader,
                offset(unsafe, ModuleClassLoader.class, "packageLookup", Map.class));
        if (roots.get(self.getName()) != resolved.reference() || layer.findModule(self.getName()).orElse(null) != self) {
            throw new IllegalStateException("Unexpected SERVICE module owner for " + path);
        }

        Map<String, ResolvedModule> remaining = new HashMap<>();
        Map<ResolvedModule, Set<ResolvedModule>> reads = new HashMap<>();
        for (ResolvedModule other : config.modules()) {
            if (other == resolved) continue;
            remaining.put(other.name(), other);
            Set<ResolvedModule> edges = new HashSet<>(other.reads());
            edges.remove(resolved);
            reads.put(other, Set.copyOf(edges));
        }
        Map<String, Module> visible = new HashMap<>();
        for (Module other : layer.modules()) {
            if (other != self) visible.put(other.getName(), other);
        }

        Set<String> ownPackages = self.getPackages();
        Set<ResolvedModule> remainingModules = Set.copyOf(remaining.values());
        reads = Map.copyOf(reads);
        remaining = Map.copyOf(remaining);
        visible = Map.copyOf(visible);

        found.removeIf(entry -> entry.paths().length == 1 && path.equals(entry.paths()[0]));
        unsafe.putObjectVolatile(config, graph, reads);
        unsafe.putObjectVolatile(config, byName, remaining);
        unsafe.putObjectVolatile(config, modules, remainingModules);
        unsafe.putObjectVolatile(layer, layerNames, visible);
        unsafe.putObjectVolatile(layer, layerModules, null);
        unsafe.putObjectVolatile(layer, catalog, null);

        for (String name : ownPackages) packages.remove(name, resolved);
        roots.remove(self.getName(), resolved.reference());
    }
}
