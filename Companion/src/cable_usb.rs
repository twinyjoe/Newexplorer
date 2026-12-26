//! Finds an Android phone on a USB cable, puts it in Android's accessory mode when someone asks for it, and gives
//! `cable.rs` the pipe to the app on it. Linux only, through usbfs, with nothing to install on the PC.
//!
//! Accessory mode is described at https://source.android.com/docs/core/interaction/accessories/aoa. The phone shows
//! its own question before an app gets the cable, and leaves the mode when the cable is pulled out or `leave` is called.

use std::collections::{HashMap, VecDeque};
use std::ffi::c_void;
use std::fs::{self, File, OpenOptions};
use std::io;
use std::os::fd::AsRawFd;
use std::path::{Path, PathBuf};
use std::sync::atomic::{AtomicBool, Ordering};
use std::sync::{Arc, Condvar, Mutex, MutexGuard};
use std::thread;
use std::time::{Duration, Instant};

use crate::cable::{self, CableConfig, Memory, Pipe, Stage};

const DEVICES: &str = "/sys/bus/usb/devices";
/// Google's numbers for a phone in accessory mode, alone or with debugging or sound beside it.
const ACCESSORY: (u16, [u16; 4]) = (0x18d1, [0x2d00, 0x2d01, 0x2d04, 0x2d05]);
const APPLE: u16 = 0x05ac;
/// Android's app picks this program by the first three: `Android/app/src/main/res/xml/accessory.xml`.
const NAMES: [&str; 6] = [
    "NewExplorer",
    "Companion",
    "Files and photos on your PC",
    "1",
    "https://github.com/amine-builds/Newexplorer",
    "",
];

// MARK: - usbfs, from linux/usbdevice_fs.h

#[repr(C)]
struct Control {
    request_type: u8,
    request: u8,
    value: u16,
    index: u16,
    length: u16,
    timeout: u32,
    data: *mut c_void,
}

#[repr(C)]
struct Urb {
    kind: u8,
    endpoint: u8,
    status: i32,
    flags: u32,
    buffer: *mut c_void,
    buffer_length: i32,
    actual_length: i32,
    start_frame: i32,
    packets_or_stream: i32,
    error_count: i32,
    signal: u32,
    context: *mut c_void,
}

const BULK: u8 = 3;
const READ: u32 = 2;
const WRITE: u32 = 1;

const fn code(way: u32, number: u32, size: usize) -> libc::c_ulong {
    ((way << 30) | ((size as u32) << 16) | (0x55 << 8) | number) as libc::c_ulong
}

const CONTROL: libc::c_ulong = code(READ | WRITE, 0, std::mem::size_of::<Control>());
const SUBMIT: libc::c_ulong = code(READ, 10, std::mem::size_of::<Urb>());
const REAP_NOW: libc::c_ulong = code(WRITE, 13, std::mem::size_of::<*mut c_void>());
const CLAIM: libc::c_ulong = code(READ, 15, 4);
const RESET: libc::c_ulong = code(0, 20, 0);

fn ioctl<T>(file: &File, request: libc::c_ulong, argument: *mut T) -> io::Result<i32> {
    loop {
        let r = unsafe { libc::ioctl(file.as_raw_fd(), request as _, argument) };
        if r >= 0 {
            return Ok(r);
        }
        let e = io::Error::last_os_error();
        if e.kind() != io::ErrorKind::Interrupted {
            return Err(e);
        }
    }
}

/// One short request to the phone itself, answered within a second or two.
fn control(file: &File, incoming: bool, request: u8, index: u16, data: &mut [u8]) -> io::Result<usize> {
    let mut ask = Control {
        request_type: if incoming { 0xC0 } else { 0x40 },
        request,
        value: 0,
        index,
        length: data.len() as u16,
        timeout: 2000,
        data: data.as_mut_ptr().cast(),
    };
    ioctl(file, CONTROL, &mut ask).map(|n| n as usize)
}

// MARK: - What is plugged in

#[derive(Clone, Debug, PartialEq)]
struct Device {
    folder: PathBuf,
    node: PathBuf,
    vendor: u16,
    product: u16,
    serial: String,
    name: String,
}

fn word(folder: &Path, file: &str) -> Option<String> {
    fs::read_to_string(folder.join(file)).ok().map(|t| t.trim().to_string())
}

fn hex(folder: &Path, file: &str) -> Option<u16> {
    u16::from_str_radix(&word(folder, file)?, 16).ok()
}

