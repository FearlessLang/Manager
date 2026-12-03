use std::fs::{self, File, OpenOptions};
use std::io::{Read, Write};
use std::net::TcpListener;
use std::path::{Path, PathBuf};
use std::process::{Command, Output};
use std::thread;

fn layout(name: &str) -> PathBuf {
    let root = std::env::temp_dir().join(format!("fearless_message_{}_{}", name, std::process::id()));
    let _ = fs::remove_dir_all(&root);
    fs::create_dir_all(root.join("programs")).unwrap();
    fs::create_dir_all(root.join("fearless_projects")).unwrap();
    fs::copy(env!("CARGO_BIN_EXE_fearlessMessage"), program(&root)).unwrap();
    root
}

fn program(root: &Path) -> PathBuf {
    root.join("programs").join(format!("fearlessMessage{}", std::env::consts::EXE_SUFFIX))
}

fn run(root: &Path, args: &[&str]) -> Output {
    Command::new(program(root)).args(args).output().unwrap()
}

fn lock_file(root: &Path, port: u16) -> File {
    fs::create_dir_all(root.join("manager")).unwrap();
    OpenOptions::new().read(true).write(true).create(true).truncate(false).open(root.join("manager").join(format!("single_manager_at_{port}.lock"))).unwrap()
}

#[cfg(windows)]
fn take(file: &File) {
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
    let mut overlapped = Overlapped { internal: 0, internal_high: 0, offset: 0, offset_high: 0, event: core::ptr::null_mut() };
    assert!(unsafe { LockFileEx(file.as_raw_handle() as _, 3, 0, u32::MAX, u32::MAX, &mut overlapped) } != 0);
}

#[cfg(unix)]
fn take(file: &File) {
    use std::os::unix::io::AsRawFd;
    let mut lock: libc::flock = unsafe { core::mem::zeroed() };
    lock.l_type = libc::F_WRLCK as _;
    lock.l_whence = libc::SEEK_SET as _;
    assert!(unsafe { libc::fcntl(file.as_raw_fd(), libc::F_SETLK, &lock) } == 0);
}

#[test]
fn sends_the_argument_and_prints_the_answer() {
    let root = layout("send");
    let listener = TcpListener::bind(("127.0.0.1", 0)).unwrap();
    let file = lock_file(&root, listener.local_addr().unwrap().port());
    take(&file);
    let manager = thread::spawn(move || {
        let (mut connection, _) = listener.accept().unwrap();
        let mut received = Vec::new();
        let mut byte = [0u8; 1];
        while connection.read(&mut byte).unwrap() == 1 && byte[0] != 0 {
            received.push(byte[0]);
        }
        connection.write_all(b"\0Applied\n\0{\"a\": \"b\0\0c\"}").unwrap();
        received
    });
    let output = run(&root, &["Kind Name(hello) code"]);
    assert_eq!(manager.join().unwrap(), b"Kind Name(hello) code");
    assert_eq!(output.stdout, b"\0Applied\n\0{\"a\": \"b\0\0c\"}");
    assert_eq!(output.stderr, b"");
    assert_eq!(output.status.code(), Some(0));
}

#[test]
fn quit_with_no_manager_folder_prints_applied() {
    let root = layout("quit");
    let output = run(&root, &["Quit"]);
    assert_eq!(output.stdout, b"\0Applied\n\0");
    assert_eq!(output.status.code(), Some(0));
}

#[test]
fn a_lock_file_that_no_process_holds_is_not_reachable() {
    let root = layout("unheld");
    drop(lock_file(&root, 9));
    let output = run(&root, &["Quit"]);
    assert_eq!(output.stdout, b"\0Applied\n\0");
}

#[test]
fn not_one_argument_is_an_error() {
    let root = layout("arguments");
    for args in [&[][..], &["Names", "Metadata"][..]] {
        let output = run(&root, args);
        assert_eq!(output.stdout, b"");
        assert_eq!(String::from_utf8(output.stderr).unwrap().trim_end(), format!("fearlessMessage takes exactly one argument, the Message; the arguments are {}.", args.len()));
        assert_eq!(output.status.code(), Some(1));
    }
}

#[test]
fn no_manager_program_to_start_is_an_error() {
    let root = layout("no_program");
    let output = run(&root, &["Names"]);
    assert_eq!(output.stdout, b"");
    assert_eq!(String::from_utf8(output.stderr).unwrap().trim_end(), "The Fearless manager is not reachable: fearlessManager did not start listening within one minute.");
    assert_eq!(output.status.code(), Some(1));
}
