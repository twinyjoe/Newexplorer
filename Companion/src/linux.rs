//! What the Companion needs from a Linux desktop: the trash, the drives, opening files with other programs, starting at
//! sign-in, the window, and stopping. Windows' own parts are in `windows_tray.rs`, `config.rs` and `pc_files.rs`.
//!
//! Programs of the desktop do the work where there is a common one (`gio`, `xdg-open`), so the trash is the same one the
//! file manager shows, and each file opens with the program chosen there.

use std::borrow::Cow;
use std::collections::HashSet;
use std::ffi::{CString, OsStr};
use std::fs;
use std::io;
use std::os::unix::ffi::OsStrExt;
use std::os::unix::fs::MetadataExt;
use std::path::{Path, PathBuf};
use std::process::Command;
use std::sync::atomic::{AtomicBool, Ordering};
use std::sync::Arc;
use std::thread;
use std::time::{Duration, Instant};

use crate::config::AppConfig;

pub const WINDOW: &str = "newexplorer-companion-window";
const APP_ID: &str = "newexplorer-companion";

// MARK: - Folders

fn home() -> Option<PathBuf> {
    std::env::var_os("HOME").map(PathBuf::from).filter(|p| p.is_dir())
}

/// The folder that the desktop uses for "DOWNLOAD", "PICTURES" and so on. Its name is in the person's language.
pub fn user_folder(kind: &str) -> Option<PathBuf> {
    let home = home()?;
    let settings = std::env::var_os("XDG_CONFIG_HOME").map(PathBuf::from).unwrap_or_else(|| home.join(".config"));
    named_folder(&fs::read_to_string(settings.join("user-dirs.dirs")).unwrap_or_default(), kind, &home).filter(|p| p.is_dir())
}

/// One line of `user-dirs.dirs`: `XDG_DOWNLOAD_DIR="$HOME/Téléchargements"`. The home folder itself means "none".
fn named_folder(text: &str, kind: &str, home: &Path) -> Option<PathBuf> {
    let start = format!("XDG_{kind}_DIR=");
    let value = text.lines().find_map(|l| l.trim().strip_prefix(&start))?.trim().trim_matches('"');
    let path = match value.strip_prefix("$HOME") {
        Some(rest) => home.join(rest.trim_start_matches('/')),
        None => PathBuf::from(value),
    };
    (path.is_absolute() && path != home).then_some(path)
}

// MARK: - Drives

#[derive(Debug, PartialEq)]
pub struct Drive {
    pub name: String,
    pub path: PathBuf,
    pub kind: &'static str,
    pub total: u64,
    pub free: u64,
}

/// The computer itself and what is mounted for people: USB drives, other partitions, network shares.
pub fn drives() -> Vec<Drive> {
    let mounts = fs::read_to_string("/proc/self/mounts").unwrap_or_default();
    let mut out: Vec<Drive> = mounted(&mounts)
        .into_iter()
        .map(|(path, kind)| {
            let (total, free) = room(&path);
            let name = path.file_name().map(|n| n.to_string_lossy().into_owned()).unwrap_or_default();
            Drive { name, path, kind, total, free }
        })
        .collect();
    let (total, free) = room(Path::new("/"));
    out.insert(0, Drive { name: "Computer (/)".into(), path: "/".into(), kind: "fixed", total, free });
    out
}

fn mounted(mounts: &str) -> Vec<(PathBuf, &'static str)> {
    let mut seen = HashSet::new();
    mounts
        .lines()
        .filter_map(|line| {
            let mut parts = line.split(' ');
            let (_, at, system) = (parts.next()?, parts.next()?, parts.next()?);
            let path = unescape(at);
            let removable = path.starts_with("/media") || path.starts_with("/run/media");
            if !(removable || path.starts_with("/mnt")) || !seen.insert(path.clone()) {
                return None;
            }
            let network = ["cifs", "smb3", "nfs", "nfs4", "fuse.sshfs"].contains(&system);
            Some((path, if network { "network" } else if removable { "removable" } else { "fixed" }))
        })
        .collect()
}

