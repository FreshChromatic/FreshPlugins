package github.freshchromatic.chunkrevive.integration.protection;

import github.freshchromatic.chunkrevive.config.PluginConfig;
import github.freshchromatic.freshlib.util.Logging;
import org.bukkit.Bukkit;
import org.bukkit.plugin.PluginManager;
import org.junit.jupiter.api.Test;
import org.mockito.MockedStatic;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.when;

class ProtectionIntegrationLoaderTest {

    @Test
    void doesNotLoadOptionalIntegrationClassesWhenTheirPluginsAreAbsent() {
        PluginManager pluginManager = mock(PluginManager.class);
        when(pluginManager.isPluginEnabled(anyString())).thenReturn(false);

        try (MockedStatic<Bukkit> bukkit = mockStatic(Bukkit.class)) {
            bukkit.when(Bukkit::getPluginManager).thenReturn(pluginManager);

            ProtectionIntegration protection = ProtectionIntegrationLoader.load(PluginConfig.LandProtection::new);

            assertFalse(protection.landProtection().isEnabled());
            assertTrue(protection.landProtection().disabledProviders().isEmpty());
        }
    }

    @Test
    void reportsInstalledPluginsThatTheConfigurationSwitchedOff() {
        PluginManager pluginManager = mock(PluginManager.class);
        when(pluginManager.isPluginEnabled(anyString())).thenReturn(false);
        when(pluginManager.isPluginEnabled("Residence")).thenReturn(true);
        var config = new PluginConfig.LandProtection();
        config.providers.residence.enabled = false;

        try (MockedStatic<Bukkit> bukkit = mockStatic(Bukkit.class);
            MockedStatic<Logging> logging = mockStatic(Logging.class)) {
            bukkit.when(Bukkit::getPluginManager).thenReturn(pluginManager);
            logging.when(Logging::logger).thenReturn(mock(Logging.LoggerProxy.class));

            ProtectionIntegration protection = ProtectionIntegrationLoader.load(() -> config);

            assertFalse(protection.landProtection().isEnabled());
            assertEquals(List.of("Residence"), protection.landProtection().disabledProviders());
        }
    }
}
