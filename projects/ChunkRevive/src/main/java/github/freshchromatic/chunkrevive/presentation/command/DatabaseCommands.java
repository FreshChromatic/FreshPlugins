package github.freshchromatic.chunkrevive.presentation.command;

import github.freshchromatic.chunkrevive.bootstrap.ChunkRevivePlugin;
import github.freshchromatic.chunkrevive.config.Messages;
import github.freshchromatic.chunkrevive.infrastructure.persistence.CompactionService;
import github.freshchromatic.chunkrevive.infrastructure.persistence.PersistenceRepository.CompactionResult;
import github.freshchromatic.freshlib.command.Commander;
import github.freshchromatic.freshlib.util.Logging;
import net.kyori.adventure.text.Component;
import org.incendo.cloud.context.CommandContext;

final class DatabaseCommands {

    private static final String CONFIRMATION_KEY = "database-compact";
    private static final double BYTES_PER_MEGABYTE = 1024.0 * 1024.0;
    private static final int    LISTED_OBJECTS = 5;

    private final ChunkRevivePlugin   plugin;
    private final CompactionService   compaction;
    private final ConfirmationManager confirmationManager;
    private Messages                  messages;

    DatabaseCommands(ChunkRevivePlugin plugin, CompactionService compaction, ConfirmationManager confirmationManager,
        Messages messages) {
        this.plugin = plugin;
        this.compaction = compaction;
        this.confirmationManager = confirmationManager;
        this.messages = messages;
    }

    void setMessages(Messages messages) {
        this.messages = messages;
    }

    void compact(CommandContext<Commander> ctx, boolean confirmed) {
        var sender = ctx.sender();
        if (!compaction.supported()) {
            send(sender, "database-compact-unsupported");
            return;
        }
        int timeout = plugin.getPluginConfig().safety.confirmTimeoutSeconds;
        if (!confirmed) {
            confirmationManager.request(sender.commanderId(), CONFIRMATION_KEY, timeout);
            send(sender, "database-compact-confirm", timeout);
            return;
        }
        if (!confirmationManager.confirm(sender.commanderId(), CONFIRMATION_KEY)) {
            send(sender, "database-compact-no-pending");
            return;
        }
        send(sender, "database-compact-started");
        Thread.ofVirtual().name("cr-database-compact").start(() -> runCompaction(sender));
    }

    private void runCompaction(Commander sender) {
        try {
            compaction.compact().ifPresentOrElse(result -> report(sender, result),
                () -> send(sender, "database-compact-running"));
        } catch (RuntimeException failure) {
            Logging.logger().severe("Database compaction failed.", failure);
            send(sender, "database-compact-failed");
        }
    }

    private void report(Commander sender, CompactionResult result) {
        var before = result.before();
        send(sender, "database-compact-done", megabytes(before.fileBytes()), megabytes(result.bytesAfter()),
            megabytes(result.bytesReclaimed()));
        send(sender, "database-compact-free", megabytes(before.freeBytes()));
        before.objects()
            .stream()
            .limit(LISTED_OBJECTS)
            .forEach(object -> send(sender, "database-compact-object", object.name(), megabytes(object.bytes())));
    }

    private String megabytes(long bytes) {
        return "%.1f".formatted(bytes / BYTES_PER_MEGABYTE);
    }

    private void send(Commander sender, String key, Object... arguments) {
        CommandMessageRouter.send(plugin, sender, Component.text(messages.text(key, arguments)));
    }
}
