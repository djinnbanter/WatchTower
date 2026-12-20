package dev.mcstatus.watchtower.neoforge;

import dev.mcstatus.watchtower.core.util.Times;
import java.util.Locale;
import dev.mcstatus.watchtower.core.storage.EngineAvailability;
import dev.mcstatus.watchtower.DashboardAuthServices;
import dev.mcstatus.watchtower.FactsReader;
import dev.mcstatus.watchtower.OpsScanService;
import dev.mcstatus.watchtower.SupportComposeRunner;
import dev.mcstatus.watchtower.WatchtowerConfWriter;
import dev.mcstatus.watchtower.WatchtowerDiskWriter;
import dev.mcstatus.watchtower.WatchtowerPaths;
import dev.mcstatus.watchtower.WatchtowerRuntimeState;
import dev.mcstatus.watchtower.WatchtowerScheduler;
import dev.mcstatus.watchtower.runtime.ModRuntime;
import dev.mcstatus.watchtower.runtime.ServerContext;
import dev.mcstatus.watchtower.runtime.WatchtowerSample;

import com.google.gson.JsonObject;
import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.arguments.IntegerArgumentType;
import com.mojang.brigadier.arguments.StringArgumentType;
import com.mojang.brigadier.builder.LiteralArgumentBuilder;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;

import dev.mcstatus.watchtower.core.WatchtowerFiles;
import dev.mcstatus.watchtower.core.rulebook.RulebookText;
import dev.mcstatus.watchtower.core.report.engine.ReportSchedule;

import java.io.IOException;
import java.nio.file.Path;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.List;

public final class WatchtowerCommands {
    private static final DateTimeFormatter TIME_FMT =
            Times.pattern("yyyy-MM-dd HH:mm:ss").withZone(Times.displayZone());

    private WatchtowerCommands() {
    }

    private static ServerContext contextFor(MinecraftServer server) {
        ServerContext bound = ModRuntime.context();
        if (bound instanceof NeoForgeServerContext neo && neo.server() == server) {
            return bound;
        }
        return new NeoForgeServerContext(server);
    }

    /** The name lookup runs once on a job thread, never on the server thread. */
    private static volatile PublicHostResolver publicHost;

