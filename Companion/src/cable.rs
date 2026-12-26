//! An Android phone on a USB cable. Android's accessory mode gives one pipe of packets between the phone's app and
//! the program that put the phone in that mode (`cable_usb.rs`). This module carries many connections over that pipe.
//!
//! Every connection is opened by the phone and is joined to this Companion's own HTTPS server, so the certificate,
//! the pairing and each phone's grant count as they do over Wi-Fi. The cable only replaces the network. The other
//! side is `Android/core/.../CableLink.kt`.
//!
//! One packet of the pipe is one frame of 10 bytes and up to `MOST` bytes of data:
//! kind (1), 0 (1), session (2), connection (4), length (2). Numbers are big-endian. One extra byte may follow, so
//! that no packet is a multiple of USB's own packet size, which some phones can't tell from an unfinished one.

use std::collections::{HashMap, HashSet, VecDeque};
use std::io::{self, Read, Write};
use std::net::{Shutdown, SocketAddr, TcpStream};
use std::path::PathBuf;
use std::sync::atomic::{AtomicBool, AtomicU32, Ordering};
use std::sync::{Arc, Condvar, Mutex, MutexGuard, OnceLock};
use std::thread;
use std::time::{Duration, Instant};

use crate::phone_tunnel::SharedPhoneTunnels;

/// Most bytes in one packet. One less than Android's own buffer, so each packet ends itself.
pub(crate) const PACKET: usize = 16_383;
const HEAD: usize = 10;
const MOST: usize = PACKET - HEAD - 1;
/// How much one side may send on a connection before the other has taken it.
const WINDOW: u32 = 1 << 20;
const MOST_CONNECTIONS: usize = 64;
const PING: Duration = Duration::from_secs(5);
/// Nothing heard for this long: the app on the phone is gone, and it's asked to begin again.
const SILENCE: Duration = Duration::from_secs(20);

/// How long the app may take before the window says what to do.
const PATIENCE: Duration = Duration::from_secs(12);
const NO_APP: &str = "The phone is on the cable, but NewExplorer on it doesn't answer. Open NewExplorer on the phone and allow the cable when it asks.";

/// How long the phone's own connections may take on a cable that works. Its app makes them at once.
const JOINING: Duration = Duration::from_secs(5);
const HOW_ON: &str = "open NewExplorer on the phone, tap the link at the top, then Open this phone on a PC, then Turn on.";

const HELLO: u8 = 0;
const OPEN: u8 = 1;
const DATA: u8 = 2;
const END: u8 = 3;
const RESET: u8 = 4;
const TAKEN: u8 = 5;
const ASK: u8 = 6;
const ANSWER: u8 = 7;
const AGAIN: u8 = 8;

/// The pipe to the phone's app. `send` waits for room, and `recv` gives None when nothing came in time.
pub(crate) trait Pipe: Send + Sync {
    fn send(&self, packet: &[u8]) -> io::Result<()>;
    fn recv(&self, wait: Duration) -> io::Result<Option<Vec<u8>>>;
    /// Nothing that was sent still waits for the phone to read it.
    fn idle(&self) -> bool;
    /// Ends both waiting calls.
    fn close(&self);
}

fn held<T>(m: &Mutex<T>) -> MutexGuard<'_, T> {
    m.lock().unwrap_or_else(|p| p.into_inner())
}

// MARK: - What the window shows

/// Where the cable stands.
#[derive(Clone, Copy, Debug, Default, PartialEq)]
pub(crate) enum Stage {
    /// No Android phone on a cable.
    #[default]
    Unplugged,
    /// One is there, and it wasn't asked to use the cable.
    Plugged,
    /// The phone was asked, and its app hasn't answered yet.
    Asking,
    /// The phone's app and this PC talk over the cable.
    On,
    /// It can't be used. The note says why.
    Failed,
}

#[derive(Clone, Debug, Default)]
struct Shown {
    stage: Stage,
    phone: String,
    note: String,
}