/// The kernel writes a space in a name as `\040`.
fn unescape(text: &str) -> PathBuf {
    let bytes = text.as_bytes();
    let mut out = Vec::with_capacity(bytes.len());
    let mut i = 0;
    while i < bytes.len() {
        let code = (bytes[i] == b'\\')
            .then(|| text.get(i + 1..i + 4).and_then(|t| u8::from_str_radix(t, 8).ok()))
            .flatten();
        out.push(code.unwrap_or(bytes[i]));
        i += if code.is_some() { 4 } else { 1 };
    }
    PathBuf::from(OsStr::from_bytes(&out))
}

/// Size and free space, 0 when the drive can't say.
fn room(path: &Path) -> (u64, u64) {
    let Ok(path) = CString::new(path.as_os_str().as_bytes()) else { return (0, 0) };
    let mut info: libc::statvfs = unsafe { std::mem::zeroed() };
    if unsafe { libc::statvfs(path.as_ptr(), &mut info) } != 0 {
        return (0, 0);
    }
    (info.f_blocks as u64 * info.f_frsize as u64, info.f_bavail as u64 * info.f_frsize as u64)
}

// MARK: - Files

/// Moves items to the trash of the desktop, one after another. One that can't go there stays where it is.
pub fn trash(paths: &[PathBuf]) -> Result<(), String> {
    for (done, path) in paths.iter().enumerate() {
        let said = Command::new("gio").arg("trash").arg("--").arg(path).output();
        if said.is_ok_and(|o| o.status.success()) && fs::symlink_metadata(path).is_err() {
            continue;
        }
        let name = path.file_name().map(|n| n.to_string_lossy().into_owned()).unwrap_or_default();
        let before = if done > 0 { format!(" {done} went to the trash before it.") } else { String::new() };
        return Err(format!("“{name}” couldn't be moved to the trash, so it was kept.{before} Some drives have no trash: delete it for good with Shift+Delete."));
    }
    Ok(())
}

pub fn same_file(a: &Path, b: &Path) -> bool {
    match (fs::symlink_metadata(a), fs::symlink_metadata(b)) {
        (Ok(a), Ok(b)) => (a.dev(), a.ino()) == (b.dev(), b.ino()),
        _ => false,
    }
}

/// Gives `from` the name `to` and never replaces anything there.
pub fn move_new(from: &Path, to: &Path) -> io::Result<()> {
    let (a, b) = (CString::new(from.as_os_str().as_bytes())?, CString::new(to.as_os_str().as_bytes())?);
    if unsafe { libc::renameat2(libc::AT_FDCWD, a.as_ptr(), libc::AT_FDCWD, b.as_ptr(), libc::RENAME_NOREPLACE) } == 0 {
        return Ok(());
    }
    let e = io::Error::last_os_error();
    if !matches!(e.raw_os_error(), Some(libc::EINVAL) | Some(libc::ENOSYS) | Some(libc::EOPNOTSUPP)) {
        return Err(e);
    }
    claim_and_move(from, to)
}

/// For drives whose file system can't do it in one step, such as NTFS and network shares through FUSE: an empty item takes
/// the name first, which fails when the name is taken, and then only that empty item is replaced.
fn claim_and_move(from: &Path, to: &Path) -> io::Result<()> {
    if fs::symlink_metadata(from)?.is_dir() {
        fs::create_dir(to)?;
        fs::rename(from, to).inspect_err(|_| drop(fs::remove_dir(to)))
    } else {
        fs::OpenOptions::new().write(true).create_new(true).open(to)?;
        fs::rename(from, to).inspect_err(|_| {
            if fs::metadata(to).is_ok_and(|m| m.len() == 0) && from.exists() {
                let _ = fs::remove_file(to);
            }
        })
    }
}

// MARK: - Other programs

/// Starts a program of the desktop. False when it isn't there or says at once that it can't.
fn run(command: &mut Command) -> bool {
    let Ok(mut child) = crate::launch::detached(command) else { return false };
    let until = Instant::now() + Duration::from_millis(800);
    while Instant::now() < until {
        match child.try_wait() {
            Ok(Some(status)) => return status.success(),
            Ok(None) => thread::sleep(Duration::from_millis(20)),
            Err(_) => return false,
        }
    }
    // It goes on by itself. Someone has to take its answer when it ends.
    thread::spawn(move || child.wait());
    true
}

/// Opens a file, a folder or a web address with the program that the desktop has for it.
pub fn open(target: &OsStr) -> bool {
    run(Command::new("xdg-open").arg(target))
}

