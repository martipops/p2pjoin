package net.martipops.p2pjoin.core;

import static org.junit.jupiter.api.Assertions.*;

import java.io.InputStream;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassVisitor;
import org.objectweb.asm.FieldVisitor;
import org.objectweb.asm.MethodVisitor;
import org.objectweb.asm.Opcodes;

/**
 * The vanilla places that would write a server address (so a join code) to disk or into a report, pinned
 * on this node's game jar: if one moves, the mixin that keeps the code out must move with it.
 */
class VanillaSecretSitesTest {
    record Site(String method, String desc, String detail) {}

    static List<Site> sites(String owner) throws Exception {
        List<Site> out = new ArrayList<>();
        try (InputStream in = VanillaSecretSitesTest.class.getClassLoader().getResourceAsStream(owner + ".class")) {
            assertNotNull(in, owner);
            new ClassReader(in).accept(new ClassVisitor(Opcodes.ASM9) {
                @Override
                public FieldVisitor visitField(int access, String name, String desc, String sig, Object value) {
                    out.add(new Site("<field>", desc, name));
                    return null;
                }

                @Override
                public MethodVisitor visitMethod(int access, String name, String desc, String sig, String[] ex) {
                    out.add(new Site(name, desc, "<declared>"));
                    return new MethodVisitor(Opcodes.ASM9) {
                        @Override
                        public void visitFieldInsn(int op, String o, String n, String d) {
                            out.add(new Site(name, desc, (op == Opcodes.PUTFIELD ? "put " : "get ") + o + "." + n));
                        }

                        @Override
                        public void visitMethodInsn(int op, String o, String n, String d, boolean itf) {
                            out.add(new Site(name, desc, "call " + o + "." + n + d));
                        }
                    };
                }
            }, 0);
        }
        return out;
    }

    static boolean has(List<Site> s, String method, String detail) {
        return s.stream().anyMatch(x -> x.method().equals(method) && x.detail().equals(detail));
    }

    @Test
    void quickPlayLogKeepsTheAddressInOneFieldThatLogReads() throws Exception {
        List<Site> q = sites("net/minecraft/client/quickplay/QuickPlayLog");
        assertTrue(q.stream().anyMatch(x -> x.method().equals("<field>") && x.detail().equals("worldData")),
                "QuickPlayLogMixin clears this field by name");
        assertTrue(q.stream().anyMatch(x -> x.method().equals("setWorldData")
                && x.desc().equals("(Lnet/minecraft/client/quickplay/QuickPlayLog$Type;Ljava/lang/String;Ljava/lang/String;)V")));
        assertTrue(has(q, "log", "get net/minecraft/client/quickplay/QuickPlayLog.worldData"), "log() writes only what it holds");
    }

    @Test
    void connectScreenHandsTheServerEntrysAddressToQuickPlay() throws Exception {
        List<Site> c = sites("net/minecraft/client/gui/screens/ConnectScreen");
        assertTrue(c.stream().anyMatch(x -> x.method().equals("startConnecting")
                && x.detail().startsWith("call net/minecraft/client/quickplay/QuickPlayLog.setWorldData")),
                "why Join by code's server entry never holds the code, and the mixin covers saved/direct joins");
    }

    @Test
    void directConnectionRemembersTheLastAddress() throws Exception {
        assertTrue(has(sites("net/minecraft/client/gui/screens/DirectJoinServerScreen"), "removed",
                "put net/minecraft/client/Options.lastMpIp"), "DirectJoinServerScreenMixin redirects this write");
    }

    @Test
    void reportsNameTheServerThroughOneFactory() throws Exception {
        assertTrue(sites("net/minecraft/client/multiplayer/chat/report/ReportEnvironment").stream().anyMatch(x ->
                x.method().equals("thirdParty") && x.desc().equals(
                        "(Ljava/lang/String;)Lnet/minecraft/client/multiplayer/chat/report/ReportEnvironment;")),
                "ReportEnvironmentMixin redacts its argument");
    }

    @Test
    void playerListJoinAndLeaveHooks() throws Exception {
        List<Site> p = sites("net/minecraft/server/players/PlayerList");
        assertTrue(p.stream().anyMatch(x -> x.method().equals("placeNewPlayer") && x.desc().equals(
                "(Lnet/minecraft/network/Connection;Lnet/minecraft/server/level/ServerPlayer;Lnet/minecraft/server/network/CommonListenerCookie;)V")));
        assertTrue(p.stream().anyMatch(x -> x.method().equals("remove") && x.desc().equals("(Lnet/minecraft/server/level/ServerPlayer;)V")));
    }
}