#[derive(Default)]
struct Hub {
    shown: Mutex<Shown>,
    /// What the person last asked for in the window, until the watcher takes it.
    wish: Mutex<Option<bool>>,
    changed: Condvar,
}

fn hub() -> &'static Hub {
    static HUB: OnceLock<Hub> = OnceLock::new();
    HUB.get_or_init(Hub::default)
}

pub(crate) fn show(stage: Stage, phone: &str, note: &str) {
    let mut now = held(&hub().shown);
    if now.stage == stage && now.note == note && now.phone == phone {
        return;
    }
    if now.stage != stage || !note.is_empty() {
        crate::nxlog::log(&format!("USB cable to an Android phone: {stage:?}{}{note}", if note.is_empty() { "" } else { ". " }));
    }
    *now = Shown { stage, phone: phone.to_string(), note: note.to_string() };
}

/// For the window: `used` is true while the phone's connections to this PC go through the cable.
pub fn status(tunnels: &crate::phone_tunnel::PhoneTunnels) -> serde_json::Value {
    let now = held(&hub().shown).clone();
    let stage = match now.stage {
        Stage::Unplugged => "unplugged",
        Stage::Plugged => "plugged",
        Stage::Asking => "asking",
        Stage::On => "on",
        Stage::Failed => "failed",
    };
    let used = now.stage == Stage::On && tunnels.present_phone().is_some_and(|p| p.cable);
    serde_json::json!({ "stage": stage, "phone": now.phone, "note": now.note, "used": used, "page": page() })
}

/// Changes with the page of the window, so one that stayed open during an update knows that it's old.
fn page() -> u32 {
    static PAGE: OnceLock<u32> = OnceLock::new();
    // FNV-1a. Nobody has to be kept from making two pages with the same number.
    *PAGE.get_or_init(|| crate::usb_bridge::page_bytes().iter().fold(0x811c9dc5, |h, b| (h ^ *b as u32).wrapping_mul(0x01000193)))
}

/// Someone chose the cable, or Wi-Fi instead, in the window.
pub fn choose(cable: bool) {
    *held(&hub().wish) = Some(cable);
    hub().changed.notify_all();
}

/// Waits for a choice, `wait` at most.
pub(crate) fn wish(wait: Duration) -> Option<bool> {
    let mut wish = held(&hub().wish);
    if wish.is_none() {
        wish = hub().changed.wait_timeout(wish, wait).unwrap_or_else(|p| p.into_inner()).0;
    }
    wish.take()
}

/// Someone asked for Wi-Fi back. The wish stays for the watcher.
pub(crate) fn wants_off() -> bool {
    *held(&hub().wish) == Some(false)
}

// MARK: - Connections over the pipe

/// What the PC says about itself, and where the phone's connections go.
#[derive(Clone)]
pub struct CableConfig {
    pub hostname: String,
    pub fingerprint: String,
    /// The HTTPS server, on this PC's loopback.
    pub server: SocketAddr,
    pub tunnels: SharedPhoneTunnels,
    /// Remembers the phones that were told to use the cable.
    pub memory: Option<PathBuf>,
}

struct Line {
    tcp: TcpStream,
    inner: Mutex<LineState>,
    changed: Condvar,
}

#[derive(Default)]
struct LineState {
    /// From the phone, not yet given to the server.
    queue: VecDeque<Vec<u8>>,
    queued: usize,
    ended: bool,
    /// What may still be sent to the phone.
    room: u32,
    over: bool,
}

impl Line {
    fn stop(&self) {
        held(&self.inner).over = true;
        self.changed.notify_all();
        let _ = self.tcp.shutdown(Shutdown::Both);
    }
}

/// What the phone's app says about its files, in its HELLO. It says it again when that changes.
#[derive(Clone, Copy, Debug, Default, PartialEq)]
enum Share {
    /// Phone app 0.1.84 doesn't say.
    #[default]
    Unsaid,
    /// This PC may open the phone, and the app connects for that.
    On,
    /// The person didn't turn it on.
    Off,
    /// The phone never paired with this PC, or forgot it.
    Unpaired,
    /// This PC turned the phone's connections away.
    Refused,
}

