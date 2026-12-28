package com.goodcontent.depthscaledcaveencounters;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.mojang.authlib.GameProfile;
import com.mojang.brigadier.exceptions.CommandSyntaxException;
import io.netty.channel.embedded.EmbeddedChannel;
import net.minecraft.core.BlockPos;
import net.minecraft.network.Connection;
import net.minecraft.network.protocol.PacketFlow;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.block.Blocks;
import java.util.List;
import java.util.UUID;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.resources.ResourceLocation;
import net.minecraftforge.event.RegisterGameTestsEvent;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.common.Mod;
import net.minecraftforge.gametest.GameTestHolder;
import net.minecraftforge.gametest.PrefixGameTestTemplate;

/** Nonshipping registry-dependent assertions migrated verbatim in meaning from the JVM fixture. */
@GameTestHolder(DepthDirectorMod.MOD_ID)
@PrefixGameTestTemplate(false)
@Mod.EventBusSubscriber(modid = DepthDirectorMod.MOD_ID, bus = Mod.EventBusSubscriber.Bus.MOD)
public final class GeologicalDefinitionGameTests {
    private static final ResourceLocation ID = new ResourceLocation("fixture", "ivory");
    private GeologicalDefinitionGameTests() {}

    @SubscribeEvent public static void register(RegisterGameTestsEvent event) {
        event.register(GeologicalDefinitionGameTests.class);
    }

    private static JsonObject valid() {
        return JsonParser.parseString("""
                {"schema_version":1,"raw_rock_tag":"fixture:raw_ivory","ordinary_admission":0.25,
                 "ordinary":[{"entity":"fixture:spider","role":"line","minimum_depth":0.35,"weight":1,"cost":4}],
                 "director":[{"entity":"fixture:spider","role":"line","minimum_depth":0.35,"weight":2,"cost":4}]}
                """).getAsJsonObject();
    }

    @GameTest(templateNamespace = DepthDirectorMod.MOD_ID, template = "director_cave", timeoutTicks = 100)
    public static void geologicalWeightsMayDifferButDepthAndCostMayNot(GameTestHelper helper) {
        GeologicalDefinition definition = GeologicalDefinition.parse(ID, valid());
        helper.assertTrue(Double.compare(.25, definition.ordinaryAdmission()) == 0, "ordinary admission must remain exactly .25");
        helper.assertTrue(definition.ordinary().get(0).sameLimits(definition.director().get(0)),
                "ordinary/director weights may differ with identical canonical limits");
        JsonObject changed = valid();
        changed.getAsJsonArray("director").get(0).getAsJsonObject().addProperty("minimum_depth", .1);
        GeologicalDefinition divergent = GeologicalDefinition.parse(ID, changed);
        helper.assertTrue(!divergent.ordinary().get(0).sameLimits(divergent.director().get(0)),
                "changed minimum depth must not have identical canonical limits");
        helper.succeed();
    }

    @GameTest(templateNamespace = DepthDirectorMod.MOD_ID, template = "director_cave", timeoutTicks = 100)
    public static void geologicalProbabilityHeaviesAndConditionsAreRejected(GameTestHelper helper) {
        JsonObject probability = valid(); probability.addProperty("ordinary_admission", 1.1);
        rejectsIllegalArgument(helper, () -> GeologicalDefinition.parse(ID, probability), "probability 1.1");
        JsonObject heavy = valid(); heavy.getAsJsonArray("ordinary").get(0).getAsJsonObject().addProperty("role", "heavy");
        rejectsIllegalArgument(helper, () -> GeologicalDefinition.parse(ID, heavy), "ordinary heavy");
        JsonObject condition = valid(); condition.getAsJsonArray("ordinary").get(0).getAsJsonObject().addProperty("condition", "rock_color_is_cold");
        rejectsIllegalArgument(helper, () -> GeologicalDefinition.parse(ID, condition), "unknown condition");
        checkOperatorCommands(helper);
    }

    // Exercise the registered tree in the nonshipping native fixture with a live server and an isolated player.
    private static void checkOperatorCommands(GameTestHelper helper) {
        var teardown = FixtureTeardown.bind(helper);
        teardown.run(() -> exerciseOperatorCommands(helper, teardown));
    }

