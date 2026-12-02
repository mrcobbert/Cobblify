package com.bedwarsqol.ornithe;

import com.bedwarsqol.feature.chat.ChatProtocol;
import com.mojang.authlib.GameProfile;
import net.minecraft.client.network.NetHandlerPlayClient;
import net.minecraft.client.network.NetworkPlayerInfo;
import net.minecraft.network.Packet;
import net.minecraft.network.play.client.C14PacketTabComplete;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.function.Consumer;
import java.util.function.Supplier;

/**
 * The tab-complete request of the chat screen, for {@code GuiChatCompletionMixin} (code review 2 I1). Vanilla sends
 * the text left of the cursor to the server as {@code C14PacketTabComplete} on every Tab. For a line of one of our
 * client commands ({@link ClientCommands#staysLocal}: {@code /cp}, {@code /cg}, {@code /cobblify} and its aliases,
 * with text after the name) that would hand the server a message, token or key it never gets on Enter, so the request
 * is not sent and the line is answered here: the command's own completions, then the names in the tab list that start
 * with the word being completed, as the server answers a player name. Every other request is sent unchanged.
 */
public final class ClientCompletion {

    private ClientCompletion() {
    }

    /** {@link #request(Packet, Consumer, String[], Supplier)} on the play connection: its send queue and tab list. */
    public static String[] request(Packet<?> packet, NetHandlerPlayClient queue, String[] ours) {
        return request(packet, queue::addToSendQueue, ours, () -> tabNames(queue.getPlayerInfoMap()));
    }

    /**
     * Sends {@code packet} through {@code queue}, unless it is the tab-complete request of a line that stays local.
     *
     * @param ours     the client commands' completions computed for this request, or null
     * @param tabNames the names in the tab list; read only for a line that stays local
     * @return null when the request was sent (its answer comes from the server); else the local answer, possibly
     *         empty, for the chat screen's {@code onAutocompleteResponse}
     */
    public static String[] request(Packet<?> packet, Consumer<Packet<?>> queue, String[] ours,
                                   Supplier<? extends Collection<String>> tabNames) {
        String line = packet instanceof C14PacketTabComplete ? ((C14PacketTabComplete) packet).getMessage() : null;
        if (!ClientCommands.staysLocal(line)) {
            queue.accept(packet);
            return null;
        }
        Set<String> out = new LinkedHashSet<String>();
        if (ours != null) {
            Collections.addAll(out, ours);
        }
        out.addAll(matching(lastWord(line), tabNames.get()));
        return out.toArray(new String[0]);
    }

    /** The profile names in the tab list that are valid Minecraft names, in tab-list order. */
    public static List<String> tabNames(Collection<NetworkPlayerInfo> infos) {
        if (infos == null) {
            return Collections.emptyList();
        }
        List<String> out = new ArrayList<String>();
        for (NetworkPlayerInfo info : infos) {
            GameProfile p = info == null ? null : info.getGameProfile();
            String name = p == null ? null : p.getName();
            if (ChatProtocol.validName(name)) {
                out.add(name);
            }
        }
        return out;
    }

    /** The word the cursor ends: after the last space, as the chat screen finds it. */
    static String lastWord(String line) {
        return line.substring(line.lastIndexOf(' ') + 1);
    }

    /** The valid names starting with {@code word} in any case, sorted case-insensitively, without duplicates. */
    static List<String> matching(String word, Collection<String> names) {
        if (names == null) {
            return Collections.emptyList();
        }
        String prefix = word.toLowerCase(Locale.ROOT);
        Set<String> found = new LinkedHashSet<String>();
        for (String n : names) {
            if (ChatProtocol.validName(n) && n.toLowerCase(Locale.ROOT).startsWith(prefix)) {
                found.add(n);
            }
        }
        List<String> out = new ArrayList<String>(found);
        Collections.sort(out, String.CASE_INSENSITIVE_ORDER);
        return out;
    }
}
