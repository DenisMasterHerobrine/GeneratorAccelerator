package dev.denismasterherobrine.generatoraccelerator2.surface;

import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import net.minecraft.world.level.levelgen.SurfaceRules;

/**
 * Whether two surface rules say the same although they are different objects. Some mods build their rules again on every call (Citadel a
 * new sequence, Vanilla Backport every rule in it), so each chunk brings new objects for the same rules.
 *
 * <p>Rules and conditions are compared part by part. A record's parts are its components. A class with its own {@code equals} decides
 * itself. Any other class is compared by its fields, if all are final. What is neither a rule nor a condition is compared by
 * {@code equals}. So a difference GA2 can't see through counts as another rule. Objects both rules share are the same at once, which
 * makes the test cheap where a mod only adds to a large rule.
 */
final class SameRules {
    private SameRules() {}

    private static final Field[] BY_EQUALS = new Field[0], NEVER = new Field[0];

    /** The fields to compare for a class of rules, {@link #BY_EQUALS} or {@link #NEVER}. */
    private static final ClassValue<Field[]> PARTS = new ClassValue<>() {
        @Override
        protected Field[] computeValue(Class<?> type) {
            try {
                if (!type.isRecord() && type.getMethod("equals", Object.class).getDeclaringClass() != Object.class) {
                    return BY_EQUALS;
                }
                List<Field> fields = new ArrayList<>();
                for (Class<?> c = type; c != Object.class; c = c.getSuperclass()) {
                    for (Field f : c.getDeclaredFields()) {
                        if (Modifier.isStatic(f.getModifiers())) {
                            continue;
                        }
                        if (!Modifier.isFinal(f.getModifiers()) || !f.trySetAccessible()) {
                            return NEVER;
                        }
                        fields.add(f);
                    }
                }
                return fields.toArray(new Field[fields.size()]);
            } catch (ReflectiveOperationException | RuntimeException | LinkageError e) {
                return NEVER; // LinkageError: a field's type is a class this side does not have
            }
        }
    };

    static boolean same(Object a, Object b) {
        if (a == b) {
            return true;
        }
        if (a == null || b == null) {
            return false;
        }
        if (a instanceof SurfaceRules.RuleSource || a instanceof SurfaceRules.ConditionSource) {
            return a.getClass() == b.getClass() && sameParts(a, b, PARTS.get(a.getClass()));
        }
        if (a instanceof List<?> x && b instanceof List<?> y) {
            int n = x.size();
            if (y.size() != n) {
                return false;
            }
            for (int i = 0; i < n; i++) {
                if (!same(x.get(i), y.get(i))) {
                    return false;
                }
            }
            return true;
        }
        if (a instanceof Map<?, ?> x && b instanceof Map<?, ?> y) {
            if (x.size() != y.size()) {
                return false;
            }
            for (Map.Entry<?, ?> e : x.entrySet()) {
                Object other = y.get(e.getKey());
                if (other == null || !same(e.getValue(), other)) {
                    return false;
                }
            }
            return true;
        }
        return a.equals(b);
    }

    private static boolean sameParts(Object a, Object b, Field[] parts) {
        if (parts == BY_EQUALS) {
            return a.equals(b);
        }
        if (parts == NEVER) {
            return false;
        }
        try {
            for (Field f : parts) {
                if (!same(f.get(a), f.get(b))) {
                    return false;
                }
            }
            return true;
        } catch (IllegalAccessException e) {
            return false;
        }
    }
}
