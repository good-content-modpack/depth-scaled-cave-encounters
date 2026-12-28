package com.goodcontent.depthscaledcaveencounters;

import java.util.function.Supplier;

/** Private-to-Cave transient context; nested/unowned calls mask rather than borrow an outer root. */
final class RootScope<T> {
    private final ThreadLocal<T> active = new ThreadLocal<>();
    T current() { return active.get(); }
    interface Binding extends AutoCloseable { @Override void close(); }
    Binding bind(T value) {
        T previous = active.get();
        if (value == null) active.remove(); else active.set(value);
        return () -> { if (previous == null) active.remove(); else active.set(previous); };
    }
    <R> R call(T value, Supplier<R> action) {
        try (var ignored = bind(value)) { return action.get(); }
    }
}
