package net.martipops.p2pjoin.core;

import static org.junit.jupiter.api.Assertions.*;

import java.nio.file.attribute.AclEntry;
import java.nio.file.attribute.AclEntryFlag;
import java.nio.file.attribute.AclEntryPermission;
import java.nio.file.attribute.AclEntryType;
import java.nio.file.attribute.UserPrincipal;
import java.util.EnumSet;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;

/** P1 (Windows): which ACLs on the helper's run folder and file are refused. Pure logic, runs anywhere. */
class WinAclTest {
    record P(String getName) implements UserPrincipal {}

    static final P ME = new P("PC\\friend");
    static final P OTHER = new P("PC\\guest");
    static final P EVERYONE = new P("Everyone");

    static AclEntry allow(UserPrincipal who, Set<AclEntryPermission> perms, AclEntryFlag... flags) {
        AclEntry.Builder b = AclEntry.newBuilder().setType(AclEntryType.ALLOW).setPrincipal(who).setPermissions(perms);
        if (flags.length > 0) {
            b.setFlags(flags);
        }
        return b.build();
    }

    static final Set<AclEntryPermission> READ_EXEC = EnumSet.of(AclEntryPermission.READ_DATA, AclEntryPermission.EXECUTE,
            AclEntryPermission.READ_ATTRIBUTES, AclEntryPermission.READ_ACL, AclEntryPermission.SYNCHRONIZE);

    @Test
    void ownerOnlyIsAccepted() {
        assertEquals(List.of(), WinAcl.untrustedWriters(WinAcl.ownerOnly(ME, true), ME));
        assertEquals(List.of(), WinAcl.untrustedWriters(WinAcl.ownerOnly(ME, false), ME));
    }

    @Test
    void othersMayReadAndRunButNothingMore() {
        assertEquals(List.of(), WinAcl.untrustedWriters(List.of(allow(ME, EnumSet.allOf(AclEntryPermission.class)), allow(EVERYONE, READ_EXEC)), ME));
    }

    @Test
    void everyWriteLikeRightOfAnotherAccountIsRefused() {
        for (AclEntryPermission p : WinAcl.WRITE_LIKE) {
            List<String> bad = WinAcl.untrustedWriters(List.of(allow(OTHER, EnumSet.of(p))), ME);
            assertEquals(1, bad.size(), p + " should be refused");
            assertTrue(bad.get(0).contains("guest"));
        }
    }

    @Test
    void addFileOnTheFolderIsRefused() {
        // ADD_FILE is WRITE_DATA on a folder: another account could plant a DLL next to the helper.
        assertFalse(WinAcl.untrustedWriters(List.of(allow(OTHER, EnumSet.of(AclEntryPermission.ADD_FILE))), ME).isEmpty());
    }

    @Test
    void deleteChildOnTheFolderIsRefused() {
        assertFalse(WinAcl.untrustedWriters(List.of(allow(EVERYONE, EnumSet.of(AclEntryPermission.DELETE_CHILD))), ME).isEmpty());
    }

    @Test
    void inheritOnlyGrantsCountToo() {
        AclEntry e = allow(OTHER, EnumSet.of(AclEntryPermission.WRITE_DATA), AclEntryFlag.INHERIT_ONLY, AclEntryFlag.FILE_INHERIT);
        assertFalse(WinAcl.untrustedWriters(List.of(e), ME).isEmpty());
    }

    @Test
    void denyEntriesNeverMakeItWorse() {
        AclEntry deny = AclEntry.newBuilder().setType(AclEntryType.DENY).setPrincipal(OTHER)
                .setPermissions(EnumSet.allOf(AclEntryPermission.class)).build();
        assertEquals(List.of(), WinAcl.untrustedWriters(List.of(deny, allow(ME, EnumSet.allOf(AclEntryPermission.class))), ME));
    }
}