fn share_of(hello: &[u8]) -> Share {
    let said = serde_json::from_slice::<serde_json::Value>(hello).unwrap_or_default();
    match said["share"].as_str() {
        Some("on") => Share::On,
        Some("off") => Share::Off,
        Some("unpaired") => Share::Unpaired,
        Some("refused") => Share::Refused,
        _ => Share::Unsaid,
    }
}

/// For a cable that works while none of the phone's connections is here: what is missing, and what to press.
fn missing(share: Share) -> String {
    match share {
        Share::Off => format!("The cable works, but the phone doesn't let this PC open its files yet. To allow it, {HOW_ON}"),
        Share::Unsaid => format!("The cable works, but the phone's files aren't here. If this PC may not open them yet, {HOW_ON}"),
        Share::Unpaired => "The cable works, but the phone isn't paired with this PC. On the phone, choose Add a PC or server and scan the code in Settings here, under Connections.".into(),
        Share::Refused => "The cable works, but this PC was told not to let this phone in. Open Manage trust and press Connect for it, or pair it again.".into(),
        Share::On => "The cable works, but the phone's files aren't here yet. Keep NewExplorer open on the phone. If this stays, press Switch to Wi-Fi.".into(),
    }
}

struct Session {
    number: u16,
    share: Mutex<Share>,
    /// Connections that the phone began, for the log.
    begun: AtomicU32,
    pipe: Arc<dyn Pipe>,
    lines: Mutex<HashMap<u32, Arc<Line>>>,
}

fn frame(kind: u8, session: u16, line: u32, data: &[u8]) -> Vec<u8> {
    let mut out = Vec::with_capacity(HEAD + data.len() + 1);
    out.extend_from_slice(&[kind, 0]);
    out.extend_from_slice(&session.to_be_bytes());
    out.extend_from_slice(&line.to_be_bytes());
    out.extend_from_slice(&(data.len() as u16).to_be_bytes());
    out.extend_from_slice(data);
    if out.len() % 64 == 0 {
        out.push(0);
    }
    out
}

struct Frame<'a> {
    kind: u8,
    session: u16,
    line: u32,
    data: &'a [u8],
}

fn parse(packet: &[u8]) -> Option<Frame<'_>> {
    let head = packet.get(..HEAD)?;
    let len = u16::from_be_bytes([head[8], head[9]]) as usize;
    let rest = &packet[HEAD..];
    // Whole, with at most the one extra byte.
    (rest.len() == len || rest.len() == len + 1).then(|| Frame {
        kind: head[0],
        session: u16::from_be_bytes([head[2], head[3]]),
        line: u32::from_be_bytes([head[4], head[5], head[6], head[7]]),
        data: &rest[..len],
    })
}

impl Session {
    fn send(&self, kind: u8, line: u32, data: &[u8]) -> io::Result<()> {
        self.pipe.send(&frame(kind, self.number, line, data))
    }

    fn forget(&self, id: u32) {
        held(&self.lines).remove(&id);
    }

    fn open(self: &Arc<Self>, id: u32, cfg: &CableConfig) {
        let refused = {
            let lines = held(&self.lines);
            lines.contains_key(&id) || lines.len() >= MOST_CONNECTIONS
        };
        let tcp = if refused { None } else { TcpStream::connect_timeout(&cfg.server, Duration::from_secs(3)).ok() };
        let Some((tcp, reader, writer, port)) = tcp.and_then(|t| {
            let _ = t.set_nodelay(true);
            Some((t.try_clone().ok()?, t.try_clone().ok()?, t.try_clone().ok()?, t.local_addr().ok()?.port()))
        }) else {
            let _ = self.send(RESET, id, &[]);
            return;
        };
        self.begun.fetch_add(1, Ordering::Relaxed);
        cfg.tunnels.cable_port(port, true);
        let line = Arc::new(Line { tcp, inner: Mutex::new(LineState { room: WINDOW, ..Default::default() }), changed: Condvar::new() });
        held(&self.lines).insert(id, line.clone());
        let up = {
            let (session, line) = (self.clone(), line.clone());
            thread::spawn(move || session.to_server(id, &line, writer))
        };
        let (session, tunnels) = (self.clone(), cfg.tunnels.clone());
        thread::spawn(move || {
            session.to_phone(id, &line, reader);
            let _ = up.join();
            session.forget(id);
            tunnels.cable_port(port, false);
        });
    }

