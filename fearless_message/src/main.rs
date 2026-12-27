#![cfg_attr(windows, windows_subsystem = "windows")]
use std::env;
use std::ffi::OsStr;
use std::fs::{self, File, OpenOptions};
use std::io::{self, Read, Write};
use std::net::{Ipv4Addr, TcpStream};
use std::path::Path;
use std::process::{exit, Command, Stdio};
use std::thread::sleep;
use std::time::{Duration, Instant};

fn main() {
    console();
    let args: Vec<_> = env::args_os().skip(1).collect();
    if args.len() != 1 {
        fail(&format!("fearlessMessage takes exactly one argument, the Message; the arguments are {}.", args.len()));
    }
    let message = opened(&args[0]).unwrap_or_else(|| args[0].to_string_lossy().into_owned());
    let exe = env::current_exe().unwrap().canonicalize().unwrap();
    let programs = exe.parent().unwrap();
    let folder = exe.ancestors().find(|a| a.join("fearless_projects").is_dir()).expect("Broken Environment").join("manager");
    let port = reachable(&folder).unwrap_or_else(|| start(&message, programs, &folder));
    send(&message, port);
}

/// The desk starts this program with the path of the file that a person opens. No Message is an absolute path.
fn opened(argument: &OsStr) -> Option<String> {
    let hex = |bytes: Vec<u8>| bytes.iter().map(|b| format!("{b:02X}")).collect::<String>();
    Path::new(argument).is_absolute().then(|| format!("Open Base16:{}", hex(bytes(argument))))
}

#[cfg(windows)]
fn bytes(path: &OsStr) -> Vec<u8> {
    use std::os::windows::ffi::OsStrExt;
    path.encode_wide().flat_map(u16::to_le_bytes).collect()
}

#[cfg(unix)]
fn bytes(path: &OsStr) -> Vec<u8> {
    use std::os::unix::ffi::OsStrExt;
    path.as_bytes().to_vec()
}

/// A program with no console of its own opens no window when the desk starts it; started from a terminal, it prints there.
#[cfg(windows)]
fn console() {
    use std::os::windows::io::AsRawHandle;
    #[link(name = "kernel32")]
    extern "system" {
        fn AttachConsole(process: u32) -> i32;
    }
    let parent = u32::MAX;
    if io::stdout().as_raw_handle().is_null() {
        unsafe { AttachConsole(parent) };
    }
}

#[cfg(unix)]
fn console() {}

fn fail(text: &str) -> ! {
    eprintln!("{text}");
    exit(1)
}

fn start(message: &str, programs: &Path, folder: &Path) -> u16 {
    if message == "Quit" {
        print(b"\0Applied\n\0");
        exit(0);
    }
    let mut manager = Command::new(programs.join(format!("fearlessManager{}", env::consts::EXE_SUFFIX)));
    manager.stdin(Stdio::null()).stdout(Stdio::null()).stderr(Stdio::null());
    // On Linux a program built by jpackage marks the programs it starts with _JPACKAGE_ variables:
    // a fearlessManager that inherits them takes its arguments as the options of a Java runtime that is already configured, and ends.
    env::vars_os().filter(|(name, _)| name.to_string_lossy().starts_with("_JPACKAGE_")).for_each(|(name, _)| {
        manager.env_remove(name);
    });
    detach(&mut manager);
    manager.spawn().expect("Broken Environment");
    let end = Instant::now() + Duration::from_secs(60);
    while Instant::now() < end {
        if let Some(port) = reachable(folder) {
            return port;
        }
        sleep(Duration::from_millis(50));
    }
    fail("The Fearless manager is not reachable: fearlessManager did not start listening within one minute.")
}

fn send(message: &str, port: u16) {
    let Ok(mut connection) = TcpStream::connect((Ipv4Addr::LOCALHOST, port)) else {
        fail(&format!("The Fearless manager is not reachable: the connection to the port {port} of this computer was refused."))
    };
    connection.write_all(message.as_bytes()).and_then(|_| connection.write_all(&[0])).unwrap();
    let mut buffer = [0u8; 8192];
    loop {
        match connection.read(&mut buffer) {
            Ok(0) | Err(_) => return,
            Ok(n) => print(&buffer[..n]),
        }
    }
}

fn print(bytes: &[u8]) {
    let mut out = io::stdout().lock();
    if out.write_all(bytes).and_then(|_| out.flush()).is_err() {
        exit(0);
    }
}

fn reachable(folder: &Path) -> Option<u16> {
    fs::read_dir(folder).ok()?.flatten().find_map(|entry| {
        let name = entry.file_name();
        let port = name.to_str()?.strip_prefix("single_manager_at_")?.strip_suffix(".lock")?.parse().ok()?;
        let file = OpenOptions::new().read(true).write(true).open(entry.path()).ok()?;
        held(&file).then_some(port)
    })
}

#[cfg(windows)]
fn held(file: &File) -> bool {
    use std::os::windows::io::AsRawHandle;
    #[repr(C)]
    struct Overlapped {
        internal: usize,
        internal_high: usize,
        offset: u32,
        offset_high: u32,
        event: *mut core::ffi::c_void,
    }
    #[link(name = "kernel32")]
    extern "system" {
        fn LockFileEx(file: *mut core::ffi::c_void, flags: u32, reserved: u32, low: u32, high: u32, overlapped: *mut Overlapped) -> i32;
    }
    let exclusive_fail_immediately = 3;
    let mut overlapped = Overlapped { internal: 0, internal_high: 0, offset: 0, offset_high: 0, event: core::ptr::null_mut() };
    unsafe { LockFileEx(file.as_raw_handle() as _, exclusive_fail_immediately, 0, u32::MAX, u32::MAX, &mut overlapped) == 0 }
}

#[cfg(unix)]
fn held(file: &File) -> bool {
    use std::os::unix::io::AsRawFd;
    let mut lock: libc::flock = unsafe { core::mem::zeroed() };
    lock.l_type = libc::F_WRLCK as _;
    lock.l_whence = libc::SEEK_SET as _;
    unsafe { libc::fcntl(file.as_raw_fd(), libc::F_GETLK, &mut lock) == 0 && lock.l_type != libc::F_UNLCK as _ }
}

#[cfg(windows)]
fn detach(command: &mut Command) {
    use std::os::windows::io::AsRawHandle;
    use std::os::windows::process::CommandExt;
    extern "system" {
        fn SetHandleInformation(handle: *mut core::ffi::c_void, mask: u32, flags: u32) -> i32;
    }
    // The manager lives longer than this process, and a process inherits every inheritable handle:
    // a manager that inherits the output of this process keeps that output open for the program that reads the answer.
    let inherit = 1;
    for handle in [std::io::stdin().as_raw_handle(), std::io::stdout().as_raw_handle(), std::io::stderr().as_raw_handle()] {
        unsafe { SetHandleInformation(handle as *mut core::ffi::c_void, inherit, 0) };
    }
    let detached_new_process_group = 0x8 | 0x200;
    command.creation_flags(detached_new_process_group);
}

#[cfg(unix)]
fn detach(command: &mut Command) {
    use std::os::unix::process::CommandExt;
    command.process_group(0);
}
