package com.bedwarsqol.command;

import com.bedwarsqol.feature.chat.ChatProtocol;
import net.minecraft.command.CommandBase;
import net.minecraft.command.ICommandSender;
import net.minecraft.util.BlockPos;

import java.util.Collections;
import java.util.List;

/**
 * {@code /cg <message>}: Cobblify Global Chat (TASK C7, C8). Like {@code /cp} it is consumed before the server ever
 * sees it; with Global Chat off (the default) it says where to turn it on.
 */
public class ChatGlobalCommand extends CommandBase {

    public static final String USAGE = "§7Usage: /cg <message>";

    @Override
    public String getCommandName() {
        return "cg";
    }

    @Override
    public String getCommandUsage(ICommandSender sender) {
        return "/cg <message>";
    }

    @Override
    public List<String> getCommandAliases() {
        return Collections.emptyList();
    }

    @Override
    public int getRequiredPermissionLevel() {
        return 0;
    }

    @Override
    public boolean canCommandSenderUseCommand(ICommandSender sender) {
        return true;
    }

    @Override
    public List<String> addTabCompletionOptions(ICommandSender sender, String[] args, BlockPos pos) {
        return null;
    }

    @Override
    public void processCommand(ICommandSender sender, String[] args) {
        ChatPartyCommand.say(sender, ChatProtocol.Channel.GLOBAL, args, USAGE);
    }
}
