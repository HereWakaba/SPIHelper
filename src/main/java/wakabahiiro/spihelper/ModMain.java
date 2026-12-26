package wakabahiiro.spihelper;

import com.mojang.logging.LogUtils;
import net.minecraftforge.eventbus.api.IEventBus;
import net.minecraftforge.fml.common.Mod;
import net.minecraftforge.fml.javafmlmod.FMLJavaModLoadingContext;
import org.slf4j.Logger;


@Mod(ModMain.MODID)
public class ModMain {

    public static final String MODID = "spihelper";

    private static final Logger LOGGER = LogUtils.getLogger();

    static {
        LOGGER.info("Loading ModMain Clinit...");
    }


    public ModMain() {
        IEventBus EventBus = FMLJavaModLoadingContext.get().getModEventBus();
    }


}
