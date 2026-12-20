package dev.mcstatus.watchtower.core.collect;

import org.junit.jupiter.api.Test;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ModMutateJobTest {

    @Test
    void happyPathQueuedToDone() {
        ModMutateJob job = ModMutateJob.newSwap(
                "acc_1", "owner", "jei", "jei-1.0.jar",
                "proj", "ver", "abc", "fp1");
        assertEquals(ModMutateJob.STATE_QUEUED, job.state);
        assertTrue(job.transition(ModMutateJob.STATE_FETCHING));
        assertTrue(job.transition(ModMutateJob.STATE_VERIFYING));
        assertTrue(job.transition(ModMutateJob.STATE_BACKING_UP));
        assertTrue(job.transition(ModMutateJob.STATE_APPLYING));
        assertTrue(job.transition(ModMutateJob.STATE_DONE));
        assertTrue(job.isTerminal());
        assertFalse(job.transition(ModMutateJob.STATE_FETCHING));
    }

    @Test
    void failedFromFetching() {
        ModMutateJob job = ModMutateJob.newSwap(
                "acc_1", "owner", "jei", "jei-1.0.jar",
                "proj", "ver", "abc", "fp1");
        assertTrue(job.transition(ModMutateJob.STATE_FETCHING));
        assertTrue(job.transition(ModMutateJob.STATE_FAILED));
        assertEquals(ModMutateJob.STATE_FAILED, job.state);
        assertFalse(job.transition(ModMutateJob.STATE_VERIFYING));
    }

    @Test
    void cancelOnlyBeforeApplying() {
        ModMutateJob job = ModMutateJob.newSwap(
                "acc_1", "owner", "jei", "jei-1.0.jar",
                "proj", "ver", "abc", "fp1");
        assertTrue(job.canCancel());
        assertTrue(job.transition(ModMutateJob.STATE_FETCHING));
        assertTrue(job.canCancel());
        assertTrue(job.transition(ModMutateJob.STATE_VERIFYING));
        assertTrue(job.canCancel());
        assertTrue(job.transition(ModMutateJob.STATE_BACKING_UP));
        assertTrue(job.canCancel());
        assertTrue(job.transition(ModMutateJob.STATE_APPLYING));
        assertFalse(job.canCancel());
        assertFalse(job.transition(ModMutateJob.STATE_CANCELLED));
        assertEquals(ModMutateJob.STATE_APPLYING, job.state);
    }

    @Test
    void cancelFromQueued() {
        ModMutateJob job = ModMutateJob.newSwap(
                "acc_1", "owner", "jei", "jei-1.0.jar",
                "proj", "ver", "abc", null);
        assertTrue(job.transition(ModMutateJob.STATE_CANCELLED));
        assertEquals(ModMutateJob.STATE_CANCELLED, job.state);
    }

    @Test
    void jsonRoundTrip() {
        ModMutateJob job = ModMutateJob.newSwap(
                "acc_1", "ella", "jei", "jei-1.0.jar",
                "proj", "ver", "deadbeef", "fp");
        job.transition(ModMutateJob.STATE_FETCHING);
        ModMutateJob loaded = ModMutateJob.fromJson(job.toJson());
        assertEquals(job.id, loaded.id);
        assertEquals(ModMutateJob.STATE_FETCHING, loaded.state);
        assertEquals("jei", loaded.mod_id);
        assertEquals("ella", loaded.actor_name);
    }

    @Test
    void batchAndInstallFactories() {
        ModMutateJob.Step step = new ModMutateJob.Step();
        step.mod_id = "foo";
        step.version_id = "ver1";
        ModMutateJob batch = ModMutateJob.newBatchSwap(
                "a", "alice", java.util.List.of(step), "fp", true);
        assertEquals(ModMutateJob.KIND_BATCH_SWAP, batch.kind);
        assertEquals(Boolean.TRUE, batch.continue_on_failure);
        assertEquals("foo", batch.mod_id);
        assertEquals(1, batch.steps.size());

        ModMutateJob install = ModMutateJob.newInstall(
                "a", "alice", "bar", "proj", "ver2", "sha", null);
        assertEquals(ModMutateJob.KIND_INSTALL, install.kind);
        assertEquals("bar", install.mod_id);
        assertEquals("ver2", install.version_id);
    }

    @Test
    void checkingStateTransitionsAndRequirementsRoundTrip() {
        ModMutateJob job = ModMutateJob.newSwap(
                "acc_1", "owner", "supplementaries", "sup-3.1.10.jar",
                "proj", "ver", "abc", "fp1");
        assertTrue(job.transition(ModMutateJob.STATE_FETCHING));
        assertTrue(job.transition(ModMutateJob.STATE_VERIFYING));
        assertTrue(job.transition(ModMutateJob.STATE_CHECKING));
        assertTrue(job.canCancel());

        ModMutateJob.RequirementProblem prob = new ModMutateJob.RequirementProblem();
        prob.kind = "version_out_of_range";
        prob.source_mod_id = "supplementaries";
        prob.source_name = "Supplementaries";
        prob.source_version = "1.21.1-4.1.7";
        prob.target_mod_id = "moonlight";
        prob.target_name = "Moonlight Lib";
        prob.required_range = "[1.21.1-3.9.0,)";
        prob.installed_version = "1.21.1-3.8.2";
        prob.message = "Supplementaries 1.21.1-4.1.7 needs Moonlight Lib 1.21.1-3.9.0 or newer. You have 1.21.1-3.8.2.";
        job.requirements_problems = List.of(prob);

        ModMutateJob.SuggestedAddition add = new ModMutateJob.SuggestedAddition();
        add.mod_id = "moonlight";
        add.display_name = "Moonlight Lib";
        add.jar_basename = "moonlight-1.21.1-3.8.2.jar";
        add.current_version = "1.21.1-3.8.2";
        add.project_id = "proj_ml";
        add.version_id = "ver_ml_390";
        add.version_number = "1.21.1-3.9.0";
        add.impact_fingerprint = "fp_ml";
        add.needed_by = List.of("Supplementaries");
        job.suggested_additions = List.of(add);

        assertTrue(job.transition(ModMutateJob.STATE_BACKING_UP));
        assertTrue(job.transition(ModMutateJob.STATE_APPLYING));
        assertTrue(job.transition(ModMutateJob.STATE_DONE));

        ModMutateJob loaded = ModMutateJob.fromJson(job.toJson());
        assertEquals(1, loaded.requirements_problems.size());
        assertEquals("moonlight", loaded.requirements_problems.get(0).target_mod_id);
        assertEquals(1, loaded.suggested_additions.size());
        assertEquals("ver_ml_390", loaded.suggested_additions.get(0).version_id);
    }

    /** The runner writes state and error as a pair under update(); a snapshot must never show half of it. */
    @Test
    void snapshotIsNeverHalfWritten() throws Exception {
        ModMutateJob job = ModMutateJob.newSwap(
                "acc_1", "owner", "jei", "jei-1.0.jar", "proj", "ver", "abc", "fp1");
        job.update(j -> {
            j.state = ModMutateJob.STATE_APPLYING;
            j.error = null;
        });
        java.util.concurrent.atomic.AtomicBoolean done = new java.util.concurrent.atomic.AtomicBoolean();
        java.util.concurrent.atomic.AtomicReference<String> torn = new java.util.concurrent.atomic.AtomicReference<>();
        Thread writer = new Thread(() -> {
            for (int i = 0; i < 20_000; i++) {
                boolean fail = i % 2 == 0;
                job.update(j -> {
                    j.state = fail ? ModMutateJob.STATE_FAILED : ModMutateJob.STATE_APPLYING;
                    j.error = fail ? "boom" : null;
                });
            }
            done.set(true);
        });
        writer.start();
        for (int i = 0; i < 20_000 && torn.get() == null; i++) {
            ModMutateJob shot = job.snapshot();
            boolean failed = ModMutateJob.STATE_FAILED.equals(shot.state);
            if (failed != (shot.error != null)) {
                torn.set("state=" + shot.state + " error=" + shot.error);
            }
        }
        writer.join();
        assertTrue(done.get());
        assertEquals(null, torn.get(), "half-written snapshot");
    }

    @Test
    void snapshotIsIndependent() {
        ModMutateJob.Step step = new ModMutateJob.Step();
        step.mod_id = "foo";
        step.version_id = "ver1";
        ModMutateJob job = ModMutateJob.newBatchSwap("a", "alice", java.util.List.of(step), "fp", false);
        ModMutateJob shot = job.snapshot();
        shot.steps.get(0).state = ModMutateJob.STATE_FAILED;
        shot.steps.add(new ModMutateJob.Step());
        shot.state = ModMutateJob.STATE_FAILED;
        assertEquals(1, job.steps.size());
        assertEquals(ModMutateJob.STATE_QUEUED, job.state);
        assertTrue(!ModMutateJob.STATE_FAILED.equals(job.steps.get(0).state));
        assertEquals("foo", shot.mod_id);
    }

    @Test
    void updateKeepsTheTimestampMoving() throws Exception {
        ModMutateJob job = ModMutateJob.newSwap(
                "acc_1", "owner", "jei", "jei-1.0.jar", "proj", "ver", "abc", "fp1");
        String before = job.updated_at;
        Thread.sleep(5);
        job.update(j -> j.error = "x");
        assertEquals("x", job.error);
        assertTrue(job.updated_at != null && job.updated_at.compareTo(before) >= 0);
    }
}
