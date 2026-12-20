package dev.mcstatus.watchtower;

import com.google.gson.JsonObject;
import dev.mcstatus.watchtower.runtime.ModRuntime;
import dev.mcstatus.watchtower.runtime.Owner;
import dev.mcstatus.watchtower.runtime.SingleFlight;

import java.util.concurrent.Callable;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Starts a world single-flight run and keeps the "running" / "busy" status line the mods-deep and activity-gap
 * schedulers have always shown. A run Jobs refuses (stopped world, no thread) leaves the line as it was.
 */
final class LaunchStatus {

    private LaunchStatus() {
    }

    static void start(AtomicReference<JsonObject> lastStatus, String job, String trigger, Callable<Void> work,
                      String what) {
        SingleFlight<Void> flight;
        try {
            flight = CurrentJobs.get().singleFlight(job, Owner.WORLD);
        } catch (RuntimeException refused) {
            ModRuntime.logger().debug("{} run not started: {}", what, refused.toString());
            return;
        }
        if (flight.isRunning()) {
            lastStatus.set(line("busy", trigger));
            return;
        }
        JsonObject previous = lastStatus.get();
        JsonObject starting = line("running", trigger);
        lastStatus.set(starting);
        SingleFlight.Start<Void> start;
        try {
            start = flight.start(work);
        } catch (RuntimeException refused) {
            lastStatus.compareAndSet(starting, previous);
            ModRuntime.logger().debug("{} run not started: {}", what, refused.toString());
            return;
        }
        if (start instanceof SingleFlight.AlreadyRunning) {
            lastStatus.compareAndSet(starting, line("busy", trigger));
        }
    }

    private static JsonObject line(String status, String trigger) {
        JsonObject o = new JsonObject();
        o.addProperty("status", status);
        o.addProperty("trigger", trigger);
        return o;
    }
}
