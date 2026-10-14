package dev.mcstatus.watchtower.neoforge;

import dev.mcstatus.watchtower.DashboardAuthServices;
import dev.mcstatus.watchtower.core.report.ForensicsZipUtil;
import dev.mcstatus.watchtower.EngineProbe;
import dev.mcstatus.watchtower.FactsReader;
import dev.mcstatus.watchtower.OpsScanService;
import dev.mcstatus.watchtower.SupportComposeService;
import dev.mcstatus.watchtower.SnapshotWriter;
import dev.mcstatus.watchtower.WatchtowerConfWriter;
import dev.mcstatus.watchtower.WatchtowerDiskWriter;
import dev.mcstatus.watchtower.WatchtowerPaths;
import dev.mcstatus.watchtower.WatchtowerRuntimeState;
import dev.mcstatus.watchtower.WatchtowerStores;
import dev.mcstatus.watchtower.WatchtowerScheduler;
import dev.mcstatus.watchtower.runtime.ModRuntime;
import dev.mcstatus.watchtower.runtime.ServerContext;
import dev.mcstatus.watchtower.runtime.WatchtowerSample;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.arguments.IntegerArgumentType;
import com.mojang.brigadier.arguments.StringArgumentType;
import com.mojang.brigadier.builder.LiteralArgumentBuilder;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;

import dev.mcstatus.watchtower.core.auth.GeneratedCredentials;
import dev.mcstatus.watchtower.core.status.StatusProjection;
import dev.mcstatus.watchtower.core.collect.ReportArtifactFinder;
import dev.mcstatus.watchtower.core.report.ReportSchedule;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.concurrent.CompletableFuture;

public final class WatchtowerCommands {
    private static final DateTimeFormatter TIME_FMT =
            DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss").withZone(ZoneId.systemDefault());

    private WatchtowerCommands() {
    }

    private static ServerContext contextFor(MinecraftServer server) {
        ServerContext bound = ModRuntime.context();
        if (bound instanceof NeoForgeServerContext neo && neo.server() == server) {
            return bound;
        }
        return new NeoForgeServerContext(server);
    }

