package dev.mcstatus.watchtower.core.auth;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class AccountCapabilitiesTest {

    @Test
    void secondCapabilitySurvivesNormalize() {
        List<String> saved = AccountCapabilities.normalize(List.of(
                " mods.disable ", "not.a.real.one", "mods.mutate"));
        assertEquals(List.of("mods.disable", "mods.mutate"), saved);
        DashboardAuthRecord admin = new DashboardAuthRecord();
        admin.role = AccountRole.ADMIN.wire();
        admin.capabilities = saved;
        assertTrue(AccountCapabilities.canDisableMods(admin));
        assertFalse(AccountCapabilities.canEditConfigs(admin));
        DashboardAuthRecord owner = new DashboardAuthRecord();
        owner.role = AccountRole.OWNER.wire();
        assertTrue(AccountCapabilities.canEditConfigs(owner));
    }
}