    public static void register(
            CommandDispatcher<CommandSourceStack> dispatcher,
            WatchtowerRuntimeState state,
            WatchtowerScheduler scheduler
    ) {
        PublicHostResolver resolver = PublicHostResolver.forWorker(task ->
                WatchtowerRuntimeState.jobsOf(state).once("public-host", dev.mcstatus.watchtower.runtime.Owner.WORLD, task));
        publicHost = resolver;
        resolver.warm();
        LiteralArgumentBuilder<CommandSourceStack> root = Commands.literal("watchtower")
                .requires(src -> src.hasPermission(commandPermissionLevel()));

        root.then(Commands.literal("run")
                .executes(ctx -> executeRun(ctx, state, scheduler, null))
                .then(Commands.argument("lookbackHours", IntegerArgumentType.integer(1, 720))
                        .executes(ctx -> executeRun(
                                ctx, state, scheduler,
                                IntegerArgumentType.getInteger(ctx, "lookbackHours")))));

        root.then(Commands.literal("status").executes(timed("status", ctx -> {
            MinecraftServer server = ctx.getSource().getServer();
            WatchtowerSample.Sample sample = WatchtowerSampler.collect(server);
            StringBuilder sb = new StringBuilder();
            if (Double.isNaN(sample.mspt())) {
                sb.append(String.format(Locale.ROOT, "TPS %s | MSPT %s | Players %d",
                        dev.mcstatus.watchtower.core.rulebook.RulebookText.say("text.common.no_tick_reading", java.util.Map.of()),
                        dev.mcstatus.watchtower.core.rulebook.RulebookText.say("text.common.no_tick_reading", java.util.Map.of()),
                        sample.playersOnline()));
            } else {
                sb.append(String.format(Locale.ROOT, "TPS %.2f | MSPT %.1f ms | Players %d",
                        sample.tps(), sample.mspt(), sample.playersOnline()));
            }
            List<String> onlineNames = sample.players().stream()
                    .map(WatchtowerSample.PlayerSample::name)
                    .toList();
            if (!onlineNames.isEmpty() && onlineNames.size() <= 3) {
                sb.append(" — ").append(String.join(", ", onlineNames));
            }
            WatchtowerSample.SessionMspt session = sample.sessionMspt();
            if (session != null && session.since() != null) {
                sb.append(String.format(Locale.ROOT, " | Session max MSPT %.0f", session.max()));
            }
            if (sample.entities() >= 0) {
                sb.append(String.format(Locale.ROOT, " | Entities %,d | Chunks %,d", sample.entities(), sample.chunks()));
            }
            if (sample.modCount() >= 0) {
                sb.append(String.format(Locale.ROOT, " | Mods %d", sample.modCount()));
            }
            sb.append(CommandStatusCache.statusTail(
                    state, CommandStatusCache.current(), System.currentTimeMillis(), TIME_FMT));

            ctx.getSource().sendSuccess(() -> Component.literal(sb.toString()), false);
            return 1;
        })));

        root.then(Commands.literal("issues").executes(timed("issues", ctx -> {
            MinecraftServer server = ctx.getSource().getServer();
            // Memory and the copy the writer thread keeps: the tick never reads a file here (R49 T5).
            CommandStatusCache.Snapshot cache = CommandStatusCache.current();
            List<FactsReader.IssueSummary> issues = CommandStatusCache.issues(state, cache);
            String gradeWord = cache.gradeWord();
            if (gradeWord != null) {
                final String statusLine = "Status: " + gradeWord;
                ctx.getSource().sendSuccess(() -> Component.literal(statusLine), false);
            }
            if (issues.isEmpty()) {
                ctx.getSource().sendSuccess(
                        () -> Component.literal("No active issues — Scanning keeps the Issues ledger current."),
                        false
                );
                return 1;
            }
            int max = Math.min(issues.size(), 12);
            for (int i = 0; i < max; i++) {
                FactsReader.IssueSummary issue = issues.get(i);
                final String line = String.format("[%s] %s",
                        issue.severity().toUpperCase(Locale.ROOT), issue.message());
                ctx.getSource().sendSuccess(() -> Component.literal(line), false);
                if ("issue.crash.report-waiting".equals(issue.id()) && issue.detailLine() != null
                        && !issue.detailLine().isBlank()) {
                    final String detail = "  → " + issue.detailLine();
                    ctx.getSource().sendSuccess(() -> Component.literal(detail), false);
                }
            }
            if (issues.size() > max) {
                final int remaining = issues.size() - max;
                ctx.getSource().sendSuccess(
                        () -> Component.literal("... and " + remaining + " more"),
                        false
                );
            }
            return 1;
        })));

        root.then(Commands.literal("brief").executes(ctx -> {
            MinecraftServer server = ctx.getSource().getServer();
            try {
                WatchtowerCommandText.BriefText brief = WatchtowerCommandText.resolveBrief(
                        WatchtowerPaths.reportDir(contextFor(server)), state.getLastBriefPath());
                if (brief == null) {
                    ctx.getSource().sendFailure(Component.literal(
                            "No legacy brief on disk. Day-to-day tabs use Scanning; "
                                    + "compose a Support zip with /watchtower run if you need a shareable brief."));
                    return 0;
                }
                for (String line : WatchtowerCommandText.briefMessages(brief)) {
                    ctx.getSource().sendSuccess(() -> Component.literal(line), false);
                }
            } catch (Exception e) {
                ctx.getSource().sendFailure(Component.literal(WatchtowerCommandText.briefReadFailure(e)));
                return 0;
            }
            return 1;
        }));

        root.then(Commands.literal("pin")
                .executes(ctx -> executePin(ctx, null))
                .then(Commands.argument("note", StringArgumentType.greedyString())
                        .executes(ctx -> executePin(ctx, StringArgumentType.getString(ctx, "note")))));

        root.then(Commands.literal("url").executes(ctx -> {
            MinecraftServer server = ctx.getSource().getServer();
            String host = WatchtowerConfig.DASHBOARD_BIND_HOST.get();
            int port = WatchtowerConfig.DASHBOARD_PORT.get();
            String displayHost = "0.0.0.0".equals(host) ? resolvePublicHost() : host;
            String url = "http://" + displayHost + ":" + port;
            ctx.getSource().sendSuccess(() -> Component.literal("Dashboard: " + url), false);
            if ("0.0.0.0".equals(host)) {
                ctx.getSource().sendSuccess(() -> Component.literal(
                        "Warning: dashboard binds to all interfaces (0.0.0.0). Use firewall or bind to 127.0.0.1."), false);
            }
            return 1;
        }));

        root.then(Commands.literal("diagnostics").executes(ctx -> {
            MinecraftServer server = ctx.getSource().getServer();
            ServerPlayer player = ctx.getSource().getPlayer();
            if (!EngineAvailability.isAvailable()) {
                ctx.getSource().sendFailure(Component.literal("[WatchTower] " + EngineAvailability.getFailureReason()));
                return 0;
            }
            if (state.isReportRunning()) {
                ctx.getSource().sendFailure(Component.literal(
                        "[WatchTower] " + RulebookText.say("text.common.report_already_running", java.util.Map.of())));
                return 0;
            }
            startCompose(contextFor(server), server, ctx.getSource(), player, state);
            return 1;
        }));

        LiteralArgumentBuilder<CommandSourceStack> schedule = Commands.literal("schedule");
        schedule.then(Commands.literal("show").executes(ctx -> {
            ReportSchedule effectiveSchedule = scheduler.effectiveSchedule();
            if (!effectiveSchedule.isEnabled()) {
                ctx.getSource().sendSuccess(() -> Component.literal("Scheduled reports: off"), false);
            } else if (effectiveSchedule.mode() == ReportSchedule.ScheduleMode.WALL_CLOCK) {
                String times = effectiveSchedule.wallClockHours().stream()
                        .map(ReportSchedule::formatHour)
                        .reduce((a, b) -> a + " and " + b)
                        .orElse("00:00");
                ctx.getSource().sendSuccess(
                        () -> Component.literal("Scheduled reports: twice daily at " + times + " (server time)"),
                        false
                );
            } else {
                ctx.getSource().sendSuccess(
                        () -> Component.literal("Scheduled reports: every " + effectiveSchedule.intervalMinutes() + " minutes"),
                        false
                );
            }
            return 1;
        }));

        schedule.then(Commands.literal("off").executes(ctx -> {
            try {
                WatchtowerConfWriter.persistReportSchedule(contextFor(ctx.getSource().getServer()), ReportSchedule.off());
            } catch (IOException e) {
                scheduler.setReportSchedule(ReportSchedule.off());
                WatchtowerMod.LOGGER.warn("Failed to persist schedule off: {}", e.toString());
            }
            ctx.getSource().sendSuccess(() -> Component.literal("Scheduled reports disabled."), true);
            return 1;
        }));

        schedule.then(Commands.literal("set")
                .then(Commands.argument("minutes", IntegerArgumentType.integer(1, 10080))
                        .executes(ctx -> {
                            int minutes = IntegerArgumentType.getInteger(ctx, "minutes");
                            try {
                                WatchtowerConfWriter.persistReportSchedule(
                                        contextFor(ctx.getSource().getServer()),
                                        ReportSchedule.interval(minutes)
                                );
                            } catch (IOException e) {
                                scheduler.setReportSchedule(ReportSchedule.interval(minutes));
                                WatchtowerMod.LOGGER.warn("Failed to persist schedule: {}", e.toString());
                            }
                            ctx.getSource().sendSuccess(
                                    () -> Component.literal("Scheduled reports every " + minutes + " minutes."),
                                    true
                            );
                            return 1;
                        })));

        root.then(schedule);

        LiteralArgumentBuilder<CommandSourceStack> dashboard = Commands.literal("dashboard")
                .requires(src -> src.hasPermission(4));
        dashboard.then(Commands.literal("reset-password")
                .executes(ctx -> executeDashboardResetPassword(ctx, false))
                .then(Commands.literal("clear-2fa")
                        .executes(ctx -> executeDashboardResetPassword(ctx, true))));
        root.then(dashboard);

        dispatcher.register(root);
    }