    public static void register(
            CommandDispatcher<CommandSourceStack> dispatcher,
            WatchtowerRuntimeState state,
            WatchtowerScheduler scheduler
    ) {
        LiteralArgumentBuilder<CommandSourceStack> root = Commands.literal("watchtower")
                .requires(src -> src.hasPermission(commandPermissionLevel()));

        root.then(Commands.literal("run")
                .executes(ctx -> executeRun(ctx, state, scheduler, null))
                .then(Commands.argument("lookbackHours", IntegerArgumentType.integer(1, 720))
                        .executes(ctx -> executeRun(
                                ctx, state, scheduler,
                                IntegerArgumentType.getInteger(ctx, "lookbackHours")))));

        root.then(Commands.literal("status").executes(ctx -> {
            MinecraftServer server = ctx.getSource().getServer();
            WatchtowerSample.Sample sample = WatchtowerSampler.collect(server);
            StringBuilder sb = new StringBuilder();
            sb.append(String.format("TPS %.2f | MSPT %.1f ms | Players %d",
                    sample.tps(), sample.mspt(), sample.playersOnline()));
            List<String> onlineNames = sample.players().stream()
                    .map(WatchtowerSample.PlayerSample::name)
                    .toList();
            if (!onlineNames.isEmpty() && onlineNames.size() <= 3) {
                sb.append(" — ").append(String.join(", ", onlineNames));
            }
            WatchtowerSample.SessionMspt session = sample.sessionMspt();
            if (session != null && session.since() != null) {
                sb.append(String.format(" | Session max MSPT %.0f", session.max()));
            }
            if (sample.entities() >= 0) {
                sb.append(String.format(" | Entities %,d | Chunks %,d", sample.entities(), sample.chunks()));
            }
            if (sample.modCount() >= 0) {
                sb.append(String.format(" | Mods %d", sample.modCount()));
            }
            String gradeWord = gradeWordFromFacts(state.getLastFactsPath());
            if (gradeWord != null) {
                sb.append(" | ").append(gradeWord);
            }

            Path snapshot = SnapshotWriter.snapshotPath(contextFor(server));
            try {
                if (Files.isRegularFile(snapshot)) {
                    long ageSec = (System.currentTimeMillis() - Files.getLastModifiedTime(snapshot).toMillis()) / 1000;
                    sb.append(String.format(" | Snapshot %ds ago", ageSec));
                }
            } catch (Exception ignored) {
            }

            Path statePath = WatchtowerPaths.statePath(contextFor(server));
            try {
                if (Files.isRegularFile(statePath)) {
                    String stateText = Files.readString(statePath, StandardCharsets.UTF_8);
                    int tpsSamples = countJsonArrayEntries(stateText, "tps_samples");
                    sb.append(String.format(" | Trend samples %d", tpsSamples));
                }
            } catch (Exception ignored) {
            }

            state.getLastReportFinished().ifPresentOrElse(
                    finished -> sb.append(" | Last Support compose ")
                            .append(TIME_FMT.format(finished))
                            .append(state.isLastReportSuccess() ? " OK" : " FAILED")
                            .append(String.format(" (%d active, %d historical issues)",
                                    state.getLastActiveIssueCount(), state.getLastHistoricalIssueCount())),
                    () -> sb.append(" | No Support compose yet")
            );

            if (state.isReportRunning()) {
                sb.append(" | Support compose running...");
            }

            String briefPath = state.getLastBriefPath();
            if (briefPath != null && !briefPath.isBlank()
                    && !ReportArtifactFinder.isSupportArtifact(Path.of(briefPath).getFileName().toString())) {
                sb.append(" | Brief: ").append(briefPath);
            }

            ctx.getSource().sendSuccess(() -> Component.literal(sb.toString()), false);
            return 1;
        }));

        root.then(Commands.literal("issues").executes(ctx -> {
            MinecraftServer server = ctx.getSource().getServer();
            List<FactsReader.IssueSummary> issues = state.getLastActiveIssues();
            // Prefer continuous issues_live when no/legacy facts cache is empty
            if (issues.isEmpty()) {
                try {
                    JsonObject opsCache = WatchtowerStores.ops(contextFor(server)).readDocument();
                    issues = FactsReader.readActiveIssuesLive(opsCache);
                } catch (Exception ignored) {
                }
            }
            if (issues.isEmpty()) {
                String facts = state.getLastFactsPath();
                if (facts != null && !facts.isBlank()
                        && !ReportArtifactFinder.isSupportArtifact(Path.of(facts).getFileName().toString())) {
                    issues = FactsReader.readIssueCounts(Path.of(facts)).activeIssues();
                }
            }
            String gradeWord = gradeWordFromFacts(state.getLastFactsPath());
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
                        issue.severity().toUpperCase(), issue.message());
                ctx.getSource().sendSuccess(() -> Component.literal(line), false);
                if ("CRASH_REPORT".equals(issue.id()) && issue.detailLine() != null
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
        }));

        root.then(Commands.literal("brief").executes(ctx -> {
            MinecraftServer server = ctx.getSource().getServer();
            Path brief = resolveBriefPath(server, state);
            if (brief == null || !Files.isRegularFile(brief)) {
                ctx.getSource().sendFailure(Component.literal(
                        "No legacy brief on disk. Day-to-day tabs use Scanning; "
                                + "compose a Support zip with /watchtower run if you need a shareable brief."));
                return 0;
            }
            try {
                List<String> lines = Files.readAllLines(brief, StandardCharsets.UTF_8);
                int max = Math.min(lines.size(), 24);
                for (int i = 0; i < max; i++) {
                    final String line = lines.get(i);
                    ctx.getSource().sendSuccess(() -> Component.literal(line), false);
                }
                if (lines.size() > max) {
                    ctx.getSource().sendSuccess(
                            () -> Component.literal("... (" + brief + ")"),
                            false
                    );
                }
            } catch (Exception e) {
                ctx.getSource().sendFailure(Component.literal("Failed to read brief: " + e.getMessage()));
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
            String displayHost = "0.0.0.0".equals(host) ? resolvePublicHost(server) : host;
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
            if (!EngineProbe.isAvailable()) {
                ctx.getSource().sendFailure(Component.literal("[Watchtower] " + EngineProbe.getFailureReason()));
                return 0;
            }
            ctx.getSource().sendSuccess(() -> Component.literal("Building support bundle (continuous compose)..."), false);
            CompletableFuture.supplyAsync(() -> {
                try {
                    var result = SupportComposeService.compose(contextFor(server));
                    return "Support: " + result.zipPath() + " ("
                            + ForensicsZipUtil.formatSize(result.sizeBytes()) + ")";
                } catch (Exception e) {
                    WatchtowerMod.LOGGER.warn("[Watchtower] Support compose failed", e);
                    return "Support compose failed: " + (e.getMessage() != null ? e.getMessage() : "unknown error");
                }
            }).thenAccept(msg -> server.execute(() -> {
                if (msg.startsWith("Support:")) {
                    ctx.getSource().sendSuccess(() -> Component.literal("[Watchtower] " + msg), false);
                    WatchtowerCommands.sendFeedback(server, player, msg);
                } else {
                    ctx.getSource().sendFailure(Component.literal("[Watchtower] " + msg));
                }
            }));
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

    private static int executeDashboardResetPassword(
            com.mojang.brigadier.context.CommandContext<CommandSourceStack> ctx,
            boolean clear2fa
    ) {
        var store = DashboardAuthServices.store();
        if (store == null) {
            ctx.getSource().sendFailure(Component.literal("[Watchtower] Dashboard auth is not initialized."));
            return 0;
        }
        try {
            var owner = store.ownerAccount();
            if (owner == null) {
                ctx.getSource().sendFailure(Component.literal("[Watchtower] No owner account found."));
                return 0;
            }
            GeneratedCredentials creds = store.resetAccountPassword(owner.id, clear2fa);
            DashboardAuthServices.invalidateAllSessions();
            WatchtowerMod.LOGGER.info(
                    "[Watchtower] Dashboard login — user: {} password: {} (change on first login)",
                    creds.username(),
                    creds.password()
            );
            String extra = clear2fa ? " 2FA cleared." : "";
            ctx.getSource().sendSuccess(() -> Component.literal(
                    "[Watchtower] Dashboard password reset. New credentials logged once to latest.log."
                            + extra + " (owner account)"
            ), false);
            return 1;
        } catch (Exception e) {
            ctx.getSource().sendFailure(Component.literal("[Watchtower] Password reset failed: " + e.getMessage()));
            return 0;
        }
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
        if (!EngineProbe.isAvailable()) {
            ctx.getSource().sendFailure(Component.literal("[Watchtower] " + EngineProbe.getFailureReason()));
            return 0;
        }
        ctx.getSource().sendSuccess(() -> Component.literal(
                "Composing support bundle from continuous data (not a BAU deep audit)."), false);
        CompletableFuture.supplyAsync(() -> {
            try {
                var result = SupportComposeService.compose(contextFor(server));
                return "Support bundle: " + result.zipPath() + " ("
                        + ForensicsZipUtil.formatSize(result.sizeBytes()) + ")";
            } catch (Exception e) {
                WatchtowerMod.LOGGER.error("[Watchtower] Support compose failed", e);
                return "Support compose failed: " + (e.getMessage() != null ? e.getMessage() : "unknown error");
            }
        }).thenAccept(msg -> server.execute(() -> {
            if (msg.startsWith("Support bundle:")) {
                ctx.getSource().sendSuccess(() -> Component.literal("[Watchtower] " + msg), false);
                WatchtowerCommands.sendFeedback(server, player, msg);
            } else {
                ctx.getSource().sendFailure(Component.literal("[Watchtower] " + msg));
            }
        }));
        if (lookbackHours != null) {
            ctx.getSource().sendSuccess(() -> Component.literal(
                    "Note: lookback hours apply to legacy deep audits only; compose uses live Scanning data."), false);
        }
        return 1;
    }

    private static Path resolveBriefPath(MinecraftServer server, WatchtowerRuntimeState state) {
        String last = state.getLastBriefPath();
        if (last != null && !last.isBlank()) {
            Path p = Path.of(last);
            String name = p.getFileName() != null ? p.getFileName().toString() : "";
            if (Files.isRegularFile(p) && !ReportArtifactFinder.isSupportArtifact(name)) {
                return p;
            }
        }

        Path reportsDir = WatchtowerPaths.reportDir(contextFor(server));
        try {
            return ReportArtifactFinder.findLatestBrief(reportsDir);
        } catch (Exception e) {
            WatchtowerMod.LOGGER.warn("Failed to locate brief report: {}", e.toString());
            return null;
        }
    }

    private static String gradeWordFromFacts(String factsPath) {
        if (factsPath == null || factsPath.isBlank()) {
            return null;
        }
        Path path = Path.of(factsPath);
        if (!Files.isRegularFile(path)) {
            return null;
        }
        try {
            JsonObject facts = JsonParser.parseString(Files.readString(path, StandardCharsets.UTF_8)).getAsJsonObject();
            if (facts.has("scorecard") && facts.get("scorecard").isJsonObject()) {
                JsonObject scorecard = facts.getAsJsonObject("scorecard");
                if (scorecard.has("grade_word") && !scorecard.get("grade_word").isJsonNull()) {
                    String word = scorecard.get("grade_word").getAsString();
                    if (!word.isBlank()) {
                        return word;
                    }
                }
            }
            if (facts.has("health") && facts.get("health").isJsonObject()) {
                JsonObject health = facts.getAsJsonObject("health");
                if (health.has("status") && !health.get("status").isJsonNull()) {
                    return StatusProjection.wordForStatus(health.get("status").getAsString());
                }
            }
        } catch (Exception ignored) {
            return null;
        }
        return null;
    }

    private static int countJsonArrayEntries(String json, String key) {
        int idx = json.indexOf("\"" + key + "\"");
        if (idx < 0) {
            return 0;
        }
        int start = json.indexOf('[', idx);
        if (start < 0) {
            return 0;
        }
        int depth = 0;
        int count = 0;
        for (int i = start; i < json.length(); i++) {
            char c = json.charAt(i);
            if (c == '[') {
                depth++;
            } else if (c == ']') {
                depth--;
                if (depth == 0) {
                    break;
                }
            } else if (c == '{' && depth == 1) {
                count++;
            }
        }
        return count;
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

    private static String resolvePublicHost(MinecraftServer server) {
        try {
            String env = System.getenv("SERVER_IP");
            if (env != null && !env.isBlank()) {
                return env.strip();
            }
            return java.net.InetAddress.getLocalHost().getHostAddress();
        } catch (Exception e) {
            return "localhost";
        }
    }

    public static void sendFeedback(MinecraftServer server, ServerPlayer player, String message) {
        WatchtowerMod.LOGGER.info("[Watchtower] {}", message);
        if (player != null) {
            player.sendSystemMessage(Component.literal("[Watchtower] " + message));
        }
    }
}