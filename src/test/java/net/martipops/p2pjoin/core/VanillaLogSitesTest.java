package net.martipops.p2pjoin.core;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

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
        // Vanilla logs the exception on both loaders; NeoForge adds a line with the host (ConnectThreadLogMixin).
        assertEquals(1, calls("net/minecraft/client/gui/screens/ConnectScreen$1", "run", "error",
                "(Ljava/lang/String;Ljava/lang/Throwable;)V"));
        //? if neoforge {
        assertEquals(1, calls("net/minecraft/client/gui/screens/ConnectScreen$1", "run", "error",
                "(Ljava/lang/String;Ljava/lang/Object;)V"));
        //?}
        assertEquals(1, calls("net/minecraft/client/multiplayer/ServerStatusPinger", "pingServer", "error", TWO));
        assertEquals(1, calls("net/minecraft/client/multiplayer/ServerStatusPinger", "onPingFailed", "error", TWO));
        assertEquals(1, calls("net/minecraft/client/multiplayer/resolver/ServerAddress", "parseString", "info", TWO));
        assertEquals(1, calls("net/minecraft/client/gui/screens/multiplayer/ServerSelectionList$OnlineServerEntry",
                "uploadServerIcon", "error", "(Ljava/lang/String;[Ljava/lang/Object;)V"));
    }

    private static InputStream classBytes(String owner) {
        InputStream in = VanillaLogSitesTest.class.getClassLoader().getResourceAsStream(owner + ".class");
        if (in == null) {
            throw new AssertionError(owner + " is not on this node's classpath");
        }
        return in;
    }

    /** Every string constant a class loads (its ldc instructions), and the methods each one is in. */
    private static java.util.Map<String, java.util.Set<String>> strings(String owner) throws Exception {
        java.util.Map<String, java.util.Set<String>> out = new java.util.HashMap<>();
        try (InputStream in = classBytes(owner)) {
            new ClassReader(in).accept(new ClassVisitor(Opcodes.ASM9) {
                @Override
                public MethodVisitor visitMethod(int access, String name, String d, String sig, String[] ex) {
                    return new MethodVisitor(Opcodes.ASM9) {
                        @Override
                        public void visitLdcInsn(Object value) {
                            if (value instanceof String str) {
                                out.computeIfAbsent(str, k -> new java.util.HashSet<>()).add(name);
                            }
                        }
                    };
                }
            }, 0);
        }
        return out;
    }

    /** Calls of owner.method in the given method of a class. */
    private static int callsTo(String inOwner, String inMethod, String owner, String method, String desc) throws Exception {
        AtomicInteger n = new AtomicInteger();
        try (InputStream in = classBytes(inOwner)) {
            new ClassReader(in).accept(new ClassVisitor(Opcodes.ASM9) {
                @Override
                public MethodVisitor visitMethod(int access, String name, String d, String sig, String[] ex) {
                    if (!name.equals(inMethod)) {
                        return null;
                    }
                    return new MethodVisitor(Opcodes.ASM9) {
                        @Override
                        public void visitMethodInsn(int op, String o, String nm, String ds, boolean itf) {
                            if (o.equals(owner) && nm.equals(method) && ds.equals(desc)) {
                                n.incrementAndGet();
                            }
                        }
                    };
                }
            }, 0);
        }
        return n.get();
    }

    /**
     * The Open to P2P button finds its place by these keys (Open to LAN up to 26.1.2, World Options from 26.3):
     * each must be a button label this node's pause menu builds, or the button silently never appears.
     */
    @Test
    void thePauseMenuHasTheButtonsOpenToP2PSitsBeside() throws Exception {
        var pause = strings("net/minecraft/client/gui/screens/PauseScreen");
        for (String key : PauseAnchor.KEYS) {
            assertTrue(pause.containsKey(key), key + " is not a label of this node's pause menu: " + pause.keySet());
        }
    }

    //? if >=26.3 {
    /*/^*
     * 26.3+: World Options' multiplayer setting (Off, or a new port or scope) goes through
     * IntegratedServer.unpublishServer, which IntegratedServerUnpublishMixin hooks to close the tunnel.
     ^/
    @Test
    void worldOptionsUnpublishesThroughTheHookedMethod() throws Exception {
        assertTrue(callsTo("net/minecraft/client/gui/screens/WorldOptionsScreen", "changeMultiplayerScope",
                "net/minecraft/client/server/IntegratedServer", "unpublishServer", "()Z") >= 1);
        assertTrue(callsTo("net/minecraft/client/server/IntegratedServer", "unpublishServer",
                "net/minecraft/server/network/ServerConnectionListener", "stopTcpServerListener", "()V") == 1,
                "unpublishServer is what stops the listener");
    }
    *///?}
}
