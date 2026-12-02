package com.bedwarsqol.mixin;

import com.bedwarsqol.ornithe.ClientCommands;
import com.bedwarsqol.ornithe.ClientCompletion;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiChat;
import net.minecraft.client.gui.GuiScreen;
import net.minecraft.client.network.NetHandlerPlayClient;
import net.minecraft.network.Packet;
import net.minecraft.util.BlockPos;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.ModifyVariable;
import org.spongepowered.asm.mixin.injection.Redirect;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import java.util.List;

/**
 * Tab completion for client commands, as Forge's {@code GuiChat} patch did it: the completions are
 * computed when the request goes to the server and put in front of the server's answer when it
 * arrives.
 *
 * <p>A line of one of our commands with text after its name ({@code /cp rush blue, Ste}) never goes to the server on
 * Tab either (code review 2 I1): vanilla's one send in {@code sendAutocompleteRequest} is redirected through
 * {@link ClientCompletion#request}, which keeps that line off the queue and answers it from our completions and the
 * tab list. The answer reaches {@code onAutocompleteResponse} on the screen's next {@code updateScreen}, as a server
 * answer would arrive later; delivering it inside the request would re-enter {@code autocompletePlayerNames}, which is
 * still running. Vanilla still sets {@code waitingOnAutocomplete} after the redirected call, so the answer is taken.
 */
@Mixin(GuiChat.class)
public abstract class GuiChatCompletionMixin extends GuiScreen {

    @Unique private String[] bedwarsqol$latestCompletions;
    /** The answer to a request kept on the client, for the next {@code updateScreen}. */
    @Unique private String[] bedwarsqol$localAnswer;

    @Shadow public abstract void onAutocompleteResponse(String[] results);

    @Inject(method = "sendAutocompleteRequest", at = @At("HEAD"), require = 1)
    private void bedwarsqol$completeClientCommands(String leftOfCursor, String full, CallbackInfo ci) {
        bedwarsqol$latestCompletions = null;
        Minecraft mc = this.mc;
        if (leftOfCursor == null || leftOfCursor.isEmpty() || mc == null || mc.thePlayer == null) return;
        BlockPos pos = mc.thePlayer.getPosition();
        List<String> options = ClientCommands.complete(mc.thePlayer, leftOfCursor, pos);
        if (!options.isEmpty()) bedwarsqol$latestCompletions = options.toArray(new String[0]);
    }

    @Redirect(method = "sendAutocompleteRequest",
            at = @At(value = "INVOKE",
                    target = "Lnet/minecraft/client/network/NetHandlerPlayClient;addToSendQueue(Lnet/minecraft/network/Packet;)V"),
            require = 1)
    private void bedwarsqol$keepClientCommandLinesLocal(NetHandlerPlayClient queue, Packet<?> packet) {
        String[] local = ClientCompletion.request(packet, queue, bedwarsqol$latestCompletions);
        if (local != null) {
            bedwarsqol$latestCompletions = null; // already first in the local answer
            bedwarsqol$localAnswer = local;
        }
    }

    @Inject(method = "updateScreen", at = @At("HEAD"), require = 1)
    private void bedwarsqol$answerLocally(CallbackInfo ci) {
        String[] answer = bedwarsqol$localAnswer;
        if (answer == null) return;
        bedwarsqol$localAnswer = null;
        this.onAutocompleteResponse(answer);
    }

    @ModifyVariable(method = "onAutocompleteResponse", at = @At("HEAD"), argsOnly = true, require = 1)
    private String[] bedwarsqol$prependClientCompletions(String[] results) {
        String[] ours = bedwarsqol$latestCompletions;
        if (ours == null || ours.length == 0) return results;
        String[] server = results == null ? new String[0] : results;
        String[] merged = new String[ours.length + server.length];
        System.arraycopy(ours, 0, merged, 0, ours.length);
        System.arraycopy(server, 0, merged, ours.length, server.length);
        return merged;
    }
}
