package adris.altoclef.tasks.husbandry;

import adris.altoclef.Debug;

import java.lang.reflect.Proxy;

/**
 * Registers TenorClef's {@link RanchRoleService} as the backend for Ostinato's RTS {@code Role.RANCHER}
 * scheduler via {@code baritone.api.rts.RanchRoleRunners}.
 * <p>
 * Uses reflection strictly over {@code baritone.api.rts.*} (matching {@code ShoppingBridge}) so older
 * pinned Ostinato jars without the ranch role API continue compiling cleanly.
 */
public final class RanchBridge {

    private RanchBridge() {
    }

    public static boolean install() {
        try {
            Class<?> iface = Class.forName("baritone.api.rts.IRanchRoleRunner");
            Class<?> registry = Class.forName("baritone.api.rts.RanchRoleRunners");
            RanchRoleService service = RanchRoleService.get();
            Object proxy = Proxy.newProxyInstance(iface.getClassLoader(), new Class<?>[]{iface}, (self, method, args) -> {
                switch (method.getName()) {
                    case "onAssigned":
                        return service.onRoleAssigned((String) args[0], (Long) args[1]);
                    case "onStopped":
                        service.onRoleStopped();
                        return null;
                    case "startScheduledVisit":
                        return service.startScheduledVisit();
                    case "isVisitActive":
                        return service.isVisitActive();
                    case "activePenCount":
                        return service.activePenCount();
                    case "describe":
                    case "toString":
                        return service.describe();
                    case "hashCode":
                        return System.identityHashCode(self);
                    case "equals":
                        return self == args[0];
                    default:
                        return null;
                }
            });
            registry.getMethod("register", iface).invoke(null, proxy);
            Debug.logInternal("[ranch] TenorClef registered as Ostinato Role.RANCHER runner");
            return true;
        } catch (ClassNotFoundException noApi) {
            return false;
        } catch (ReflectiveOperationException | RuntimeException e) {
            Debug.logInternal("[ranch] could not register Role.RANCHER runner: " + e);
            return false;
        }
    }
}