    /** Read at command execution time — config is not loaded during RegisterCommandsEvent. */
    private static int commandPermissionLevel() {
        try {
            return WatchtowerConfig.COMMAND_PERMISSION_LEVEL.get();
        } catch (IllegalStateException e) {
            return 2;
        }
    }

    /** Who typed the command: "console", or "player:<uuid> <name>". The audit row cuts it to 64 characters. */
    private static String commandActor(CommandSourceStack source) {
        var player = source.getPlayer();
        return player == null ? "console" : "player:" + player.getUUID() + " " + player.getGameProfile().getName();
    }

    private static int executeDashboardResetPassword(
            com.mojang.brigadier.context.CommandContext<CommandSourceStack> ctx,
            boolean clear2fa
    ) {
        try {
            // The new password is only in watchtower/first-password.txt, never in a log or chat line.
            DashboardAuthServices.resetOwnerPassword(clear2fa, commandActor(ctx.getSource()));
            String extra = clear2fa ? " 2FA cleared." : "";
            ctx.getSource().sendSuccess(() -> Component.literal(
                    "[WatchTower] Dashboard password reset. The new password is in watchtower/first-password.txt."
                            + extra + " (owner account)"
            ), false);
            return 1;
        } catch (IllegalStateException e) {
            ctx.getSource().sendFailure(Component.literal("[WatchTower] " + e.getMessage()));
            return 0;
        } catch (Exception e) {
            ctx.getSource().sendFailure(Component.literal("[WatchTower] Password reset failed: " + e.getMessage()));
            return 0;
        }
    }

