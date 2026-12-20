package dev.mcstatus.watchtower;

import com.google.gson.JsonObject;
import dev.mcstatus.watchtower.core.report.state.StateManager;

import java.io.IOException;
import java.nio.file.Path;
import java.time.Instant;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * The one writer of {@code external_kill_session} in the state file. Every write is one
 * {@link StateManager#batch} edit, so the batch owns the locking and the retry after a storage move; this class
 * takes no path lock of its own. A heartbeat or a clean stop is dropped until {@link #rollForward} has run in this
 * process, so neither can stamp the previous boot's record before the post-mortem has read it.
 */
public final class ExternalKillSessionWriter {

    private static final Logger LOG = Logger.getLogger(ExternalKillSessionWriter.class.getName());
    private static final Set<String> ROLLED = ConcurrentHashMap.newKeySet();

    private ExternalKillSessionWriter() {
    }

    private static String key(Path statePath) {
        return statePath.toAbsolutePath().normalize().toString();
    }

    /** Test hook: forgets which state files were rolled forward in this process. */
    static void resetForTests() {
        ROLLED.clear();
    }

    /**
     * The roll-forward edit. Reads the old boot from the document it is given and writes the new session. A second
     * pass with the same {@code now} (batch may redo an edit) gives the same record.
     */
    static void applyRoll(StateManager.StateEdit edit, Instant now, long cgroupOomKill) {
        JsonObject doc = edit.document();
        JsonObject prev = doc.has("external_kill_session") && doc.get("external_kill_session").isJsonObject()
                ? doc.getAsJsonObject("external_kill_session") : new JsonObject();
        String nowIso = now.toString();
        String prevBootAt = prev.has("boot_at") && !prev.get("boot_at").isJsonNull()
                ? prev.get("boot_at").getAsString() : null;
        String postmortemFor;
        if (nowIso.equals(prevBootAt) && prev.has("postmortem_for") && !prev.get("postmortem_for").isJsonNull()) {
            postmortemFor = prev.get("postmortem_for").getAsString();
        } else {
            postmortemFor = prevBootAt != null && !prevBootAt.isBlank() ? prevBootAt : nowIso;
        }
        JsonObject next = new JsonObject();
        next.addProperty("boot_at", nowIso);
        next.add("clean_stop_at", null);
        next.addProperty("postmortem_for", postmortemFor);
        next.addProperty("last_alive_at", nowIso);
        next.addProperty("cgroup_oom_kill", cgroupOomKill);
        // The last memory sample belongs to the boot that is over; the new boot starts without one.
        next.add("host_memory", null);
        edit.updateExternalKillSession(next);
    }

    /** Starts this boot's session. The old boot becomes {@code postmortem_for}. */
    public static void rollForward(Path statePath, Instant now, long cgroupOomKill) throws IOException {
        StateManager.batch(statePath, edit -> applyRoll(edit, now, cgroupOomKill));
        ROLLED.add(key(statePath));
    }

    /** Stamps the live session. Does nothing before {@link #rollForward} or after {@link #cleanStop}. */
    public static void heartbeat(Path statePath, Instant now, long cgroupOomKill) throws IOException {
        heartbeat(statePath, now, cgroupOomKill, null);
    }

    /**
     * Same, and also keeps the newest host memory split. A null split leaves the one already stored, so a poll with
     * no readable sample never wipes the last good figures the post-mortem will want.
     */
    public static void heartbeat(Path statePath, Instant now, long cgroupOomKill, JsonObject hostMemory)
            throws IOException {
        if (!ROLLED.contains(key(statePath))) {
            return;
        }
        JsonObject patch = new JsonObject();
        patch.addProperty("last_alive_at", now.toString());
        patch.addProperty("cgroup_oom_kill", cgroupOomKill);
        if (hostMemory != null) {
            patch.add("host_memory", hostMemory.deepCopy());
        }
        StateManager.batch(statePath, edit -> edit.updateExternalKillSession(patch));
    }

    /**
     * Marks an orderly stop. Later heartbeats are dropped until the next {@link #rollForward}. Before this process
     * has rolled forward, the record on disk still belongs to the previous boot and its post-mortem has not read it,
     * so the stamp is skipped and logged: stamping it would make a crash of that boot look like a clean stop.
     * Known gap, same as before this writer: a boot that stops or crashes inside the post-mortem delay
     * (about 45 s) never gets its own record, so the next boot cannot report a crash of it.
     */
    public static void cleanStop(Path statePath, Instant now) throws IOException {
        if (!ROLLED.remove(key(statePath))) {
            LOG.log(Level.WARNING, "Clean stop before the external-kill session rolled forward; the previous"
                    + " boot's record is left as it is.");
            return;
        }
        JsonObject patch = new JsonObject();
        patch.addProperty("clean_stop_at", now.toString());
        StateManager.batch(statePath, edit -> edit.updateExternalKillSession(patch));
    }
}