    fn to_server(&self, id: u32, line: &Line, mut tcp: TcpStream) {
        let mut taken = 0u32;
        let mut first = true;
        loop {
            let next = {
                let mut s = held(&line.inner);
                loop {
                    if s.over {
                        return;
                    }
                    if let Some(next) = s.queue.pop_front() {
                        s.queued -= next.len();
                        break Some(next);
                    }
                    if s.ended {
                        break None;
                    }
                    s = line.changed.wait(s).unwrap_or_else(|p| p.into_inner());
                }
            };
            let Some(next) = next else {
                let _ = tcp.shutdown(Shutdown::Write);
                return;
            };
            // The server takes plain HTTP from this PC itself. From a phone it's TLS or nothing, on the cable too.
            let plain = std::mem::take(&mut first) && next.first() != Some(&0x16);
            if plain || tcp.write_all(&next).is_err() {
                let _ = self.send(RESET, id, &[]);
                line.stop();
                return;
            }
            taken += next.len() as u32;
            if taken >= WINDOW / 4 {
                let _ = self.send(TAKEN, id, &taken.to_be_bytes());
                taken = 0;
            }
        }
    }

    fn to_phone(&self, id: u32, line: &Line, mut tcp: TcpStream) {
        let mut chunk = vec![0u8; MOST];
        loop {
            let room = {
                let mut s = held(&line.inner);
                while s.room == 0 && !s.over {
                    s = line.changed.wait(s).unwrap_or_else(|p| p.into_inner());
                }
                if s.over {
                    return;
                }
                (s.room as usize).min(MOST)
            };
            match tcp.read(&mut chunk[..room]) {
                Ok(0) => {
                    let _ = self.send(END, id, &[]);
                    return;
                }
                Ok(n) => {
                    held(&line.inner).room -= n as u32;
                    if self.send(DATA, id, &chunk[..n]).is_err() {
                        return line.stop();
                    }
                }
                Err(e) if e.kind() == io::ErrorKind::Interrupted => {}
                Err(_) => {
                    if !held(&line.inner).over {
                        let _ = self.send(RESET, id, &[]);
                    }
                    return line.stop();
                }
            }
        }
    }

    /// False when the phone breaks the rules, and the session can't go on.
    fn take(self: &Arc<Self>, f: Frame<'_>, cfg: &CableConfig) -> bool {
        let line = held(&self.lines).get(&f.line).cloned();
        match (f.kind, line) {
            (OPEN, _) => self.open(f.line, cfg),
            (DATA, Some(line)) => {
                let mut s = held(&line.inner);
                if s.ended || s.queued + f.data.len() > WINDOW as usize {
                    return false;
                }
                s.queued += f.data.len();
                s.queue.push_back(f.data.to_vec());
                line.changed.notify_all();
            }
            (END, Some(line)) => {
                held(&line.inner).ended = true;
                line.changed.notify_all();
            }
            (RESET, Some(line)) => line.stop(),
            (TAKEN, Some(line)) => {
                let Ok(n) = f.data.try_into().map(u32::from_be_bytes) else { return false };
                let mut s = held(&line.inner);
                s.room = s.room.saturating_add(n).min(WINDOW);
                line.changed.notify_all();
            }
            (ASK, _) => {
                let _ = self.send(ANSWER, 0, &[]);
            }
            (HELLO, _) => *held(&self.share) = share_of(f.data),
            // For a connection that just ended here.
            (DATA | END | RESET | TAKEN | ANSWER, _) => {}
            _ => return false,
        }
        true
    }

