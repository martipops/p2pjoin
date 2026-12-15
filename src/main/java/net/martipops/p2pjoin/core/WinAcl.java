package net.martipops.p2pjoin.core;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.OpenOption;
import java.nio.file.Path;
import java.nio.file.attribute.AclEntry;
import java.nio.file.attribute.AclEntryFlag;
import java.nio.file.attribute.AclEntryPermission;
import java.nio.file.attribute.AclEntryType;
import java.nio.file.attribute.AclFileAttributeView;
import java.nio.file.attribute.FileAttribute;
import java.nio.file.attribute.UserPrincipal;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;
import java.util.Set;

/**
 * Windows ACL checks for the helper's run folder and file. The decision ({@link #untrustedWriters})
 * is a plain function of the ACL, so it is tested on any OS.
 */
final class WinAcl {
    /**
     * Rights that let a principal change what runs: write or append data (for a folder: add files
     * or subfolders, e.g. a planted DLL), change attributes, delete, delete children, change the
     * ACL or the owner.
     */
    static final Set<AclEntryPermission> WRITE_LIKE = EnumSet.of(
            AclEntryPermission.WRITE_DATA, AclEntryPermission.APPEND_DATA, AclEntryPermission.WRITE_NAMED_ATTRS,
            AclEntryPermission.WRITE_ATTRIBUTES, AclEntryPermission.DELETE, AclEntryPermission.DELETE_CHILD,
            AclEntryPermission.WRITE_ACL, AclEntryPermission.WRITE_OWNER);

    private WinAcl() {}

    /**
     * Names of principals other than {@code me} that an ALLOW entry grants any write-like right.
     * Inherit-only entries count too: they would apply to anything created inside. Deny entries are
     * ignored (they can only take rights away).
     */
    static List<String> untrustedWriters(List<AclEntry> acl, UserPrincipal me) {
        List<String> out = new ArrayList<>();
        for (AclEntry e : acl) {
            if (e.type() != AclEntryType.ALLOW || e.principal().equals(me)) {
                continue;
            }
            Set<AclEntryPermission> granted = EnumSet.noneOf(AclEntryPermission.class);
            granted.addAll(e.permissions());
            granted.retainAll(WRITE_LIKE);
            if (!granted.isEmpty()) {
                out.add(e.principal().getName() + " " + granted);
            }
        }
        return out;
    }

    /** Full control for {@code me} only; for a folder, inherited by what is created inside. */
    static List<AclEntry> ownerOnly(UserPrincipal me, boolean folder) {
        AclEntry.Builder b = AclEntry.newBuilder()
                .setType(AclEntryType.ALLOW)
                .setPrincipal(me)
                .setPermissions(EnumSet.allOf(AclEntryPermission.class));
        if (folder) {
            b.setFlags(EnumSet.of(AclEntryFlag.FILE_INHERIT, AclEntryFlag.DIRECTORY_INHERIT));
        }
        return List.of(b.build());
    }

    /** The ACL as a creation attribute, so the object never exists with a looser one. */
    static FileAttribute<List<AclEntry>> attribute(List<AclEntry> acl) {
        return new FileAttribute<>() {
            @Override
            public String name() {
                return "acl:acl";
            }

            @Override
            public List<AclEntry> value() {
                return acl;
            }
        };
    }

    /**
     * The account this JVM runs as, from the OS (not from any file's owner): {@code USERDOMAIN\\user}.
     * Fails closed if it can't be looked up.
     */
    static UserPrincipal jvmPrincipal() throws IOException {
        String user = System.getProperty("user.name");
        String domain = System.getenv("USERDOMAIN");
        String name = domain != null && !domain.isBlank() ? domain + "\\" + user : user;
        try {
            return java.nio.file.FileSystems.getDefault().getUserPrincipalLookupService().lookupPrincipalByName(name);
        } catch (IOException | UnsupportedOperationException e) {
            throw new IOException("cannot tell which Windows account this is (" + name + "); not running the helper", e);
        }
    }

    /** Owned by {@code me}, and nobody else may write, delete or re-permission it. */
    static void requireOwnerOnly(Path p, UserPrincipal me) throws IOException {
        AclFileAttributeView view = Files.getFileAttributeView(p, AclFileAttributeView.class, LinkOption.NOFOLLOW_LINKS);
        if (view == null) {
            throw new IOException("cannot read the permissions of " + p);
        }
        UserPrincipal owner = view.getOwner();
        if (!owner.equals(me)) {
            throw new IOException(p + " is owned by " + owner.getName() + ", not " + me.getName());
        }
        List<String> others = untrustedWriters(view.getAcl(), me);
        if (!others.isEmpty()) {
            throw new IOException(p + " can be changed by other accounts: " + String.join("; ", others));
        }
    }

    /**
     * Open options that stop anyone else writing, deleting or renaming the file while we hold it.
     * Windows also refuses to rename a folder that contains a file open this way, so the path stays
     * bound to the bytes we hashed until the process has started from it.
     */
    @SuppressWarnings({"unchecked", "rawtypes"})
    static Set<OpenOption> lockAgainstChange() throws IOException {
        try {
            Class c = Class.forName("com.sun.nio.file.ExtendedOpenOption");
            return Set.of((OpenOption) Enum.valueOf(c, "NOSHARE_WRITE"), (OpenOption) Enum.valueOf(c, "NOSHARE_DELETE"));
        } catch (ReflectiveOperationException | IllegalArgumentException | LinkageError e) {
            throw new IOException("this Java can't lock the helper file against changes; not running it", e);
        }
    }
}
