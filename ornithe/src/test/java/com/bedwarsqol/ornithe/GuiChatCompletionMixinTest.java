package com.bedwarsqol.ornithe;

import net.minecraft.client.gui.GuiChat;
import net.minecraft.client.network.NetHandlerPlayClient;
import net.minecraft.network.Packet;
import org.junit.Test;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.tree.AbstractInsnNode;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.MethodInsnNode;
import org.objectweb.asm.tree.MethodNode;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.Redirect;

import java.io.InputStream;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

/**
 * Code review 2 I1, at the call site: Tab in a {@code /cp} or {@code /cg} line must not send the text typed so far to
 * the server. Vanilla 1.8.9 (javap of the mapped {@code GuiChat}): Tab calls {@code autocompletePlayerNames}, which
 * calls {@code sendAutocompleteRequest(leftOfCursor, lastWord)}, whose only send is
 * {@code thePlayer.sendQueue.addToSendQueue(new C14PacketTabComplete(leftOfCursor, pos))}, followed by
 * {@code waitingOnAutocomplete = true}. {@code GuiChatCompletionMixin} redirects that one send through
 * {@link ClientCompletion#request}, which keeps a client command's line off the queue
 * ({@code ClientCompletionTest}), and hands the local answer to {@code onAutocompleteResponse} on the screen's next
 * {@code updateScreen}, the path a server answer takes (not inside the request: {@code autocompletePlayerNames} is
 * still running then).
 */
public class GuiChatCompletionMixinTest {

    private static final String MIXIN = "com.bedwarsqol.mixin.GuiChatCompletionMixin";
    private static final String SEND_TARGET =
            "Lnet/minecraft/client/network/NetHandlerPlayClient;addToSendQueue(Lnet/minecraft/network/Packet;)V";

    @Test
    public void theVanillaTargetsHaveTheShapesTheMixinNeeds() throws Exception {
        Method send = GuiChat.class.getDeclaredMethod("sendAutocompleteRequest", String.class, String.class);
        assertTrue(Modifier.isPrivate(send.getModifiers()));
        assertNotNull(GuiChat.class.getMethod("onAutocompleteResponse", String[].class));
        assertNotNull(GuiChat.class.getDeclaredMethod("updateScreen"));
        assertNotNull(NetHandlerPlayClient.class.getMethod("addToSendQueue", Packet.class));

        MethodNode vanilla = method(node(GuiChat.class.getName()), "sendAutocompleteRequest");
        assertEquals("one send in sendAutocompleteRequest, the tab-complete packet", 1,
                calls(vanilla, "net/minecraft/client/network/NetHandlerPlayClient", "addToSendQueue").size());
    }

    @Test
    public void theTabCompleteSendIsRedirectedThroughClientCompletion() throws Exception {
        Class<?> mixin = Class.forName(MIXIN);
        List<Method> found = new ArrayList<Method>();
        for (Method m : mixin.getDeclaredMethods()) {
            Redirect r = m.getAnnotation(Redirect.class);
            if (r == null) continue;
            for (String target : r.method()) {
                if (target.startsWith("sendAutocompleteRequest")) {
                    found.add(m);
                    At[] ats = r.at();
                    assertEquals(1, ats.length);
                    At at = ats[0];
                    assertEquals("INVOKE", at.value());
                    assertEquals(SEND_TARGET, at.target());
                    assertEquals("require = 1", 1, r.require());
                    assertEquals(2, m.getParameterTypes().length);
                    assertEquals(NetHandlerPlayClient.class, m.getParameterTypes()[0]);
                    assertEquals(Packet.class, m.getParameterTypes()[1]);
                }
            }
        }
        assertEquals("one redirect of the send in sendAutocompleteRequest", 1, found.size());
        MethodNode handler = method(node(MIXIN), found.get(0).getName());
        assertEquals("the handler decides through ClientCompletion.request", 1,
                calls(handler, "com/bedwarsqol/ornithe/ClientCompletion", "request").size());
        assertEquals("and never sends by itself", 0,
                calls(handler, "net/minecraft/client/network/NetHandlerPlayClient", "addToSendQueue").size());
    }

    @Test
    public void theLocalAnswerArrivesThroughOnAutocompleteResponseOnTheNextScreenTick() throws Exception {
        Class<?> mixin = Class.forName(MIXIN);
        List<Method> found = new ArrayList<Method>();
        for (Method m : mixin.getDeclaredMethods()) {
            Inject inject = m.getAnnotation(Inject.class);
            if (inject == null) continue;
            for (String target : inject.method()) {
                if (target.startsWith("updateScreen")) {
                    found.add(m);
                    assertEquals("HEAD", inject.at()[0].value());
                    assertEquals("require = 1", 1, inject.require());
                }
            }
        }
        assertEquals("one injector on updateScreen", 1, found.size());
        MethodNode handler = method(node(MIXIN), found.get(0).getName());
        assertEquals(1, calls(handler, "net/minecraft/client/gui/GuiChat", "onAutocompleteResponse").size()
                + calls(handler, MIXIN.replace('.', '/'), "onAutocompleteResponse").size());
    }

    // ------------------------------------------------------------------ bytecode

    private static ClassNode node(String className) throws Exception {
        InputStream in = GuiChatCompletionMixinTest.class.getClassLoader()
                .getResourceAsStream(className.replace('.', '/') + ".class");
        assertNotNull(className, in);
        ClassNode cn = new ClassNode();
        try {
            new ClassReader(in).accept(cn, 0);
        } finally {
            in.close();
        }
        return cn;
    }

    private static MethodNode method(ClassNode cn, String name) {
        MethodNode out = null;
        for (MethodNode mn : cn.methods) {
            if (mn.name.equals(name)) {
                assertTrue("one method named " + name, out == null);
                out = mn;
            }
        }
        assertNotNull(name, out);
        return out;
    }

    private static List<MethodInsnNode> calls(MethodNode mn, String owner, String name) {
        List<MethodInsnNode> out = new ArrayList<MethodInsnNode>();
        for (AbstractInsnNode insn = mn.instructions.getFirst(); insn != null; insn = insn.getNext()) {
            if (insn instanceof MethodInsnNode && insn.getOpcode() != Opcodes.INVOKEDYNAMIC) {
                MethodInsnNode call = (MethodInsnNode) insn;
                if (call.owner.equals(owner) && call.name.equals(name)) out.add(call);
            }
        }
        return out;
    }
}
