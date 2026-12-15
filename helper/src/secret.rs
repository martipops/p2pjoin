//! Private secret files (the server key and the access token).
//!
//! - Symlinks are refused, for the file and for its directory.
//! - On Unix, an existing file is opened first (O_NOFOLLOW, O_NONBLOCK) and the checks run on the
//!   open file: a regular file, owned by us, no group/other bits. What we check is what we read.
//! - The directory must be ours and not writable by others, and so must every directory above it
//!   (or be root's; a world-writable one must be sticky, like /tmp). Otherwise another account could
//!   rename a parent and swap in its own key between runs.
//! - Creation is race-free: each starter writes a uniquely named temp file (create_new, 0600), then
//!   publishes it with a hard link, which fails if the target already exists. The loser of a race
//!   deletes its temp file and loads the winner's, so parallel first starts agree on one secret.
//! - Windows: secret files are not ACL-checked, so `serve` refuses to run there (see serve.rs).

use std::{
    fs,
    io::Write,
    path::{Path, PathBuf},
};

use anyhow::{Context, Result, bail};

/// Load the secret at `path`, or create it with `generate()` if it does not exist.
pub fn load_or_create(path: &Path, len: usize, generate: impl Fn() -> Vec<u8>) -> Result<Vec<u8>> {
    let dir = path.parent().filter(|p| !p.as_os_str().is_empty()).unwrap_or(Path::new("."));
    ensure_private_dir(dir)?;
    loop {
        match read_existing(path, len)? {
            Some(bytes) => return Ok(bytes),
            None => {
                let bytes = generate();
                if bytes.len() != len {
                    bail!("generated secret has the wrong length");
                }
                if publish_new(path, &bytes)? {
                    return Ok(bytes);
                }
                // Someone else published first: loop and load theirs.
            }
        }
    }
}

/// Create `dir` (0700 on Unix) if missing; refuse a symlink or a directory others can write.
pub fn ensure_private_dir(dir: &Path) -> Result<()> {
    match fs::symlink_metadata(dir) {
        Ok(m) if m.file_type().is_symlink() => bail!("{} is a symlink; refusing to use it", dir.display()),
        Ok(m) if !m.is_dir() => bail!("{} is not a directory", dir.display()),
        Ok(m) => {
            check_dir_perms(dir, &m)?;
            check_ancestors(dir)
        }
        Err(e) if e.kind() == std::io::ErrorKind::NotFound => {
            create_dir_private(dir)?;
            let m = fs::symlink_metadata(dir)?;
            check_dir_perms(dir, &m)?;
            check_ancestors(dir)
        }
        Err(e) => Err(e).with_context(|| format!("checking {}", dir.display())),
    }
}

fn read_existing(path: &Path, len: usize) -> Result<Option<Vec<u8>>> {
    use std::io::Read;
    let f = match open_nofollow(path) {
        Ok(f) => f,
        Err(e) if e.kind() == std::io::ErrorKind::NotFound => return Ok(None),
        Err(e) if is_symlink_error(&e) => bail!("{} is a symlink; refusing to use it", path.display()),
        Err(e) => return Err(e).with_context(|| format!("opening {}", path.display())),
    };
    // Checks on the open file, not the name: nothing can be swapped in between.
    let meta = f.metadata()?;
    if !meta.is_file() {
        bail!("{} is not a regular file", path.display());
    }
    check_file_perms(path, &meta)?;
    let mut bytes = Vec::with_capacity(len);
    f.take(len as u64 + 1).read_to_end(&mut bytes)?;
    if bytes.len() != len {
        bail!("{} must be {len} bytes, found {}", path.display(), bytes.len());
    }
    Ok(Some(bytes))
}