/// Shows an item in the file manager, marked where that can do it, else only its folder.
pub fn reveal(path: &Path) -> bool {
    let shown = Command::new("gdbus")
        .args(["call", "--session", "--timeout", "3", "--dest", "org.freedesktop.FileManager1", "--object-path", "/org/freedesktop/FileManager1"])
        .args(["--method", "org.freedesktop.FileManager1.ShowItems", &format!("['{}']", file_uri(path)), ""])
        .output();
    shown.is_ok_and(|o| o.status.success()) || path.parent().is_some_and(|p| open(p.as_os_str()))
}

fn file_uri(path: &Path) -> String {
    let mut out = String::from("file://");
    for &b in path.as_os_str().as_bytes() {
        if b.is_ascii_alphanumeric() || b"/-._~".contains(&b) { out.push(b as char) } else { out.push_str(&format!("%{b:02X}")) }
    }
    out
}

/// The settings hold the pairing token, so only this user may look into their folder.
pub fn keep_settings_private(config: &Path) {
    use std::os::unix::fs::{DirBuilderExt, PermissionsExt};
    let Some(folder) = config.parent().filter(|p| p.is_absolute()) else { return };
    let _ = fs::DirBuilder::new().recursive(true).mode(0o700).create(folder);
    let _ = fs::set_permissions(folder, fs::Permissions::from_mode(0o700));
}

/// The Companion's window, or the same page in the web browser when the window program isn't installed.
pub fn open_dashboard(url: &str) {
    let window = std::env::current_exe().ok().map(|exe| exe.with_file_name(WINDOW)).filter(|p| p.is_file());
    let opened = window.is_some_and(|w| run(Command::new(w).args(["--ui-url", &format!("{url}/")])));
    if !opened && !open(OsStr::new(&format!("{url}/app/"))) {
        eprintln!("Open {url}/app/ in a web browser on this PC.");
    }
}

// MARK: - Starting and stopping

fn autostart_file() -> Option<PathBuf> {
    let settings = std::env::var_os("XDG_CONFIG_HOME").map(PathBuf::from).or_else(|| Some(home()?.join(".config")))?;
    Some(settings.join("autostart").join(format!("{APP_ID}.desktop")))
}

pub fn starts_at_sign_in() -> bool {
    autostart_file().is_some_and(|f| f.is_file())
}

pub fn start_at_sign_in(on: bool) -> io::Result<()> {
    let file = autostart_file().ok_or(io::ErrorKind::NotFound)?;
    if !on {
        return match fs::remove_file(file) {
            Err(e) if e.kind() != io::ErrorKind::NotFound => Err(e),
            _ => Ok(()),
        };
    }
    if let Some(folder) = file.parent() {
        fs::create_dir_all(folder)?;
    }
    fs::write(file, desktop_entry(&std::env::current_exe()?))
}

fn desktop_entry(exe: &Path) -> String {
    let exe: String = exe.to_string_lossy().chars().flat_map(|c| {
        let odd = matches!(c, '"' | '`' | '$' | '\\');
        odd.then_some('\\').into_iter().chain([c])
    }).collect();
    format!("[Desktop Entry]\nType=Application\nName=NewExplorer Companion\nComment=Ready when your phone connects\nExec=\"{exe}\" --background\nIcon={APP_ID}\nTerminal=false\n")
}

pub fn hostname() -> Option<String> {
    fs::read_to_string("/proc/sys/kernel/hostname").ok().map(|s| s.trim().to_string()).filter(|s| !s.is_empty() && s != "(none)")
}

static ASKED_TO_STOP: AtomicBool = AtomicBool::new(false);

extern "C" fn stop(_: libc::c_int) {
    ASKED_TO_STOP.store(true, Ordering::SeqCst);
}

fn id_file() -> PathBuf {
    AppConfig::default_config_path().with_file_name("engine.pid")
}

/// Waits until `--quit`, the end of the session, or the engine itself asks for the end.
pub fn wait_until_stopped(shutdown: Arc<AtomicBool>) {
    unsafe {
        libc::signal(libc::SIGTERM, stop as *const () as libc::sighandler_t);
        libc::signal(libc::SIGINT, stop as *const () as libc::sighandler_t);
    }
    let _ = fs::write(id_file(), std::process::id().to_string());
    while !shutdown.load(Ordering::Relaxed) && !ASKED_TO_STOP.load(Ordering::Relaxed) {
        thread::sleep(Duration::from_millis(250));
    }
    let _ = fs::remove_file(id_file());
}

