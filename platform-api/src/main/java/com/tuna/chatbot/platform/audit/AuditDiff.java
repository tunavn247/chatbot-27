package com.tuna.chatbot.platform.audit;

import java.lang.reflect.RecordComponent;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Set;

/**
 * CF-45: tên các trường đã đổi giữa hai bản chụp (record cùng kiểu). Chỉ trả <b>tên</b>, không trả giá trị — an toàn
 * cho trường nhạy cảm (system prompt…). {@code BigDecimal} so theo giá trị ({@code 0.5} = {@code 0.50}).
 */
public final class AuditDiff {

    private AuditDiff() {}

    public static <T extends Record> List<String> changedFields(T before, T after, Set<String> ignored) {
        if (!before.getClass().equals(after.getClass())) {
            throw new IllegalArgumentException("Hai bản chụp khác kiểu");
        }
        List<String> changed = new ArrayList<>();
        for (RecordComponent component : before.getClass().getRecordComponents()) {
            if (ignored.contains(component.getName())) {
                continue;
            }
            try {
                Object a = component.getAccessor().invoke(before);
                Object b = component.getAccessor().invoke(after);
                if (!same(a, b)) {
                    changed.add(component.getName());
                }
            } catch (ReflectiveOperationException e) {
                throw new IllegalStateException(e);
            }
        }
        return changed;
    }

    private static boolean same(Object a, Object b) {
        if (a instanceof java.math.BigDecimal x && b instanceof java.math.BigDecimal y) {
            return x.compareTo(y) == 0;
        }
        return Objects.equals(a, b);
    }
}
