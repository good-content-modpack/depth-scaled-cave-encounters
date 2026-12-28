package com.goodcontent.depthscaledcaveencounters;

import com.mojang.brigadier.CommandDispatcher;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.commands.arguments.EntityArgument;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerPlayer;

import java.util.List;

final class DirectorCommands {
    private static final DirectorRuntime RUNTIME = DirectorRuntime.INSTANCE;

    static void register(CommandDispatcher<CommandSourceStack> dispatcher) {
        var root = Commands.literal("depthdirector").requires(source -> source.hasPermission(2))
                .executes(ctx -> help(ctx.getSource()))
                .then(Commands.literal("help").executes(ctx -> help(ctx.getSource())))
                .then(Commands.literal("list").executes(ctx -> {
                    var source = ctx.getSource();
                    var lines = RUNTIME.list(source.getServer());
                    send(source, "Depth Director: " + lines.size() + " encounters/runs", false);
                    lines.forEach(line -> send(source, line, false));
                    return 1;
                }))
                .then(Commands.literal("gauntlet").executes(ctx ->
                        run(ctx.getSource(), "gauntlet", ctx.getSource().getPlayerOrException())));
        for (String action : List.of("status", "inspect", "start", "pause", "resume", "advance", "stop")) {
            root.then(Commands.literal(action)
                    .executes(ctx -> run(ctx.getSource(), action, ctx.getSource().getPlayerOrException()))
                    .then(Commands.argument("player", EntityArgument.player())
                            .executes(ctx -> run(ctx.getSource(), action, EntityArgument.getPlayer(ctx, "player")))));
        }
        dispatcher.register(root);
    }

    private static int help(CommandSourceStack source) {
        return send(source, "/depthdirector list | status [player] | inspect [player]\n"
                + "start [player]: queue one eligible cave encounter. gauntlet: self, ~2 minute escalation.\n"
                + "pause | resume | advance [player]: debug timers only. Live mobs still attack while paused.\n"
                + "stop [player]: end the debug run and remove its mobs, including unloaded mobs when they return.\n"
                + "Use a disposable world: damage and deaths are real.", false);
    }

    private static int run(CommandSourceStack source, String action, ServerPlayer player) {
        if (action.equals("status")) return send(source, RUNTIME.status(player), false);
        if (action.equals("inspect")) return send(source, RUNTIME.inspect(player), false);
        String failure = RUNTIME.control(player, action);
        if (failure != null) {
            source.sendFailure(Component.literal(failure));
            return 0;
        }
        return send(source, "Depth Director debug " + action + ": " + RUNTIME.status(player), true);
    }

    private static int send(CommandSourceStack source, String text, boolean broadcast) {
        source.sendSuccess(() -> Component.literal(text), broadcast);
        return 1;
    }
}