    fn end(&self) {
        for line in held(&self.lines).drain() {
            line.1.stop();
        }
    }
}

fn next_session() -> u16 {
    let mut raw = [0u8; 2];
    let _ = crate::crypto::fill_random(&mut raw);
    u16::from_be_bytes(raw).max(1)
}

/// Talks to the phone's app until the pipe ends or `stop` says so. The app may close and come back meanwhile.
pub(crate) fn run(pipe: Arc<dyn Pipe>, cfg: &CableConfig, phone: &str, stop: &dyn Fn() -> bool) {
    let hello = serde_json::json!({ "nx": 1, "pc": cfg.hostname, "pin": cfg.fingerprint }).to_string();
    let mut before = 0;
    'sessions: while !stop() {
        let mut number = next_session();
        while number == before {
            number = next_session();
        }
        before = number;
        let session = Arc::new(Session { number, share: Mutex::default(), begun: AtomicU32::new(0), pipe: pipe.clone(), lines: Mutex::default() });
        show(Stage::Asking, phone, "");
        // What the last session left behind goes first, whenever the app reads it.
        while !pipe.idle() {
            if stop() {
                break 'sessions;
            }
            thread::sleep(Duration::from_millis(50));
        }
        if session.send(HELLO, 0, hello.as_bytes()).is_err() {
            break;
        }
        let (mut said, mut again) = (Instant::now(), false);
        let since = Instant::now();
        loop {
            match pipe.recv(Duration::from_millis(500)) {
                Err(_) => break 'sessions,
                Ok(Some(p)) => match parse(&p) {
                    Some(f) if f.kind == HELLO && f.session == number => {
                        *held(&session.share) = share_of(f.data);
                        break;
                    }
                    // The app just began, and doesn't know which session this is.
                    Some(f) if f.kind == AGAIN => again = true,
                    _ => {}
                },
                Ok(None) => {}
            }
            if stop() {
                break 'sessions;
            }
            if since.elapsed() > PATIENCE {
                show(Stage::Asking, phone, NO_APP);
            }
            // An app that ended after it read the question gets it again. One that never ran finds it waiting.
            if (again || said.elapsed() > PING) && pipe.idle() {
                if session.send(HELLO, 0, hello.as_bytes()).is_err() {
                    break 'sessions;
                }
                (said, again) = (Instant::now(), false);
            }
        }
        show(Stage::On, phone, "");
        let (mut heard, mut asked) = (Instant::now(), Instant::now());
        // The cable alone shows nothing: the phone's own connections have to come over it.
        let mut away = Instant::now();
        let mut before_note = Share::Unsaid;
        let gone = loop {
            match pipe.recv(Duration::from_secs(1)) {
                Err(_) => break true,
                Ok(Some(p)) => match parse(&p) {
                    Some(f) if f.kind == AGAIN => break false,
                    Some(f) if f.session == number => {
                        heard = Instant::now();
                        if !session.take(f, cfg) {
                            break false;
                        }
                    }
                    Some(_) => {}
                    None => break false,
                },
                Ok(None) => {}
            }
            if stop() {
                break true;
            }
            if heard.elapsed() > SILENCE {
                break false;
            }
            let share = *held(&session.share);
            if cfg.tunnels.present_phone().is_some() {
                away = Instant::now();
                show(Stage::On, phone, "");
            } else if away.elapsed() > JOINING || share != before_note {
                if share != Share::On || away.elapsed() > PATIENCE {
                    show(Stage::On, phone, &missing(share));
                } else {
                    show(Stage::On, phone, "");
                }
            }
            before_note = share;
            if asked.elapsed() > PING {
                asked = Instant::now();
                // With the pipe full, the phone isn't reading, and one more question wouldn't get an answer.
                if pipe.idle() && session.send(ASK, 0, &[]).is_err() {
                    break true;
                }
            }
        };
        session.end();
        let told = *held(&session.share);
        crate::nxlog::log(&format!("USB cable: the phone's app is gone. Sharing: {told:?}, connections: {}", session.begun.load(Ordering::Relaxed)));
        if gone {
            break;
        }
    }
    pipe.close();
}

