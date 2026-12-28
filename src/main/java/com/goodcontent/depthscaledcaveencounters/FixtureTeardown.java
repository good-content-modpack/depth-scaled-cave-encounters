package com.goodcontent.depthscaledcaveencounters;

import java.lang.reflect.Field;
import java.util.ArrayDeque;
import java.util.Arrays;
import java.util.Objects;
import net.minecraft.gametest.framework.GameTestAssertException;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.gametest.framework.GameTestInfo;
import net.minecraft.gametest.framework.GameTestListener;
import net.minecraft.server.level.ServerPlayer;

/** Owns only acquired GameTest resources, including across engine failure and timeout. */
public final class FixtureTeardown {
    private final GameTestInfo test;
    private final Actions actions = new Actions();

    private FixtureTeardown(GameTestInfo test) { this.test = test; }

    public static FixtureTeardown bind(GameTestHelper helper) {
        // 1.20.1 exposes completion listeners on TestInfo, but no helper getter. Match
        // the unique instance field by type (stable in both development and SRG names).
        var fields = Arrays.stream(GameTestHelper.class.getDeclaredFields())
                .filter(field -> field.getType() == GameTestInfo.class && !java.lang.reflect.Modifier.isStatic(field.getModifiers()))
                .toList();
        if (fields.size() != 1) throw new IllegalStateException("Expected one owning GameTestInfo in the fixture helper");
        Field field = fields.get(0);
        if (!field.trySetAccessible()) throw new IllegalStateException("Own fixture cannot observe GameTest completion");
        try {
            var info = (GameTestInfo) field.get(helper);
            var teardown = new FixtureTeardown(info);
            info.addListener(new GameTestListener() {
                @Override public void testStructureLoaded(GameTestInfo ignored) {}
                @Override public void testPassed(GameTestInfo ignored) { teardown.complete(); }
                @Override public void testFailed(GameTestInfo failed) { teardown.actions.close(failed.getError()); }
            });
            return teardown;
        } catch (IllegalAccessException failure) {
            throw new IllegalStateException("Could not attach owned GameTest teardown", failure);
        }
    }

    public void add(Runnable action) { actions.add(action); }

    void removePlayerOnExit(ServerPlayer player) {
        var players = player.server.getPlayerList();
        add(() -> {
            if (players.getPlayer(player.getUUID()) == player) players.remove(player);
        });
    }

    public boolean complete() {
        Throwable original = test.getError();
        Throwable result = actions.close(original);
        if (result != null && original == null) test.fail(result);
        return result == null;
    }

    public void run(Runnable action) { run(action, false); }
    void retry(Runnable action) { run(action, true); }

    private void run(Runnable action, boolean retry) {
        if (test.isDone()) return;
        try { action.run(); }
        catch (GameTestAssertException failure) {
            if (retry) throw failure;
            test.fail(actions.close(failure));
        } catch (RuntimeException | Error failure) {
            test.fail(actions.close(failure));
        }
    }

    static final class Actions {
        private final ArrayDeque<Runnable> pending = new ArrayDeque<>();
        private boolean closed;

        void add(Runnable action) {
            if (closed) throw new IllegalStateException("Cannot acquire a resource after fixture teardown");
            pending.push(Objects.requireNonNull(action));
        }

        Throwable close(Throwable failure) {
            if (closed) return failure;
            closed = true;
            while (!pending.isEmpty()) {
                try { pending.pop().run(); }
                catch (RuntimeException | Error cleanup) {
                    if (failure == null) failure = cleanup;
                    else if (failure != cleanup) failure.addSuppressed(cleanup);
                }
            }
            return failure;
        }
    }
}