    /** Logs how long a command took to build its answer, in microseconds, at debug (R49: the tick stays short). */
    private static com.mojang.brigadier.Command<CommandSourceStack> timed(
            String name, com.mojang.brigadier.Command<CommandSourceStack> body) {
        return ctx -> {
            long started = System.nanoTime();
            try {
                return body.run(ctx);
            } finally {
                WatchtowerMod.LOGGER.debug("[command] /watchtower {} built in {} us", name,
                        (System.nanoTime() - started) / 1000L);
            }
        };
    }

    private static int executeRun(
            com.mojang.brigadier.context.CommandContext<CommandSourceStack> ctx,
            WatchtowerRuntimeState state,
            WatchtowerScheduler scheduler,
            Integer lookbackHours
    ) {
        MinecraftServer server = ctx.getSource().getServer();
        ServerPlayer player = ctx.getSource().getPlayer();
        scheduler.sampleNow(contextFor(server));
        if (!EngineAvailability.isAvailable()) {
            ctx.getSource().sendFailure(Component.literal("[WatchTower] " + EngineAvailability.getFailureReason()));
            return 0;
        }
        if (state.isReportRunning()) {
            ctx.getSource().sendFailure(Component.literal(
                    "[WatchTower] " + RulebookText.say("text.common.report_already_running", java.util.Map.of())));
            return 0;
        }
        startCompose(contextFor(server), server, ctx.getSource(), player, state);
        if (lookbackHours != null) {
            ctx.getSource().sendSuccess(() -> Component.literal(
                    "Note: lookback hours apply to legacy deep audits only; compose uses live Scanning data."), false);
        }
        return 1;
    }

    /**
     * Runs the compose as the support-compose job (single flight, on Jobs), not on the common pool. The runner
     * ends the report lock and reports the result and any failure through {@code feedback}.
     */
    private static void startCompose(ServerContext context, MinecraftServer server, CommandSourceStack source,
                                     ServerPlayer player, WatchtowerRuntimeState state) {
        SupportComposeRunner.runAsync(context, state, msg -> server.execute(() -> {
            if (msg.startsWith("Support bundle:")) {
                source.sendSuccess(() -> Component.literal("[WatchTower] " + msg), false);
                WatchtowerCommands.sendFeedback(server, player, msg);
            } else if (msg.startsWith("Composing support bundle")) {
                source.sendSuccess(() -> Component.literal("[WatchTower] " + msg), false);
            } else {
                // A refusal or a failure from the runner: red, not the success colour.
                source.sendFailure(Component.literal("[WatchTower] " + msg));
            }
        }), false);
    }

    private static int executePin(com.mojang.brigadier.context.CommandContext<CommandSourceStack> ctx, String note) {
        MinecraftServer server = ctx.getSource().getServer();
        CommandSourceStack source = ctx.getSource();
        try {
            var context = contextFor(server);
            // Copy what only the server thread may read. The log tail and the file writes happen on the writer.
            OpsScanService.IncidentInputs inputs = OpsScanService.captureIncidentInputs(context);
            boolean queued = WatchtowerDiskWriter.submit("pin-incident", () -> {
                try {
                    JsonObject incident = OpsScanService.buildManualIncident(context, note, "manual", inputs);
                    OpsScanService.writeIncident(context, incident);
                    String id = incident.get("id").getAsString();
                    String narrative = incident.has("narrative") ? incident.get("narrative").getAsString() : id;
                    server.execute(() -> source.sendSuccess(
                            () -> Component.literal("Lag incident pinned: " + id + " — " + narrative), false));
                } catch (Exception e) {
                    server.execute(() -> source.sendFailure(Component.literal("Pin failed: " + e.getMessage())));
                }
            });
            if (!queued) {
                source.sendFailure(Component.literal("Pin failed: WatchTower is stopping"));
                return 0;
            }
            // The result line follows when the write is done. Remote consoles only see this one.
            source.sendSuccess(() -> Component.literal("Pinning lag incident..."), false);
            return 1;
        } catch (Exception e) {
            source.sendFailure(Component.literal("Pin failed: " + e.getMessage()));
            return 0;
        }
    }

    private static String resolvePublicHost() {
        PublicHostResolver resolver = publicHost;
        String host = resolver == null ? "" : resolver.current();
        return host.isEmpty() ? "localhost" : host;
    }

    public static void sendFeedback(MinecraftServer server, ServerPlayer player, String message) {
        WatchtowerMod.LOGGER.info("[Watchtower] {}", message);
        if (player != null) {
            player.sendSystemMessage(Component.literal("[WatchTower] " + message));
        }
    }
}