// MARK: - The phones that use the cable by themselves

/// The phones someone chose the cable for, by the number they give over USB. They're asked again when they're plugged in.
pub(crate) struct Memory {
    file: Option<PathBuf>,
    phones: HashSet<String>,
}

impl Memory {
    pub fn load(file: Option<PathBuf>) -> Self {
        let phones = file.as_ref().and_then(|f| std::fs::read_to_string(f).ok()).unwrap_or_default();
        Memory { file, phones: phones.lines().filter(|l| !l.is_empty()).map(str::to_string).collect() }
    }

    pub fn has(&self, serial: &str) -> bool {
        self.phones.contains(serial)
    }

    pub fn set(&mut self, serial: &str, cable: bool) {
        let changed = if cable { self.phones.insert(serial.to_string()) } else { self.phones.remove(serial) };
        if let (true, Some(file)) = (changed && !serial.is_empty(), &self.file) {
            let _ = std::fs::write(file, self.phones.iter().map(|p| format!("{p}\n")).collect::<String>());
        }
    }
}

// MARK: - A pipe for the tests

/// Packets over a local connection, each with its length in front. For tests with the Android app's own code.
pub(crate) struct TestPipe {
    tcp: Mutex<TcpStream>,
    out: Mutex<TcpStream>,
    shut: TcpStream,
}

impl TestPipe {
    pub fn new(tcp: TcpStream) -> io::Result<Self> {
        tcp.set_nodelay(true)?;
        Ok(TestPipe { out: Mutex::new(tcp.try_clone()?), shut: tcp.try_clone()?, tcp: Mutex::new(tcp) })
    }
}

impl Pipe for TestPipe {
    fn send(&self, packet: &[u8]) -> io::Result<()> {
        let mut out = held(&self.out);
        out.write_all(&(packet.len() as u16).to_be_bytes())?;
        out.write_all(packet)
    }

    fn recv(&self, wait: Duration) -> io::Result<Option<Vec<u8>>> {
        let mut tcp = held(&self.tcp);
        let mut len = [0u8; 2];
        tcp.set_read_timeout(Some(wait))?;
        match tcp.peek(&mut len) {
            Ok(0) => return Err(io::ErrorKind::UnexpectedEof.into()),
            Ok(_) => {}
            Err(e) if matches!(e.kind(), io::ErrorKind::WouldBlock | io::ErrorKind::TimedOut) => return Ok(None),
            Err(e) => return Err(e),
        }
        tcp.set_read_timeout(None)?;
        tcp.read_exact(&mut len)?;
        let mut packet = vec![0u8; u16::from_be_bytes(len) as usize];
        tcp.read_exact(&mut packet)?;
        Ok(Some(packet))
    }

    fn idle(&self) -> bool {
        true
    }

    fn close(&self) {
        let _ = self.shut.shutdown(Shutdown::Both);
    }
}

/// `--cable-loopback PORT`: the test's phone waits at this port of the loopback. Plugged in while something listens there.
pub fn watch_loopback(port: u16, cfg: CableConfig, stop: Arc<AtomicBool>) {
    thread::spawn(move || {
        while !stop.load(Ordering::Relaxed) {
            if let Ok(pipe) = TcpStream::connect(("127.0.0.1", port)).and_then(TestPipe::new) {
                run(Arc::new(pipe), &cfg, "Test phone", &|| stop.load(Ordering::Relaxed));
            }
            show(Stage::Unplugged, "", "");
            thread::sleep(Duration::from_millis(150));
        }
    });
}

#[cfg(test)]
mod tests {
    use super::*;
    use std::net::TcpListener;