/// `--quit`: ends the engine that runs in the background for this user. True when there was one.
pub fn quit_running() -> bool {
    let Some(id) = fs::read_to_string(id_file()).ok().and_then(|t| t.trim().parse::<i32>().ok()) else { return false };
    // Another program may have this number by now. After an update the file of the running one shows as deleted.
    let runs = fs::read_link(format!("/proc/{id}/exe")).ok().and_then(|p| p.file_name().map(|n| n.to_string_lossy().into_owned()));
    if !runs.is_some_and(|n| n.trim_end_matches(" (deleted)") == APP_ID) || unsafe { libc::kill(id, libc::SIGTERM) } != 0 {
        return false;
    }
    let until = Instant::now() + Duration::from_secs(10);
    while Path::new(&format!("/proc/{id}")).exists() && Instant::now() < until {
        thread::sleep(Duration::from_millis(50));
    }
    true
}

// MARK: - Words

/// The window's texts were written for Windows. These say the same for this desktop. Each one has to be in the page, or
/// the test fails.
const PAGE_WORDS: [(&str, &str); 13] = [
    ("Open with Windows", "Open with another app"),
    ("Show in File Explorer", "Show in the file manager"),
    ("Open in File Explorer", "Open in the file manager"),
    ("the Recycle Bin", "the trash"),
    ("to Recycle Bin", "to the trash"),
    ("Open the Companion when Windows starts", "Open the Companion when you sign in"),
    ("Sits in the tray, ready", "Runs in the background, ready"),
    ("Windows sets the blur strength itself", "The system sets the blur strength itself"),
    ("Windows' own Reduce motion", "The system's own Reduce motion"),
    ("Windows can't play this file", "This file can't play"),
    ("Windows isn't drawing see-through windows right now, so the app uses a solid light look. Turn on Transparency effects in Windows Settings, Personalization, Colors to bring the glass back. Windows 10 always uses the solid look.",
     "On Linux the app always uses the solid light look."),
    ("File Explorer", "the file manager"),
    ("Windows (C:)", "Computer (/)"),
];

pub fn page_words(page: &[u8]) -> Vec<u8> {
    let mut text = String::from_utf8_lossy(page).into_owned();
    for (from, to) in PAGE_WORDS {
        text = text.replace(from, to);
    }
    text.into_bytes()
}

/// The same for the engine's messages. "Needs Windows" and "can't be used on Windows" stay, because they are true here too.
pub fn words(message: &str) -> Cow<'_, str> {
    if !message.contains("Windows") && !message.contains("File Explorer") {
        return Cow::Borrowed(message);
    }
    let mut text = message.to_string();
    for (from, to) in [
        ("Windows doesn't allow it here", "Linux doesn't allow it here"),
        ("Windows didn't allow", "Linux didn't allow"),
        ("Windows won't open it", "This file can't be opened"),
        ("Windows has no app", "This PC has no app"),
        ("Windows couldn't", "This PC couldn't"),
        ("Failed to update Windows startup", "Starting at sign-in couldn't be changed"),
        ("File Explorer", "the file manager"),
    ] {
        text = text.replace(from, to);
    }
    Cow::Owned(text)
}

#[cfg(test)]
mod tests {
    use super::*;

    fn temporary(name: &str) -> PathBuf {
        let dir = std::env::temp_dir().join(format!("nx-linux-{name}-{}", crate::crypto::generate_hex_id().unwrap()));
        fs::create_dir_all(&dir).unwrap();
        dir
    }

    #[test]
    fn folders_have_the_names_of_the_desktop() {
        let text = "# comment\nXDG_DESKTOP_DIR=\"$HOME/Bureau\"\nXDG_DOWNLOAD_DIR=\"$HOME/Téléchargements\"\nXDG_MUSIC_DIR=\"$HOME/\"\nXDG_VIDEOS_DIR=\"/data/Vidéos\"\n";
        let home = Path::new("/home/joe");
        assert_eq!(named_folder(text, "DOWNLOAD", home), Some(home.join("Téléchargements")));
        assert_eq!(named_folder(text, "VIDEOS", home), Some("/data/Vidéos".into()));
        assert_eq!(named_folder(text, "MUSIC", home), None, "the home folder means that there is none");
        assert_eq!(named_folder(text, "PICTURES", home), None);
    }