/// Write a temp file and hard-link it into place. Returns false if `path` already existed.
fn publish_new(path: &Path, bytes: &[u8]) -> Result<bool> {
    let tmp = unique_temp(path);
    {
        let mut f = open_new_private(&tmp).with_context(|| format!("creating {}", tmp.display()))?;
        f.write_all(bytes)?;
        f.sync_all()?;
    }
    let linked = fs::hard_link(&tmp, path);
    let _ = fs::remove_file(&tmp);
    match linked {
        Ok(()) => Ok(true),
        Err(e) if e.kind() == std::io::ErrorKind::AlreadyExists => Ok(false),
        Err(e) => Err(e).with_context(|| format!("publishing {}", path.display())),
    }
}

fn unique_temp(path: &Path) -> PathBuf {
    let mut rnd = [0u8; 8];
    getrandom(&mut rnd);
    let name = format!(
        ".{}.{}.{}.tmp",
        path.file_name().map(|n| n.to_string_lossy().into_owned()).unwrap_or_default(),
        std::process::id(),
        data_encoding::HEXLOWER.encode(&rnd)
    );
    path.with_file_name(name)
}

/// Random bytes for secrets.
pub fn getrandom(buf: &mut [u8]) {
    getrandom::fill(buf).expect("the OS random number generator failed");
}

#[cfg(unix)]
mod plat {
    use super::*;
    use std::os::unix::fs::{DirBuilderExt, MetadataExt, OpenOptionsExt};

    pub fn create_dir_private(dir: &Path) -> Result<()> {
        fs::DirBuilder::new().recursive(true).mode(0o700).create(dir).with_context(|| format!("creating {}", dir.display()))
    }

    pub fn check_dir_perms(dir: &Path, m: &fs::Metadata) -> Result<()> {
        let uid = unsafe { libc::geteuid() };
        if m.uid() != uid {
            bail!("{} is owned by uid {}, not us ({uid})", dir.display(), m.uid());
        }
        if m.mode() & 0o022 != 0 {
            bail!("{} is writable by group or others (mode {:o}); run chmod 700 on it", dir.display(), m.mode() & 0o777);
        }
        Ok(())
    }

    pub fn check_file_perms(path: &Path, m: &fs::Metadata) -> Result<()> {
        let uid = unsafe { libc::geteuid() };
        if m.uid() != uid {
            bail!("{} is owned by uid {}, not us ({uid})", path.display(), m.uid());
        }
        if m.mode() & 0o077 != 0 {
            bail!("{} is readable or writable by others (mode {:o}); run chmod 600 on it", path.display(), m.mode() & 0o777);
        }
        Ok(())
    }

    pub fn open_new_private(path: &Path) -> std::io::Result<fs::File> {
        fs::OpenOptions::new().write(true).create_new(true).mode(0o600).custom_flags(libc::O_NOFOLLOW).open(path)
    }

    /// O_NONBLOCK so a FIFO planted at the path cannot hang us; it then fails the regular-file check.
    pub fn open_nofollow(path: &Path) -> std::io::Result<fs::File> {
        fs::OpenOptions::new().read(true).custom_flags(libc::O_NOFOLLOW | libc::O_NONBLOCK).open(path)
    }

    pub fn is_symlink_error(e: &std::io::Error) -> bool {
        e.raw_os_error() == Some(libc::ELOOP)
    }