fn device(folder: &Path) -> Option<Device> {
    let (vendor, product) = (hex(folder, "idVendor")?, hex(folder, "idProduct")?);
    let number = |file| word(folder, file)?.parse::<u16>().ok();
    let maker = word(folder, "manufacturer").unwrap_or_default();
    let model = word(folder, "product").unwrap_or_default();
    let name = if model.to_lowercase().starts_with(&maker.to_lowercase()) { model } else { format!("{maker} {model}") };
    Some(Device {
        folder: folder.to_path_buf(),
        node: PathBuf::from(format!("/dev/bus/usb/{:03}/{:03}", number("busnum")?, number("devnum")?)),
        vendor,
        product,
        serial: word(folder, "serial").unwrap_or_default(),
        name: name.replace('_', " ").chars().filter(|c| !c.is_control()).take(60).collect::<String>().trim().to_string(),
    })
}

impl Device {
    fn accessory(&self) -> bool {
        self.vendor == ACCESSORY.0 && ACCESSORY.1.contains(&self.product)
    }

    /// Whether it looks like an Android phone: it offers its files or photos, a network or debugging. Only the answer to
    /// the first request tells for sure, and nothing is asked before someone wants the cable.
    fn phone(&self) -> bool {
        if self.vendor == APPLE || self.accessory() {
            return false;
        }
        let Ok(parts) = fs::read_dir(&self.folder) else { return false };
        parts.flatten().any(|part| {
            let part = part.path();
            let class = |file| hex(&part, file).unwrap_or(0xFFFF);
            let said = word(&part, "interface").unwrap_or_default().to_uppercase();
            matches!(
                (class("bInterfaceClass"), class("bInterfaceSubClass"), class("bInterfaceProtocol")),
                (0x06, 0x01, 0x01) | (0xff, 0x42, 0x01)
            ) || ["MTP", "PTP", "ADB", "RNDIS"].iter().any(|word| said.contains(word))
        })
    }
}

fn devices() -> Vec<Device> {
    let Ok(all) = fs::read_dir(DEVICES) else { return Vec::new() };
    let mut found: Vec<Device> = all
        .flatten()
        .filter(|d| !d.file_name().to_string_lossy().contains(':'))
        .filter_map(|d| device(&d.path()))
        .collect();
    found.sort_by(|a, b| a.folder.cmp(&b.folder));
    found
}

// MARK: - Accessory mode

const NO_ENTRY: &str = "This PC doesn't let NewExplorer Companion use the phone's cable. Unplug the phone and plug it in again.";
const NOT_ABLE: &str = "This phone can't use the cable this way. Unlock it, plug it in again and try once more. Wi-Fi still works.";

fn enter(node: &Path) -> io::Result<File> {
    OpenOptions::new().read(true).write(true).open(node)
}

/// Asks the phone to go into accessory mode. It then leaves the bus and comes back as an accessory.
fn ask(d: &Device) -> Result<(), &'static str> {
    let file = enter(&d.node).map_err(|e| if e.kind() == io::ErrorKind::PermissionDenied { NO_ENTRY } else { NOT_ABLE })?;
    let failed = |step: &'static str| {
        move |e: io::Error| {
            crate::nxlog::log(&format!("USB cable: accessory mode failed at {step}: {:?}", e.raw_os_error()));
            NOT_ABLE
        }
    };
    let mut version = [0u8; 2];
    let n = control(&file, true, 51, 0, &mut version).map_err(failed("version"))?;
    if n < 2 || u16::from_le_bytes(version) == 0 {
        return Err(NOT_ABLE);
    }
    for (index, name) in NAMES.iter().enumerate() {
        let mut text = name.as_bytes().to_vec();
        text.push(0);
        control(&file, false, 52, index as u16, &mut text).map_err(failed("name"))?;
    }
    control(&file, false, 53, 0, &mut []).map_err(failed("start"))?;
    Ok(())
}

/// Ends accessory mode, so the phone shows its files to the PC's own file manager again.
fn leave(d: &Device) {
    if let Ok(file) = enter(&d.node) {
        let _ = ioctl(&file, RESET, std::ptr::null_mut::<c_void>());
    }
}

