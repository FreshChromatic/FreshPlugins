package github.freshchromatic.chunkrevive.presentation.command;

import github.freshchromatic.chunkrevive.bootstrap.ChunkRevivePlugin;
import github.freshchromatic.chunkrevive.config.Messages;
import github.freshchromatic.chunkrevive.presentation.display.AdminTuiBuilder;
import github.freshchromatic.freshlib.command.Commander;
import net.kyori.adventure.text.Component;

import java.util.function.IntSupplier;

final class UnprotectedOperationNotice {

    private UnprotectedOperationNotice() {
    }

    /** Returns true when the sender was warned and the operation must wait for a second confirmation. */
    static boolean warnedInstead(ChunkRevivePlugin plugin, ConfirmationManager confirmations, Messages messages,
        Commander sender, String key, IntSupplier timeoutSeconds, String confirmCommand) {
        if (!confirmations.landProtectionIncomplete()) {
            return false;
        }
        int timeout = timeoutSeconds.getAsInt();
        if (!confirmations.warnUnprotected(sender.commanderId(), key, timeout)) {
            return false;
        }
        String warning = confirmations.landProtectionMissing()
            ? messages.text("no-land-protection-confirm", timeout, confirmCommand)
            : messages.text("disabled-land-protection-confirm", timeout, confirmCommand, String.join(", ",
                confirmations.disabledLandProviders()));
        CommandMessageRouter.send(plugin, sender, Component.text(warning).color(AdminTuiBuilder.SEVERE));
        return true;
    }
}