    /// Walk `dir` as written, from `/`, never following a link (no canonicalize first). A symlink
    /// on the way is refused unless root owns it and its root-owned folder that others can't write
    /// (e.g. `/home -> var/home`), since only root can change those. Every directory above `dir`
    /// must be ours or root's, and not writable by group/others unless sticky (then others can't
    /// rename or delete our entries in it).
    pub fn check_ancestors(dir: &Path) -> Result<()> {
        let uid = unsafe { libc::geteuid() };
        let abs = std::path::absolute(dir).with_context(|| format!("resolving {}", dir.display()))?;
        let mut walked = PathBuf::new();
        let mut parent_meta: Option<fs::Metadata> = None;
        for comp in abs.components() {
            walked.push(comp);
            let m = fs::symlink_metadata(&walked).with_context(|| format!("checking {}", walked.display()))?;
            if m.file_type().is_symlink() {
                let system_link = m.uid() == 0
                    && parent_meta.as_ref().is_some_and(|p| p.uid() == 0 && p.mode() & 0o022 == 0);
                if !system_link {
                    bail!("{} is a symlink on the way to the key folder; use the real folder", walked.display());
                }
                // Root's own link: continue through what it points to.
                parent_meta = Some(fs::metadata(&walked)?);
                continue;
            }
            if walked != abs {
                if m.uid() != uid && m.uid() != 0 {
                    bail!("{} (above the key folder) is owned by uid {}; keep the server's p2pjoin folder under folders only you or root own", walked.display(), m.uid());
                }
                if m.mode() & 0o022 != 0 && m.mode() & 0o1000 == 0 {
                    bail!("{} (above the key folder) is writable by others (mode {:o}); another account could swap the key", walked.display(), m.mode() & 0o7777);
                }
            }
            parent_meta = Some(m);
        }
        Ok(())
    }
}

#[cfg(not(unix))]
mod plat {
    use super::*;

    pub fn create_dir_private(dir: &Path) -> Result<()> {
        fs::create_dir_all(dir).with_context(|| format!("creating {}", dir.display()))
    }
    pub fn check_dir_perms(_: &Path, _: &fs::Metadata) -> Result<()> {
        Ok(())
    }
    pub fn check_file_perms(_: &Path, _: &fs::Metadata) -> Result<()> {
        Ok(())
    }
    pub fn open_new_private(path: &Path) -> std::io::Result<fs::File> {
        fs::OpenOptions::new().write(true).create_new(true).open(path)
    }
    pub fn open_nofollow(path: &Path) -> std::io::Result<fs::File> {
        fs::File::open(path)
    }
    pub fn is_symlink_error(_: &std::io::Error) -> bool {
        false
    }
    pub fn check_ancestors(_: &Path) -> Result<()> {
        Ok(())
    }
}

use plat::*;

#[cfg(all(test, unix))]
mod tests {
    use super::*;
    use std::os::unix::fs::PermissionsExt;

    fn tmpdir(name: &str) -> PathBuf {
        let mut r = [0u8; 6];
        getrandom(&mut r);
        let d = std::env::temp_dir().join(format!("p2pjoin-test-{name}-{}", data_encoding::HEXLOWER.encode(&r)));
        fs::DirBuilder::new().recursive(true).create(&d).unwrap();
        fs::set_permissions(&d, fs::Permissions::from_mode(0o700)).unwrap();
        d
    }

    fn fresh() -> Vec<u8> {
        let mut b = vec![0u8; 32];
        getrandom(&mut b);
        b
    }

    #[test]
    fn creates_private_file_and_reloads_it() {
        let d = tmpdir("create");
        let p = d.join("sub/server.key");
        let a = load_or_create(&p, 32, fresh).unwrap();
        let b = load_or_create(&p, 32, fresh).unwrap();
        assert_eq!(a, b);
        assert_eq!(fs::metadata(&p).unwrap().permissions().mode() & 0o777, 0o600);
        assert_eq!(fs::metadata(d.join("sub")).unwrap().permissions().mode() & 0o777, 0o700);
        // no temp files left behind
        assert_eq!(fs::read_dir(d.join("sub")).unwrap().count(), 1);
    }

    #[test]
    fn refuses_symlinked_file() {
        let d = tmpdir("symfile");
        let real = d.join("real");
        fs::write(&real, [7u8; 32]).unwrap();
        fs::set_permissions(&real, fs::Permissions::from_mode(0o600)).unwrap();
        std::os::unix::fs::symlink(&real, d.join("server.key")).unwrap();
        let err = load_or_create(&d.join("server.key"), 32, fresh).unwrap_err();
        assert!(format!("{err:#}").contains("symlink"), "{err:#}");
    }

