package xyz.qincai.celerycollision;

import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.util.Collections;
import java.util.Set;
import java.util.WeakHashMap;

/** Shared with the plugin through the system class loader, with no persistent entity tags. */
public final class CollisionBridge {
    static volatile boolean active;
    private static final Set<Object> marked = Collections.newSetFromMap(new WeakHashMap<>());
    private static long skipped;
    private static final ClassValue<MethodHandle[]> CHECKS = new ClassValue<>() {
        @Override protected MethodHandle[] computeValue(Class<?> type) {
            try {
                String[] names = {"hasCustomName", "isLeashed", "isPassenger", "isVehicle", "isInLove"};
                MethodHandle[] checks = new MethodHandle[names.length];
                for (int i = 0; i < names.length; i++) {
                    checks[i] = MethodHandles.publicLookup().unreflect(type.getMethod(names[i]))
                            .asType(MethodType.methodType(boolean.class, Object.class));
                }
                return checks;
            } catch (ReflectiveOperationException e) {
                throw new IllegalStateException("Cannot check animal exemptions", e);
            }
        }
    };

    public static boolean isActive() { return active; }
    public static void setActive() { active = true; }
    public static void mark(Object entity, boolean value) {
        if (value && active) marked.add(entity); else marked.remove(entity);
    }
    public static void clear() { marked.clear(); }
    public static long skipped() { return skipped; }

    public static boolean skip(Object first, Object second) {
        if (!active || !marked.contains(first) || !marked.contains(second)) return false;
        try {
            if (!eligible(first) || !eligible(second)) return false;
            skipped++;
            return true;
        } catch (Throwable e) {
            active = false;
            clear();
            System.err.println("[Celery collision agent] Exemption check failed; pushing restored: " + e);
            return false;
        }
    }
    private static boolean eligible(Object animal) throws Throwable {
        for (MethodHandle check : CHECKS.get(animal.getClass())) {
            if ((boolean) check.invokeExact(animal)) return false;
        }
        return true;
    }
}