/// The two ends of the pipe, from the descriptors that the node of the device begins with.
fn ends(descriptors: &[u8]) -> Option<(u32, u8, u8)> {
    let (mut at, mut part, mut input, mut output) = (0, None, None, None);
    while let Some(&len) = descriptors.get(at) {
        let d = descriptors.get(at..at + (len as usize).max(2))?;
        match d[1] {
            // The accessory's own part is of the maker's class, with exactly two ends. Debugging has another subclass.
            4 if d.len() >= 9 => {
                if part.is_some() && input.is_some() && output.is_some() {
                    break;
                }
                part = (d[5] == 0xff && d[6] == 0xff && d[7] == 0).then_some(d[2] as u32);
                (input, output) = (None, None);
            }
            5 if d.len() >= 7 && part.is_some() && d[3] & 3 == 2 => {
                if d[2] & 0x80 != 0 { input = input.or(Some(d[2])) } else { output = output.or(Some(d[2])) }
            }
            _ => {}
        }
        at += (len as usize).max(2);
    }
    Some((part?, input?, output?))
}

// MARK: - The pipe

const BUFFER: usize = 16 * 1024;
/// How many packets wait in the kernel each way, so the cable is never idle while a file is copied.
const READS: usize = 16;
const WRITES: usize = 16;

struct Job {
    urb: Urb,
    data: Vec<u8>,
}

/// Only touched under the lock of `UsbState`, and by the kernel between a submit and its reap.
struct Pending(Box<Job>);
unsafe impl Send for Pending {}

#[derive(Default)]
struct UsbState {
    pending: HashMap<usize, Pending>,
    writing: usize,
    arrived: VecDeque<Vec<u8>>,
    gone: bool,
}

pub(crate) struct UsbPipe {
    file: File,
    input: u8,
    output: u8,
    state: Mutex<UsbState>,
    changed: Condvar,
}

impl UsbPipe {
    fn open(node: &Path) -> io::Result<Arc<Self>> {
        let file = enter(node)?;
        let mut descriptors = vec![0u8; 4096];
        let n = std::os::unix::fs::FileExt::read_at(&file, &mut descriptors, 0)?;
        let (mut part, input, output) = ends(&descriptors[..n]).ok_or(io::ErrorKind::Unsupported)?;
        ioctl(&file, CLAIM, &mut part)?;
        let pipe = Arc::new(UsbPipe { file, input, output, state: Mutex::default(), changed: Condvar::new() });
        {
            let mut state = pipe.held();
            for _ in 0..READS {
                pipe.submit(&mut state, pipe.input, vec![0; BUFFER])?;
            }
        }
        let own = pipe.clone();
        thread::spawn(move || own.reap());
        Ok(pipe)
    }

    fn held(&self) -> MutexGuard<'_, UsbState> {
        self.state.lock().unwrap_or_else(|p| p.into_inner())
    }

    fn submit(&self, state: &mut UsbState, endpoint: u8, data: Vec<u8>) -> io::Result<()> {
        let mut job = Box::new(Job { urb: unsafe { std::mem::zeroed() }, data });
        job.urb.kind = BULK;
        job.urb.endpoint = endpoint;
        job.urb.buffer = job.data.as_mut_ptr().cast();
        job.urb.buffer_length = job.data.len() as i32;
        let at: *mut Urb = &mut job.urb;
        state.pending.insert(at as usize, Pending(job));
        if let Err(e) = ioctl(&self.file, SUBMIT, at) {
            state.pending.remove(&(at as usize));
            return Err(e);
        }
        Ok(())
    }

    /// Takes back what the kernel has finished, until the phone is gone or the pipe is closed.
    fn reap(&self) {
        loop {
            let mut ready = libc::pollfd { fd: self.file.as_raw_fd(), events: libc::POLLOUT, revents: 0 };
            unsafe { libc::poll(&mut ready, 1, 250) };
            let mut state = self.held();
            loop {
                if state.gone {
                    break;
                }
                let mut done: *mut Urb = std::ptr::null_mut();
                match ioctl(&self.file, REAP_NOW, &mut done) {
                    Ok(_) => self.finished(&mut state, done as usize),
                    Err(e) if e.kind() == io::ErrorKind::WouldBlock => break,
                    Err(_) => state.gone = true,
                }
            }
            self.changed.notify_all();
            if state.gone {
                return;
            }
        }
    }

    fn finished(&self, state: &mut UsbState, at: usize) {
        let Some(Pending(job)) = state.pending.remove(&at) else { return };
        if job.urb.status != 0 {
            state.gone = true;
            return;
        }
        if job.urb.endpoint != self.input {
            state.writing -= 1;
            return;
        }
        let mut data = job.data;
        let n = (job.urb.actual_length.max(0) as usize).min(data.len());
        if n > 0 {
            state.arrived.push_back(data[..n].to_vec());
        }
        data.resize(BUFFER, 0);
        if self.submit(state, self.input, data).is_err() {
            state.gone = true;
        }
    }
}