    #[test]
    fn refuses_symlinked_dir() {
        let d = tmpdir("symdir");
        fs::create_dir(d.join("real")).unwrap();
        std::os::unix::fs::symlink(d.join("real"), d.join("link")).unwrap();
        let err = load_or_create(&d.join("link/server.key"), 32, fresh).unwrap_err();
        assert!(format!("{err:#}").contains("symlink"), "{err:#}");
    }

    #[test]
    fn refuses_readable_file_and_open_dir() {
        let d = tmpdir("perms");
        let p = d.join("server.key");
        fs::write(&p, [1u8; 32]).unwrap();
        fs::set_permissions(&p, fs::Permissions::from_mode(0o644)).unwrap();
        assert!(format!("{:#}", load_or_create(&p, 32, fresh).unwrap_err()).contains("chmod 600"));
        fs::set_permissions(&p, fs::Permissions::from_mode(0o600)).unwrap();
        fs::set_permissions(&d, fs::Permissions::from_mode(0o777)).unwrap();
        assert!(format!("{:#}", load_or_create(&p, 32, fresh).unwrap_err()).contains("chmod 700"));
    }

    #[test]
    fn a_fifo_does_not_hang_and_is_refused() {
        let d = tmpdir("fifo");
        let p = d.join("server.key");
        let c = std::ffi::CString::new(p.as_os_str().as_encoded_bytes()).unwrap();
        assert_eq!(unsafe { libc::mkfifo(c.as_ptr(), 0o600) }, 0);
        let err = load_or_create(&p, 32, fresh).unwrap_err();
        assert!(format!("{err:#}").contains("not a regular file"), "{err:#}");
    }

    #[test]
    fn refuses_a_parent_others_can_write_unless_sticky() {
        let d = tmpdir("ancestor");
        let open = d.join("open");
        fs::create_dir(&open).unwrap();
        fs::set_permissions(&open, fs::Permissions::from_mode(0o777)).unwrap();
        let p = open.join("p2pjoin/server.key");
        let err = load_or_create(&p, 32, fresh).unwrap_err();
        assert!(format!("{err:#}").contains("writable by others"), "{err:#}");
        fs::set_permissions(&open, fs::Permissions::from_mode(0o1777)).unwrap();
        load_or_create(&p, 32, fresh).expect("a sticky shared parent is fine");
    }

    #[test]
    fn refuses_a_symlink_anywhere_above_the_key_folder() {
        let d = tmpdir("ancestor-link");
        let real = d.join("real");
        fs::create_dir_all(real.join("p2pjoin")).unwrap();
        fs::set_permissions(real.join("p2pjoin"), fs::Permissions::from_mode(0o700)).unwrap();
        std::os::unix::fs::symlink(&real, d.join("via")).unwrap();
        // The key folder itself is real; a folder above it is a link we own.
        let err = load_or_create(&d.join("via/p2pjoin/server.key"), 32, fresh).unwrap_err();
        assert!(format!("{err:#}").contains("symlink on the way"), "{err:#}");
        load_or_create(&real.join("p2pjoin/server.key"), 32, fresh).expect("the real path works");
    }

    #[test]
    fn refuses_wrong_length() {
        let d = tmpdir("len");
        let p = d.join("server.key");
        fs::write(&p, [1u8; 5]).unwrap();
        fs::set_permissions(&p, fs::Permissions::from_mode(0o600)).unwrap();
        assert!(load_or_create(&p, 32, fresh).is_err());
    }

    #[test]
    fn parallel_first_starts_agree_on_one_secret() {
        for round in 0..20 {
            let d = tmpdir(&format!("race{round}"));
            let p = d.join("server.key");
            let handles: Vec<_> = (0..8)
                .map(|_| {
                    let p = p.clone();
                    std::thread::spawn(move || load_or_create(&p, 32, fresh).unwrap())
                })
                .collect();
            let keys: Vec<_> = handles.into_iter().map(|h| h.join().unwrap()).collect();
            assert!(keys.windows(2).all(|w| w[0] == w[1]), "round {round}: different keys");
            assert_eq!(fs::read_dir(&d).unwrap().count(), 1, "temp files left");
        }
    }
}
