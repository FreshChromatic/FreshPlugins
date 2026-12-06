package github.freshchromatic.chunkrevive.integration.protection;

import github.freshchromatic.chunkrevive.config.PluginConfig;
import github.freshchromatic.chunkrevive.integration.residence.ResidenceIntegration;
import github.freshchromatic.freshlib.util.Logging;
import org.bukkit.Bukkit;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Supplier;

public final class ProtectionIntegrationLoader {

    private ProtectionIntegrationLoader() {
    }

    public static ProtectionIntegration load(Supplier<PluginConfig.LandProtection> config) {
        List<ProtectionIntegration> integrations = new ArrayList<>();
        List<String> disabledProviders = new ArrayList<>();
        add(integrations, disabledProviders, config.get(), "Residence", "residence", () -> new ResidenceIntegration());
        add(integrations, disabledProviders, config.get(), "GriefPrevention", "griefprevention",
            () -> new GriefPreventionProtection());
        add(integrations, disabledProviders, config.get(), "GriefDefender", "griefdefender",
            () -> new GriefDefenderProtection());
        add(integrations, disabledProviders, config.get(), "Towny", "towny", () -> new TownyProtection());
        add(integrations, disabledProviders, config.get(), "WorldGuard", "worldguard", () -> new WorldGuardProtection());
        add(integrations, disabledProviders, config.get(), "Dominion", "dominion", () -> new DominionProtection());
        add(integrations, disabledProviders, config.get(), "Homestead", "homestead", () -> new HomesteadProtection());
        add(integrations, disabledProviders, config.get(), "CCP", "ccp", () -> new ChunkClaimProtection());
        add(integrations, disabledProviders, config.get(), "LandClaimPlugin", "landclaimplugin",
            () -> new LandClaimProtection());
        add(integrations, disabledProviders, config.get(), "Bonfire", "bonfire", () -> new BonfireProtection(
            Bukkit.getPluginManager().getPlugin("Bonfire")));
        return new CombinedProtectionIntegration(integrations, config, disabledProviders);
    }

    private static void add(List<ProtectionIntegration> integrations, List<String> disabledProviders,
        PluginConfig.LandProtection config, String pluginName, String id, Supplier<ProtectionIntegration> factory) {
        var plugins = Bukkit.getPluginManager();
        if (!plugins.isPluginEnabled(pluginName)) {
            if (plugins.getPlugin(pluginName) != null) {
                Logging.logger().warning("Land protection plugin is installed but not enabled, so its claims are not "
                    + "protected: " + pluginName);
            }
            return;
        }
        if (!config.providers.byId(id).enabled) {
            Logging.logger().warning("Land protection integration disabled by configuration: " + pluginName);
            disabledProviders.add(pluginName);
            return;
        }
        integrations.add(new GuardedProtectionIntegration(plugins.getPlugin(pluginName), factory.get()));
        Logging.logger().info("Land protection integration enabled: " + pluginName);
    }
}