    #[test]
    fn a_frame_says_its_own_length() {
        for len in 0..=MOST {
            let packet = frame(DATA, 0xBEEF, 7, &vec![9; len]);
            assert!(packet.len() % 64 != 0 && packet.len() <= PACKET, "{len}");
            let f = parse(&packet).unwrap();
            assert_eq!((f.kind, f.session, f.line, f.data.len()), (DATA, 0xBEEF, 7, len));
        }
        let packet = frame(DATA, 1, 7, b"hello");
        assert!(parse(&packet[..12]).is_none() && parse(&packet[..5]).is_none());
        assert!(parse(&[&packet[..], b"xx"].concat()).is_none());
    }

    /// A phone that keeps to nothing: the PC keeps its limits, and the server sees no plain request.
    #[test]
    fn a_phone_that_breaks_the_rules_gets_nowhere() {
        let door = TcpListener::bind("127.0.0.1:0").unwrap();
        let server = TcpListener::bind("127.0.0.1:0").unwrap();
        let phone = TestPipe::new(TcpStream::connect(door.local_addr().unwrap()).unwrap()).unwrap();
        let pc: Arc<dyn Pipe> = Arc::new(TestPipe::new(door.accept().unwrap().0).unwrap());
        let cfg = CableConfig {
            hostname: "pc".into(), fingerprint: "AA".into(), server: server.local_addr().unwrap(),
            tunnels: crate::phone_tunnel::PhoneTunnels::new(), memory: None,
        };
        let tunnels = cfg.tunnels.clone();
        let run = thread::spawn(move || run(pc, &cfg, "test", &|| false));
        let next = |kind: u8| loop {
            let p = phone.recv(Duration::from_secs(10)).unwrap().expect("an answer");
            let f = parse(&p).unwrap();
            if f.kind == kind {
                return (f.session, f.line);
            }
        };
        let (session, _) = next(HELLO);
        phone.send(&frame(HELLO, session, 0, b"{}")).unwrap();
        // Plain HTTP: the server gets the connection and not one byte.
        phone.send(&frame(OPEN, session, 1, &[])).unwrap();
        let (mut got, from) = server.accept().unwrap();
        // Known before the first byte of the phone goes on, which may be a moment after the server took the connection.
        let until = Instant::now() + Duration::from_secs(5);
        while !tunnels.is_cable_port(from.port()) {
            assert!(Instant::now() < until);
            thread::sleep(Duration::from_millis(1));
        }
        phone.send(&frame(DATA, session, 1, b"GET / HTTP/1.1\r\n\r\n")).unwrap();
        assert_eq!(next(RESET), (session, 1));
        let mut all = Vec::new();
        let _ = got.read_to_end(&mut all);
        assert!(all.is_empty());
        // More than the window, while the server reads nothing: the session starts over instead of filling the memory.
        phone.send(&frame(OPEN, session, 2, &[])).unwrap();
        let _held = server.accept().unwrap();
        for _ in 0..(8 * WINDOW as usize / MOST) {
            let _ = phone.send(&frame(DATA, session, 2, &[0x16; MOST]));
        }
        assert_ne!(next(HELLO).0, session);
        phone.close();
        run.join().unwrap();
    }

    #[test]
    fn says_what_the_phone_still_needs() {
        assert_eq!(share_of(br#"{"nx":1,"share":"off"}"#), Share::Off);
        assert_eq!(share_of(br#"{"nx":1}"#), Share::Unsaid);
        assert_eq!(share_of(b"what"), Share::Unsaid);
        for share in [Share::Unsaid, Share::On, Share::Off, Share::Unpaired, Share::Refused] {
            assert!(missing(share).starts_with("The cable works, but"));
        }
    }

    #[test]
    fn remembers_who_uses_the_cable() {
        let file = std::env::temp_dir().join(format!("nx-cable-{}", std::process::id()));
        let mut memory = Memory::load(Some(file.clone()));
        memory.set("R5", true);
        memory.set("", true);
        assert!(Memory::load(Some(file.clone())).has("R5"));
        memory.set("R5", false);
        assert!(!Memory::load(Some(file.clone())).has("R5"));
        std::fs::remove_file(file).unwrap();
    }
}
