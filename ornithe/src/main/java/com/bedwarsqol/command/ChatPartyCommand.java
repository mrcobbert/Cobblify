package com.bedwarsqol.command;

import com.bedwarsqol.BedwarsQol;
import com.bedwarsqol.feature.ChatRelay;
import com.bedwarsqol.feature.ModChat;
import com.bedwarsqol.feature.chat.ChatProtocol;
import net.minecraft.command.CommandBase;
import net.minecraft.command.ICommandSender;
import net.minecraft.util.BlockPos;
import net.minecraft.util.ChatComponentText;

import java.util.Collections;
import java.util.List;

/**
 * {@code /cp <message>}: Cobblify Party Chat (TASK C7). {@code /cp} alone locks typed chat to the channel, or leaves
 * it ({@code ChatChannelLock}). A client command, so the line is consumed before
 * {@code EntityPlayerSP.sendChatMessage} and never reaches Hypixel, sent or not: offline, with Party Chat off, or on
 * any failure it answers with a line of its own. The own message echoes when the relay acks it.
 */
public class ChatPartyCommand extends CommandBase {


    @Override
    public String getCommandName() {
        return "cp";
    }

    @Override
    public String getCommandUsage(ICommandSender sender) {
        return "/cp [message]";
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
        say(sender, ChatProtocol.Channel.PARTY, args);
    }

    /** Shared by {@code /cp} and {@code /cg}: never throws, never lets the line through. */
    static void say(ICommandSender sender, ChatProtocol.Channel channel, String[] args) {
        try {
            String text = args == null ? "" : String.join(" ", args).trim();
            List<String> lines;
            boolean on = BedwarsQol.config == null ? channel == ChatProtocol.Channel.PARTY
                    : channel == ChatProtocol.Channel.GLOBAL ? BedwarsQol.config.chatGlobal
                    : BedwarsQol.config.chatParty;
            if (text.isEmpty()) {
                // No message: lock typed chat to this channel, or leave it (like Hypixel's /chat p).
                lines = Collections.singletonList(ChatRelay.get().toggleChannel(channel, on));
            } else {
                lines = ChatRelay.get().say(channel, text, on);
            }
            for (String line : lines) {
                sender.addChatMessage(ModChat.mark(new ChatComponentText(line)));
            }
        } catch (Throwable t) {
            try {
                sender.addChatMessage(ModChat.mark(new ChatComponentText("§cNot sent.")));
            } catch (Throwable ignored) {
                // nothing more to do; the line is still consumed
            }
        }
    }
}
