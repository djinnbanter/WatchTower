package dev.mcstatus.watchtower;

import dev.mcstatus.watchtower.runtime.Jobs;
import dev.mcstatus.watchtower.runtime.ModRuntime;

/**
 * Reads the one {@link Jobs} holder ({@link WatchtowerRuntimeState#jobs()}, ruling D6) for the schedulers and caches
 * that have no state of their own to ask. With no runtime state bound it reads {@link WatchtowerRuntimeState#jobsOf}
 * of null: the last server start's {@code Jobs} once one was marked (after that server's stop it refuses, so a late
 * caller starts no thread), and before any server start (unit tests) the shared unbound one on real threads.
 * It holds no {@code Jobs} itself.
 */
final class CurrentJobs {

    private CurrentJobs() {
    }

    static Jobs get() {
        return WatchtowerRuntimeState.jobsOf(ModRuntime.state());
    }
}