    #[test]
    fn drives_are_what_people_mounted() {
        let mounts = "/dev/sda2 / ext4 rw 0 0\nproc /proc proc rw 0 0\n/dev/sdb1 /media/joe/USB\\040STICK vfat rw 0 0\n/dev/sda1 /mnt/windows fuseblk rw 0 0\n//nas/home /mnt/nas cifs rw 0 0\n/dev/loop1 /snap/core/1 squashfs ro 0 0\n/dev/sdb1 /media/joe/USB\\040STICK vfat rw 0 0\n";
        assert_eq!(mounted(mounts), vec![
            ("/media/joe/USB STICK".into(), "removable"), ("/mnt/windows".into(), "fixed"), ("/mnt/nas".into(), "network"),
        ]);
        let all = drives();
        assert_eq!(all[0].path, Path::new("/"));
        assert!(all[0].total >= all[0].free && all[0].total > 0);
    }

    #[test]
    fn a_new_name_never_replaces() {
        for step in [move_new, claim_and_move] {
            let dir = temporary("move");
            fs::write(dir.join("a.txt"), "a").unwrap();
            fs::write(dir.join("A.txt"), "other").unwrap();
            fs::create_dir(dir.join("folder")).unwrap();
            fs::write(dir.join("folder/x"), "x").unwrap();
            assert_eq!(step(&dir.join("a.txt"), &dir.join("A.txt")).unwrap_err().kind(), io::ErrorKind::AlreadyExists);
            assert_eq!(step(&dir.join("folder"), &dir.join("A.txt")).unwrap_err().kind(), io::ErrorKind::AlreadyExists);
            assert_eq!(fs::read_to_string(dir.join("A.txt")).unwrap(), "other");
            assert_eq!(fs::read_to_string(dir.join("a.txt")).unwrap(), "a");
            step(&dir.join("a.txt"), &dir.join("b.txt")).unwrap();
            step(&dir.join("folder"), &dir.join("moved")).unwrap();
            assert_eq!(fs::read_to_string(dir.join("b.txt")).unwrap(), "a");
            assert_eq!(fs::read_to_string(dir.join("moved/x")).unwrap(), "x");
            assert_eq!(step(&dir.join("gone"), &dir.join("c")).unwrap_err().kind(), io::ErrorKind::NotFound);
            assert!(!dir.join("c").exists() && !dir.join("a.txt").exists());
            fs::remove_dir_all(&dir).unwrap();
        }
    }

    #[test]
    fn what_cannot_go_to_the_trash_stays() {
        let dir = temporary("trash");
        let missing = dir.join("not there");
        assert!(trash(&[missing]).unwrap_err().contains("couldn't be moved"));
        fs::remove_dir_all(&dir).unwrap();
    }

    #[test]
    fn addresses_and_entries_take_odd_names() {
        assert_eq!(file_uri(Path::new("/home/joe/Plan été 'a'.txt")), "file:///home/joe/Plan%20%C3%A9t%C3%A9%20%27a%27.txt");
        let entry = desktop_entry(Path::new("/opt/my \"app\"/newexplorer-companion"));
        assert!(entry.contains("Exec=\"/opt/my \\\"app\\\"/newexplorer-companion\" --background\n"), "{entry}");
    }

    #[test]
    fn the_page_speaks_of_this_desktop() {
        let page = String::from_utf8(crate::usb_bridge::page_for_tests()).unwrap();
        let mut left = page;
        for (from, to) in PAGE_WORDS {
            assert!(left.contains(from), "not in the page any more: {from}");
            left = left.replace(from, to);
        }
        assert!(!left.contains("Recycle Bin") && !left.contains("File Explorer"));
        assert_eq!(words("Couldn't rename: Windows doesn't allow it here."), "Couldn't rename: Linux doesn't allow it here.");
        assert_eq!(words("UDF discs need Windows."), "UDF discs need Windows.");
    }
}
