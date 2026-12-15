package net.martipops.p2pjoin.core;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.io.InputStream;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassVisitor;
import org.objectweb.asm.MethodVisitor;
import org.objectweb.asm.Opcodes;

/**
 * The address-redacting mixins inject at one logger call each; a mixin whose target is gone would
 * crash the client when the class loads. Each target method must hold exactly one such call.
 */
class VanillaLogSitesTest {
    private static int calls(String owner, String method, String loggerMethod, String desc) throws Exception {
        AtomicInteger n = new AtomicInteger();
        try (InputStream in = VanillaLogSitesTest.class.getClassLoader().getResourceAsStream(owner + ".class")) {
            new ClassReader(in).accept(new ClassVisitor(Opcodes.ASM9) {
                @Override
                public MethodVisitor visitMethod(int access, String name, String d, String sig, String[] ex) {
                    if (!name.equals(method)) {
                        return null;
                    }
                    return new MethodVisitor(Opcodes.ASM9) {
                        @Override
                        public void visitMethodInsn(int op, String o, String nm, String ds, boolean itf) {
                            if (o.equals("org/slf4j/Logger") && nm.equals(loggerMethod) && ds.equals(desc)) {
                                n.incrementAndGet();
                            }
                        }
                    };
                }
            }, 0);
        }
        return n.get();
    }

    private static final String TWO = "(Ljava/lang/String;Ljava/lang/Object;Ljava/lang/Object;)V";

    @Test
    void everyTargetedLoggerCallExistsOnce() throws Exception {
        assertEquals(1, calls("net/minecraft/client/gui/screens/ConnectScreen", "connect", "info", TWO));
        assertEquals(1, calls("net/minecraft/client/gui/screens/ConnectScreen$1", "run", "error",
                "(Ljava/lang/String;Ljava/lang/Object;)V"));
        assertEquals(1, calls("net/minecraft/client/multiplayer/ServerStatusPinger", "pingServer", "error", TWO));
        assertEquals(1, calls("net/minecraft/client/multiplayer/ServerStatusPinger", "onPingFailed", "error", TWO));
        assertEquals(1, calls("net/minecraft/client/multiplayer/resolver/ServerAddress", "parseString", "info", TWO));
        assertEquals(1, calls("net/minecraft/client/gui/screens/multiplayer/ServerSelectionList$OnlineServerEntry",
                "uploadServerIcon", "error", "(Ljava/lang/String;[Ljava/lang/Object;)V"));
    }
}
