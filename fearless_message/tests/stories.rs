use std::fs::{self, File, OpenOptions};
use std::io::{Read, Write};
use std::net::TcpListener;
use std::path::{Path, PathBuf};
use std::process::{Command, Output};
use std::sync::Mutex;
use std::thread;

static STARTING: Mutex<()> = Mutex::new(());

fn layout(name: &str) -> PathBuf {
    let root = Path::new(env!("CARGO_TARGET_TMPDIR")).join(name);
    let _ = fs::remove_dir_all(&root);
    fs::create_dir_all(programs(&root)).unwrap();
    fs::create_dir_all(root.join("fearless_projects")).unwrap();
    let _held = STARTING.lock();
    fs::copy(env!("CARGO_BIN_EXE_fearlessMessage"), program(&root)).unwrap();
    root
}

fn programs(root: &Path) -> PathBuf {
    root.join(if cfg!(target_os = "macos") { "Fearless.app/Contents/MacOS" } else { "programs" })
}

fn program(root: &Path) -> PathBuf {
    programs(root).join(format!("fearlessMessage{}", std::env::consts::EXE_SUFFIX))
}

fn run(root: &Path, args: &[&str]) -> Output {
    let _held = STARTING.lock();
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

fn received_for(name: &str, argument: &std::ffi::OsStr) -> String {
    let root = layout(name);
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
        connection.write_all(b"\0Applied\n\0").unwrap();
        received
    });
    let output = {
        let _held = STARTING.lock();
        Command::new(program(&root)).arg(argument).output().unwrap()
    };
    assert_eq!(output.stdout, b"\0Applied\n\0");
    String::from_utf8(manager.join().unwrap()).unwrap()
}

#[test]
fn a_path_is_sent_as_open() {
    let (path, sent) = if cfg!(windows) { ("C:\\a b.foo", "Open Base16:43003A005C006100200062002E0066006F006F00") } else { ("/a b.foo", "Open Base16:2F6120622E666F6F") };
    assert_eq!(received_for("open", path.as_ref()), sent);
}

#[cfg(unix)]
#[test]
fn a_path_that_is_not_unicode_is_sent_as_open() {
    use std::os::unix::ffi::OsStrExt;
    assert_eq!(received_for("open_bytes", std::ffi::OsStr::from_bytes(b"/x/\xFF.foo")), "Open Base16:2F782FFF2E666F6F");
}

#[test]
fn a_relative_path_is_sent_as_it_is() {
    assert_eq!(received_for("relative", "a.foo".as_ref()), "a.foo");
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


#[cfg(unix)]
#[test]
fn the_manager_that_is_started_gets_no_variable_of_a_jpackage_launcher() {
    use std::os::unix::fs::PermissionsExt;
    use std::process::Stdio;
    use std::time::Duration;
    let root = layout("launcher");
    let manager = programs(&root).join("fearlessManager");
    let app = "<plist version=\"1.0\"><dict><key>CFBundleExecutable</key><string>fearlessManager</string><key>LSBackgroundOnly</key><true/></dict></plist>";
    fs::write(programs(&root).with_file_name("Info.plist"), app).unwrap();
    let listener = TcpListener::bind(("127.0.0.1", 0)).unwrap();
    let mut message = {
        let _held = STARTING.lock();
        fs::write(&manager, "#!/bin/sh\nenv > \"$0.tmp\"\necho PARENT=$PPID >> \"$0.tmp\"\nmv \"$0.tmp\" \"$0.env\"\n").unwrap();
        fs::set_permissions(&manager, fs::Permissions::from_mode(0o755)).unwrap();
        Command::new(program(&root)).arg("Names").env("_JPACKAGE_LAUNCHER", "1").env("KEPT_VARIABLE", "1").stdout(Stdio::piped()).spawn().unwrap()
    };
    let env = programs(&root).join("fearlessManager.env");
    while !env.exists() {
        assert!(message.try_wait().unwrap().is_none());
        thread::sleep(Duration::from_millis(10));
    }
    let file = lock_file(&root, listener.local_addr().unwrap().port());
    take(&file);
    let (mut connection, _) = listener.accept().unwrap();
    let mut byte = [0u8; 1];
    while connection.read(&mut byte).unwrap() == 1 && byte[0] != 0 {}
    connection.write_all(b"\0Applied\n\0").unwrap();
    drop(connection);
    assert_eq!(message.wait_with_output().unwrap().stdout, b"\0Applied\n\0");
    let variables = fs::read_to_string(env).unwrap();
    assert!(cfg!(target_os = "macos") || variables.contains("KEPT_VARIABLE=1"));
    assert!(!variables.contains("_JPACKAGE_"));
    assert!(!cfg!(target_os = "macos") || variables.contains("PARENT=1\n"));
}

#[cfg(unix)]
fn link(link: &Path, target: &Path) {
    std::os::unix::fs::symlink(target, link).unwrap();
}

#[cfg(windows)]
fn link(link: &Path, target: &Path) {
    std::os::windows::fs::symlink_file(target, link).expect("this process cannot create symbolic links: turn on Developer Mode, or run the tests with the privilege to create symbolic links");
}

#[test]
fn a_symbolic_link_to_the_program_finds_the_manager_folder_of_the_program() {
    let root = layout("link");
    let linked = std::env::temp_dir().join(format!("fearless_message_{}_link{}", std::process::id(), std::env::consts::EXE_SUFFIX));
    let _ = fs::remove_file(&linked);
    link(&linked, &program(&root));
    let output = {
        let _held = STARTING.lock();
        Command::new(&linked).arg("Quit").output().unwrap()
    };
    fs::remove_file(&linked).unwrap();
    assert_eq!(output.stdout, b"\0Applied\n\0");
    assert_eq!(output.status.code(), Some(0));
}

#[test]
fn the_program_carries_its_c_library() {
    let program = fs::read(env!("CARGO_BIN_EXE_fearlessMessage")).unwrap();
    if cfg!(target_os = "linux") {
        let at = |i: usize, n: usize| program[i..i + n].iter().rev().fold(0usize, |v, b| v << 8 | *b as usize);
        let names_the_loader_of_the_desk = 3;
        assert_eq!(&program[..6], b"\x7fELF\x02\x01");
        assert!((0..at(56, 2)).all(|i| at(at(32, 8) + i * at(54, 2), 4) != names_the_loader_of_the_desk));
    }
    if cfg!(windows) {
        assert!(!String::from_utf8_lossy(&program).to_ascii_lowercase().contains("vcruntime"));
    }
}