    private static void exerciseOperatorCommands(GameTestHelper helper, FixtureTeardown teardown) {
        var level = helper.getLevel();
        var server = level.getServer();
        var data = DirectorSavedData.get(server);
        var player = new ServerPlayer(server, level, new GameProfile(UUID.randomUUID(), "DebugDirector"));
        var connection = new Connection(PacketFlow.SERVERBOUND);
        var channel = new EmbeddedChannel(connection);
        teardown.add(channel::finishAndReleaseAll);
        teardown.add(() -> data.removeFixtureTrack(player.getUUID()));
        teardown.removePlayerOnExit(player);
        server.getPlayerList().placeNewPlayer(connection, player);
        player.setGameMode(GameType.SURVIVAL);
        var pos = helper.absolutePos(new BlockPos(1, 1, 1));
        var roof = pos.above(12);
        helper.assertTrue(level.getBlockEntity(roof) == null, "Operator fixture cannot overwrite a block entity");
        var original = level.getBlockState(roof);
        teardown.add(() -> level.setBlockAndUpdate(roof, original));
        level.setBlockAndUpdate(roof, Blocks.STONE.defaultBlockState());
        player.setNoGravity(true);
        player.setInvulnerable(true);
        player.moveTo(pos.getX() + .5, pos.getY(), pos.getZ() + .5);
        var neighbor = new ServerPlayer(server, level, new GameProfile(UUID.randomUUID(), "CaveNeighbor"));
        var secondConnection = new Connection(PacketFlow.SERVERBOUND);
        var secondChannel = new EmbeddedChannel(secondConnection);
        teardown.add(secondChannel::finishAndReleaseAll);
        teardown.add(() -> data.removeFixtureTrack(neighbor.getUUID()));
        teardown.removePlayerOnExit(neighbor);
        server.getPlayerList().placeNewPlayer(secondConnection, neighbor);
        neighbor.setGameMode(GameType.SURVIVAL);
        neighbor.setNoGravity(true);
        neighbor.setInvulnerable(true);
        var secondRoof = roof.east(3);
        helper.assertTrue(level.getBlockEntity(secondRoof) == null, "Operator fixture cannot overwrite a block entity");
        var previousRoof = level.getBlockState(secondRoof);
        teardown.add(() -> level.setBlockAndUpdate(secondRoof, previousRoof));
        level.setBlockAndUpdate(secondRoof, Blocks.STONE.defaultBlockState());
        neighbor.moveTo(pos.getX() + 3.5, pos.getY(), pos.getZ() + .5);
        var source = player.createCommandSourceStack().withPermission(2).withSuppressedOutput();
        var dispatcher = server.getCommands().getDispatcher();
        data.track(player.getUUID()).pressure(.45);
        var runtime = DirectorRuntime.INSTANCE;
        teardown.add(() -> runtime.stopDebug(server, player.getUUID()));
        java.util.function.ToIntFunction<String> command = name -> {
            try { return dispatcher.execute("depthdirector " + name, source); }
            catch (CommandSyntaxException error) { throw new AssertionError(error); }
        };
        helper.assertTrue(!dispatcher.getRoot().getChild("depthdirector").canUse(source.withPermission(0)), "Non-operator access");
        for (String name : List.of("help", "status", "inspect", "start", "stop", "gauntlet", "pause", "list")) {
            helper.assertTrue(command.applyAsInt(name) == 1, "Failed command: " + name);
        }
        helper.runAfterDelay(21, () -> teardown.run(() -> {
            helper.assertTrue(runtime.status(player).contains("pressure=0.000") && command.applyAsInt("advance") == 0,
                    "Paused pressure advanced");
            helper.assertTrue(command.applyAsInt("resume") == 1 && command.applyAsInt("advance") == 1, "Resume/advance failed");
        }));
        helper.runAfterDelay(43, () -> teardown.run(() -> {
                helper.assertTrue(runtime.status(player).contains("phase=warning"), "Expected native warning: " + runtime.status(player));
                helper.assertTrue(runtime.inspect(player).contains("participants=1") && !runtime.isParticipant(neighbor)
                        && command.applyAsInt("stop CaveNeighbor") == 0, "Nearby player was pulled into the debug run");
                double ordinary = data.peekTrack(neighbor.getUUID()).pressure();
                helper.assertTrue(ordinary > 0 && ordinary < .02, "Nearby pressure did not follow ordinary pacing: " + ordinary);
                runtime.persist(server);
                helper.assertTrue(data.encounters().getList("List", net.minecraft.nbt.Tag.TAG_COMPOUND).isEmpty(),
                        "Transient encounter entered saved data");
                helper.assertTrue(command.applyAsInt("inspect") == 1 && command.applyAsInt("stop") == 1
                        && command.applyAsInt("stop") == 0, "Stop must require a debug run");
                helper.assertTrue(!runtime.isParticipant(player) && data.peekTrack(player.getUUID()).pressure() == .45,
                        "Debug command changed saved player pressure or left ownership behind");
                if (teardown.complete()) helper.succeed();
        }));
    }

    // Assertion adapter only: unexpected exceptions/errors propagate; no bootstrap is attempted here.
    private static void rejectsIllegalArgument(GameTestHelper helper, Runnable assertion, String label) {
        boolean rejected = false;
        try { assertion.run(); } catch (IllegalArgumentException expected) { rejected = true; }
        helper.assertTrue(rejected, "expected IllegalArgumentException for " + label);
    }
}
