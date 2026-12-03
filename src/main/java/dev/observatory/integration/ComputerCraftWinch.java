package dev.observatory.integration;

import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.util.Set;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.neoforged.fml.event.lifecycle.FMLCommonSetupEvent;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** Optional server-side Lua API. Leaves the existing Create Avionics peripheral installed. */
public final class ComputerCraftWinch {
    private static final Logger LOGGER = LoggerFactory.getLogger(ComputerCraftWinch.class);
    private static final Set<String> SIDES = Set.of("top", "bottom", "front", "back", "left", "right");

    private ComputerCraftWinch() {}

    public static void onSetup(FMLCommonSetupEvent event) {
        if (OptionalIntegrations.isModLoaded("computercraft")
                && OptionalIntegrations.isModLoaded("simulated") && OptionalIntegrations.isModLoaded("sable")) {
            event.enqueueWork(ComputerCraftWinch::register);
        }
    }

    private static void register() {
        try {
            var binding = LuaBinding.resolve();
            var factory = Proxy.newProxyInstance(binding.factory.getClassLoader(), new Class<?>[]{binding.factory},
                    (proxy, method, args) -> method.getDeclaringClass() == Object.class
                            ? objectMethod(proxy, method, args) : binding.api(args[0]));
            invoke(Class.forName("dan200.computercraft.api.ComputerCraftAPI")
                    .getMethod("registerAPIFactory", binding.factory), null, factory);
        } catch (Throwable failure) {
            if (failure instanceof Error error && !(error instanceof LinkageError)) throw error;
            LOGGER.warn("ComputerCraft winch observations unavailable", failure);
        }
    }

    private record LuaBinding(Class<?> factory, Class<?> api, Class<?> dynamic, Class<?> task,
            Method execute, Method getString, Method level, Method position) {
        private static LuaBinding resolve() throws ReflectiveOperationException {
            String base = "dan200.computercraft.api.lua.";
            var task = Class.forName(base + "LuaTask");
            var system = Class.forName(base + "IComputerSystem");
            return new LuaBinding(Class.forName(base + "ILuaAPIFactory"), Class.forName(base + "ILuaAPI"),
                    Class.forName(base + "IDynamicLuaObject"), task,
                    Class.forName(base + "ILuaContext").getMethod("executeMainThreadTask", task),
                    Class.forName(base + "IArguments").getMethod("getString", int.class),
                    system.getMethod("getLevel"), system.getMethod("getPosition"));
        }

        private Object api(Object computer) {
            return Proxy.newProxyInstance(api.getClassLoader(), new Class<?>[]{api, dynamic},
                    (proxy, method, args) -> switch (method.getName()) {
                        case "getNames" -> new String[]{"observatory"};
                        case "getMethodNames" -> new String[]{"getWinch"};
                        case "callMethod" -> call(computer, args);
                        default -> method.isDefault() ? java.lang.reflect.InvocationHandler.invokeDefault(proxy, method, args)
                                : objectMethod(proxy, method, args);
                    });
        }

        private Object call(Object computer, Object[] args) throws Throwable {
            if (!Integer.valueOf(0).equals(args[1])) throw new IllegalArgumentException("Unknown Observatory Lua method");
            String side = (String) invoke(getString, args[2], 0);
            var read = Proxy.newProxyInstance(task.getClassLoader(), new Class<?>[]{task},
                    (proxy, method, unused) -> {
                        if (method.getDeclaringClass() == Object.class) return objectMethod(proxy, method, unused);
                        if (!SIDES.contains(side)) return new Object[]{null, "Expected a computer side"};
                        var world = (ServerLevel) invoke(level, computer);
                        var pos = (BlockPos) invoke(position, computer);
                        var result = WinchObservation.read(world, pos, side);
                        return new Object[]{result.data(), result.reason()};
                    });
            return invoke(execute, args[0], read);
        }
    }

    private static Object invoke(Method method, Object target, Object... args) throws Throwable {
        try {
            return method.invoke(target, args);
        } catch (InvocationTargetException failure) {
            throw failure.getCause();
        }
    }

    private static Object objectMethod(Object proxy, Method method, Object[] args) {
        return switch (method.getName()) {
            case "equals" -> proxy == args[0];
            case "hashCode" -> System.identityHashCode(proxy);
            case "toString" -> "Observatory ComputerCraft winch observer";
            default -> throw new UnsupportedOperationException(method.getName());
        };
    }
}