impl Pipe for UsbPipe {
    fn send(&self, packet: &[u8]) -> io::Result<()> {
        let mut state = self.held();
        while state.writing >= WRITES && !state.gone {
            state = self.changed.wait(state).unwrap_or_else(|p| p.into_inner());
        }
        if state.gone {
            return Err(io::ErrorKind::BrokenPipe.into());
        }
        self.submit(&mut state, self.output, packet.to_vec())?;
        state.writing += 1;
        Ok(())
    }

    fn recv(&self, wait: Duration) -> io::Result<Option<Vec<u8>>> {
        let until = Instant::now() + wait;
        let mut state = self.held();
        loop {
            if let Some(next) = state.arrived.pop_front() {
                return Ok(Some(next));
            }
            if state.gone {
                return Err(io::ErrorKind::UnexpectedEof.into());
            }
            let Some(left) = until.checked_duration_since(Instant::now()) else { return Ok(None) };
            state = self.changed.wait_timeout(state, left).unwrap_or_else(|p| p.into_inner()).0;
        }
    }

    fn idle(&self) -> bool {
        self.held().writing == 0
    }

    fn close(&self) {
        self.held().gone = true;
        self.changed.notify_all();
    }
}

// MARK: - The watcher

/// Looks for a phone about once a second, and runs the cable while one is used.
pub fn watch(cfg: CableConfig, stop: Arc<AtomicBool>) {
    thread::spawn(move || {
        let mut memory = Memory::load(cfg.memory.clone());
        // The phone that was asked last and what it said. It isn't asked again by itself while it stays plugged in.
        let mut asked: Option<(Device, &'static str)> = None;
        while !stop.load(Ordering::Relaxed) {
            let wish = cable::wish(Duration::from_secs(1));
            let all = devices();
            // Only a phone that this program put in that mode, now or before a restart.
            if let Some(d) = all.iter().find(|d| d.accessory() && memory.has(&d.serial)) {
                asked = None;
                if wish == Some(false) {
                    memory.set(&d.serial, false);
                    leave(d);
                    continue;
                }
                use_cable(d, &cfg, &stop);
                continue;
            }
            let phones: Vec<&Device> = all.iter().filter(|d| d.phone()).collect();
            let Some(d) = phones.iter().find(|d| memory.has(&d.serial)).or(phones.first()).copied() else {
                asked = None;
                cable::show(Stage::Unplugged, "", "");
                continue;
            };
            if wish == Some(false) {
                memory.set(&d.serial, false);
            }
            let before = asked.as_ref().filter(|(a, _)| a == d).map(|(_, note)| *note);
            if wish == Some(true) || memory.has(&d.serial) && before.is_none() {
                memory.set(&d.serial, true);
                cable::show(Stage::Asking, &d.name, "");
                let note = match ask(d) {
                    Err(why) => why,
                    // It takes a moment to come back. The next rounds find it as an accessory.
                    Ok(()) if came_back(&d.serial, &stop) => continue,
                    Ok(()) => NOT_ABLE,
                };
                cable::show(Stage::Failed, &d.name, note);
                asked = Some((d.clone(), note));
            } else if let Some(note) = before {
                cable::show(Stage::Failed, &d.name, note);
            } else {
                cable::show(Stage::Plugged, &d.name, "");
            }
        }
    });
}

fn came_back(serial: &str, stop: &AtomicBool) -> bool {
    for _ in 0..50 {
        if stop.load(Ordering::Relaxed) || devices().iter().any(|d| d.accessory() && d.serial == serial) {
            return true;
        }
        thread::sleep(Duration::from_millis(200));
    }
    false
}

fn use_cable(d: &Device, cfg: &CableConfig, stop: &Arc<AtomicBool>) {
    // The rule for the device can come a moment after the device.
    let mut opened = UsbPipe::open(&d.node);
    for _ in 0..20 {
        if opened.is_ok() || stop.load(Ordering::Relaxed) {
            break;
        }
        thread::sleep(Duration::from_millis(150));
        opened = UsbPipe::open(&d.node);
    }
    let pipe = match opened {
        Ok(pipe) => pipe,
        Err(e) => {
            crate::nxlog::log(&format!("USB cable: the accessory didn't open: {:?}", e.raw_os_error()));
            return cable::show(Stage::Failed, &d.name, if e.kind() == io::ErrorKind::PermissionDenied { NO_ENTRY } else { NOT_ABLE });
        }
    };
    let over = Arc::new(AtomicBool::new(false));
    // Someone who wants Wi-Fi back doesn't wait for a phone that stopped reading.
    let watcher = {
        let (pipe, stop, over) = (pipe.clone(), stop.clone(), over.clone());
        thread::spawn(move || {
            while !over.load(Ordering::Relaxed) {
                if stop.load(Ordering::Relaxed) || cable::wants_off() {
                    over.store(true, Ordering::Relaxed);
                    pipe.close();
                }
                thread::sleep(Duration::from_millis(100));
            }
        })
    };
    cable::run(pipe, cfg, &d.name, &|| over.load(Ordering::Relaxed));
    over.store(true, Ordering::Relaxed);
    let _ = watcher.join();
}

#[cfg(test)]
mod tests {
    use super::*;

    /// A Pixel in accessory mode with debugging on: the accessory's part, then the one of adb.
    const DESCRIPTORS: [u8; 73] = [
        18, 1, 0, 2, 0, 0, 0, 64, 0xd1, 0x18, 0x01, 0x2d, 0x23, 0x02, 1, 2, 3, 1, //
        9, 2, 55, 0, 2, 1, 0, 0x80, 0xfa, //
        9, 4, 0, 0, 2, 0xff, 0xff, 0, 0, 7, 5, 0x81, 2, 0, 2, 0, 7, 5, 0x01, 2, 0, 2, 0, //
        9, 4, 1, 0, 2, 0xff, 0x42, 1, 0, 7, 5, 0x02, 2, 0, 2, 0, 7, 5, 0x82, 2, 0, 2, 0,
    ];

    #[test]
    fn finds_the_accessorys_two_ends() {
        assert_eq!(ends(&DESCRIPTORS), Some((0, 0x81, 0x01)));
        assert_eq!(ends(&DESCRIPTORS[..40]), None);
        // Debugging alone is not the accessory.
        let adb: Vec<u8> = DESCRIPTORS[..27].iter().chain(&DESCRIPTORS[50..]).copied().collect();
        assert_eq!(ends(&adb), None);
    }

    #[test]
    fn asks_the_kernel_in_its_own_words() {
        // From the C header on 64-bit Linux.
        assert_eq!((CONTROL, SUBMIT, REAP_NOW, CLAIM, RESET), (0xC0185500, 0x8038550A, 0x4008550D, 0x8004550F, 0x5514));
    }

    #[test]
    fn knows_a_phone_by_what_it_offers() {
        let dir = std::env::temp_dir().join(format!("nx-usb-{}", std::process::id()));
        let make = |name: &str, vendor: &str, product: &str, part: [&str; 4]| {
            let d = dir.join(name);
            fs::create_dir_all(d.join("1-1:1.0")).unwrap();
            for (file, text) in [("idVendor", vendor), ("idProduct", product), ("busnum", "1"), ("devnum", "7"), ("manufacturer", "samsung"), ("product", "Samsung Galaxy"), ("serial", "R5")] {
                fs::write(d.join(file), format!("{text}\n")).unwrap();
            }
            for (file, text) in ["bInterfaceClass", "bInterfaceSubClass", "bInterfaceProtocol", "interface"].iter().zip(part) {
                fs::write(d.join("1-1:1.0").join(file), text).unwrap();
            }
            device(&d).unwrap()
        };
        let phone = make("phone", "04e8", "6860", ["06", "01", "01", "MTP"]);
        assert!(phone.phone() && !phone.accessory());
        assert_eq!((phone.name.as_str(), phone.node.to_str().unwrap()), ("Samsung Galaxy", "/dev/bus/usb/001/007"));
        assert!(make("old", "0bb4", "0c02", ["ff", "ff", "00", "MTP"]).phone());
        assert!(!make("mouse", "046d", "c077", ["03", "01", "02", ""]).phone());
        assert!(!make("iphone", "05ac", "12a8", ["06", "01", "01", "PTP"]).phone());
        let on = make("on", "18d1", "2d01", ["ff", "ff", "00", "Android Accessory Interface"]);
        assert!(on.accessory() && !on.phone());
        fs::remove_dir_all(dir).unwrap();
    }
}
