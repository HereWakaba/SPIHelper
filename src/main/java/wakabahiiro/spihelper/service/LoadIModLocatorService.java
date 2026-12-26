package wakabahiiro.spihelper.service;

import net.minecraftforge.forgespi.locating.IModFile;
import net.minecraftforge.forgespi.locating.IModLocator;

import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;

public class LoadIModLocatorService implements IModLocator {

    static{
        System.out.println("Load IModLocator Service");
    }

    @Override
    public List<ModFileOrException> scanMods() {
        return List.of();
    }

    @Override
    public String name() {
        return "";
    }

    @Override
    public void scanFile(IModFile modFile, Consumer<Path> pathConsumer) {

    }

    @Override
    public void initArguments(Map<String, ?> arguments) {

    }

    @Override
    public boolean isValid(IModFile modFile) {
        return false;
    }
}
