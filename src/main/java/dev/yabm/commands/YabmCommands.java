package dev.yabm.commands;

import com.mojang.brigadier.CommandDispatcher;
import dev.yabm.runtime.YabmRuntime;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.network.chat.Component;

import java.util.function.Consumer;

/**
 * Registers {@code /yabm help|link|unlink|backup now [--force]|status|reload}.
 * All real work is delegated to {@link YabmRuntime}; this class only maps
 * Brigadier sources to feedback.
 */
public final class YabmCommands {

    static final String HELP = "YABM commands: "
            + "/yabm link - sign in to OneDrive | "
            + "/yabm unlink - remove the saved token | "
            + "/yabm backup now [--force] - back up immediately | "
            + "/yabm status - config, last/next run, target, pending uploads | "
            + "/yabm reload - reload config/yabm.json | "
            + "/yabm help - this list";

    private YabmCommands() {
    }

    /** The help text, listing every subcommand. */
    public static String helpText() {
        return HELP;
    }

    public static void register(CommandDispatcher<CommandSourceStack> dispatcher, YabmRuntime runtime) {
        dispatcher.register(Commands.literal("yabm")
                .requires(Commands.hasPermission(Commands.LEVEL_ADMINS))
                .executes(ctx -> reply(ctx, HELP))
                .then(Commands.literal("help")
                        .executes(ctx -> reply(ctx, HELP)))
                .then(Commands.literal("link")
                        .executes(ctx -> reply(ctx, runtime.link(replyTo(ctx.getSource())))))
                .then(Commands.literal("unlink")
                        .executes(ctx -> reply(ctx, runtime.unlink())))
                .then(Commands.literal("backup")
                        .then(Commands.literal("now")
                                .executes(ctx -> reply(ctx, runtime.backupNow(false, replyTo(ctx.getSource()))))
                                .then(Commands.literal("--force")
                                        .executes(ctx -> reply(ctx,
                                                runtime.backupNow(true, replyTo(ctx.getSource())))))))
                .then(Commands.literal("status")
                        .executes(ctx -> reply(ctx, runtime.status())))
                .then(Commands.literal("reload")
                        .executes(ctx -> reply(ctx, runtime.reload()))));
    }

    private static Consumer<String> replyTo(CommandSourceStack source) {
        return message -> source.getServer().execute(
                () -> source.sendSuccess(() -> Component.literal("[YABM] " + message), false));
    }

    private static int reply(com.mojang.brigadier.context.CommandContext<CommandSourceStack> ctx,
                             String message) {
        ctx.getSource().sendSuccess(() -> Component.literal("[YABM] " + message), false);
        return 1;
    }
}
