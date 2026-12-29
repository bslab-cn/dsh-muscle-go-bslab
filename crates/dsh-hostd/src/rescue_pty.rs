#[cfg(unix)]
mod imp {
    use std::collections::HashMap;
    use std::ffi::CStr;
    use std::os::fd::{AsRawFd, FromRawFd, OwnedFd, RawFd};
    use std::sync::atomic::{AtomicBool, Ordering};
    use std::sync::{Arc, Mutex};
    use std::time::Duration;

    use tokio::io::unix::AsyncFd;
    use tokio::process::Command;
    use tokio::sync::{Notify, mpsc};
    use uuid::Uuid;

    pub struct PtySession {
        pub terminal_id: String,
        pub owner_session_uid: u64,
        pid: i32,
        master: Arc<AsyncFd<OwnedFd>>,
        write_tx: mpsc::Sender<Vec<u8>>,
        close_notify: Arc<Notify>,
        closed: AtomicBool,
        reaped: Arc<AtomicBool>,
    }

    impl PtySession {
        pub async fn write(&self, data: Vec<u8>) -> Result<(), String> {
            self.write_tx
                .send(data)
                .await
                .map_err(|_| "terminal closed".to_string())
        }

        pub fn resize(&self, cols: u16, rows: u16) -> Result<(), String> {
            let ws = libc::winsize {
                ws_row: rows.max(1),
                ws_col: cols.max(1),
                ws_xpixel: 0,
                ws_ypixel: 0,
            };
            let rc = unsafe { libc::ioctl(self.master.get_ref().as_raw_fd(), libc::TIOCSWINSZ as _, &ws) };
            if rc != 0 {
                return Err(format!("TIOCSWINSZ failed: {}", std::io::Error::last_os_error()));
            }
            Ok(())
        }

        pub fn close(&self) {
            if self.closed.swap(true, Ordering::SeqCst) {
                return;
            }
            self.close_notify.notify_waiters();
            let pid = self.pid;
            if pid <= 0 || self.reaped.load(Ordering::SeqCst) {
                return;
            }
            // Send initial SIGHUP only if child has not yet been reaped.
            if !self.reaped.load(Ordering::SeqCst) {
                unsafe {
                    libc::kill(-pid, libc::SIGHUP);
                }
            }
            let reaped = Arc::clone(&self.reaped);
            if let Ok(handle) = tokio::runtime::Handle::try_current() {
                handle.spawn(async move {
                    tokio::time::sleep(Duration::from_millis(80)).await;
                    if reaped.load(Ordering::SeqCst) {
                        return;
                    }
                    if unsafe { libc::kill(pid, 0) == 0 } {
                        unsafe {
                            libc::kill(-pid, libc::SIGTERM);
                        }
                        tokio::time::sleep(Duration::from_millis(120)).await;
                        if !reaped.load(Ordering::SeqCst) && unsafe { libc::kill(pid, 0) == 0 } {
                            unsafe {
                                libc::kill(-pid, libc::SIGKILL);
                            }
                        }
                    }
                });
            }
        }
    }

    impl Drop for PtySession {
        fn drop(&mut self) {
            self.close();
        }
    }

    type PtySessionMap = Arc<Mutex<HashMap<(u64, String), Arc<PtySession>>>>;

    #[derive(Default)]
    pub struct RescuePtyManager {
        sessions: PtySessionMap,
    }

    impl RescuePtyManager {
        pub fn new() -> Self {
            Self::default()
        }

        pub fn spawn(
            &self,
            owner_session_uid: u64,
            cols: u16,
            rows: u16,
            on_output: mpsc::Sender<Vec<u8>>,
        ) -> Result<Arc<PtySession>, String> {
            let (master_raw, slave_path) = open_pty_master()?;
            let master_owned = unsafe { OwnedFd::from_raw_fd(master_raw) };

            let ws = libc::winsize {
                ws_row: rows.max(1),
                ws_col: cols.max(1),
                ws_xpixel: 0,
                ws_ypixel: 0,
            };
            unsafe {
                libc::ioctl(master_owned.as_raw_fd(), libc::TIOCSWINSZ as _, &ws);
            }

            let c_slave = std::ffi::CString::new(slave_path)
                .map_err(|e| format!("invalid pts path: {e}"))?;
            let slave_raw = unsafe {
                libc::open(
                    c_slave.as_ptr(),
                    libc::O_RDWR | libc::O_NOCTTY | libc::O_CLOEXEC,
                )
            };
            if slave_raw < 0 {
                return Err(format!("open slave pty failed: {}", std::io::Error::last_os_error()));
            }
            let slave_owned = unsafe { OwnedFd::from_raw_fd(slave_raw) };
            let slave_fd = slave_owned.as_raw_fd();

            // Set master non-blocking for tokio AsyncFd.
            let flags = unsafe { libc::fcntl(master_owned.as_raw_fd(), libc::F_GETFL) };
            if flags < 0 {
                return Err(format!("fcntl F_GETFL failed: {}", std::io::Error::last_os_error()));
            }
            if unsafe { libc::fcntl(master_owned.as_raw_fd(), libc::F_SETFL, flags | libc::O_NONBLOCK) } < 0 {
                return Err(format!("fcntl F_SETFL failed: {}", std::io::Error::last_os_error()));
            }

            let shell = std::env::var("SHELL")
                .ok()
                .filter(|s| !s.is_empty() && std::path::Path::new(s).exists())
                .or_else(|| {
                    if std::path::Path::new("/bin/zsh").exists() {
                        Some("/bin/zsh".to_string())
                    } else {
                        Some("/bin/sh".to_string())
                    }
                })
                .unwrap();

            let mut cmd = Command::new(&shell);
            cmd.arg("-i")
                .env("TERM", "xterm-256color")
                .stdin(std::process::Stdio::null())
                .stdout(std::process::Stdio::null())
                .stderr(std::process::Stdio::null());

            let master_fd_for_child = master_owned.as_raw_fd();
            unsafe {
                cmd.pre_exec(move || {
                    if libc::setsid() < 0 {
                        return Err(std::io::Error::last_os_error());
                    }
                    if libc::ioctl(slave_fd, libc::TIOCSCTTY as _, 0) < 0 {
                        return Err(std::io::Error::last_os_error());
                    }
                    if libc::dup2(slave_fd, libc::STDIN_FILENO) < 0
                        || libc::dup2(slave_fd, libc::STDOUT_FILENO) < 0
                        || libc::dup2(slave_fd, libc::STDERR_FILENO) < 0
                    {
                        return Err(std::io::Error::last_os_error());
                    }
                    if slave_fd > libc::STDERR_FILENO {
                        libc::close(slave_fd);
                    }
                    if master_fd_for_child > libc::STDERR_FILENO {
                        libc::close(master_fd_for_child);
                    }
                    Ok(())
                });
            }

            let mut child = cmd
                .spawn()
                .map_err(|e| format!("failed to spawn shell {shell}: {e}"))?;
            // Close slave fd in parent so EOF is observed when child exits.
            drop(slave_owned);

            let pid = child.id().unwrap_or(0) as i32;
            // SAFETY: `master_owned` is an exclusively owned valid non-blocking PTY master fd
            // kept alive by `Arc<AsyncFd<OwnedFd>>` for the entire lifetime of `PtySession` and its I/O tasks.
            let async_master = Arc::new(
                unsafe { AsyncFd::register(master_owned) }
                    .map_err(|e| format!("AsyncFd init failed: {e}"))?,
            );

            let (write_tx, mut write_rx) = mpsc::channel::<Vec<u8>>(128);
            let close_notify = Arc::new(Notify::new());
            let terminal_id = format!("pty_{}", Uuid::new_v4().simple());
            let reaped = Arc::new(AtomicBool::new(false));

            let session = Arc::new(PtySession {
                terminal_id: terminal_id.clone(),
                owner_session_uid,
                pid,
                master: Arc::clone(&async_master),
                write_tx,
                close_notify: Arc::clone(&close_notify),
                closed: AtomicBool::new(false),
                reaped: Arc::clone(&reaped),
            });

            let key = (owner_session_uid, terminal_id.clone());
            self.sessions
                .lock()
                .unwrap()
                .insert(key.clone(), Arc::clone(&session));

            // Reader task: PTY master -> output channel.
            let rd_master = Arc::clone(&async_master);
            let rd_stop = Arc::clone(&close_notify);
            tokio::spawn(async move {
                let mut buf = [0u8; 8192];
                loop {
                    tokio::select! {
                        _ = rd_stop.notified() => break,
                        ready = rd_master.readable() => {
                            let Ok(mut guard) = ready else { break; };
                            let n = unsafe {
                                libc::read(
                                    guard.get_inner().as_raw_fd(),
                                    buf.as_mut_ptr() as *mut libc::c_void,
                                    buf.len(),
                                )
                            };
                            if n > 0 {
                                let chunk = buf[..n as usize].to_vec();
                                if on_output.send(chunk).await.is_err() {
                                    break;
                                }
                            } else if n == 0 {
                                break;
                            } else {
                                let err = std::io::Error::last_os_error();
                                if err.kind() == std::io::ErrorKind::WouldBlock {
                                    guard.clear_ready();
                                } else {
                                    // EIO on Linux/macOS indicates slave closed.
                                    break;
                                }
                            }
                        }
                    }
                }
            });

            // Writer task: input channel -> PTY master.
            let wr_master = Arc::clone(&async_master);
            let wr_stop = Arc::clone(&close_notify);
            tokio::spawn(async move {
                while let Some(data) = tokio::select! {
                    _ = wr_stop.notified() => None,
                    d = write_rx.recv() => d,
                } {
                    let mut off = 0usize;
                    while off < data.len() {
                        let ready = wr_master.writable().await;
                        let Ok(mut guard) = ready else { return; };
                        let n = unsafe {
                            libc::write(
                                guard.get_inner().as_raw_fd(),
                                data[off..].as_ptr() as *const libc::c_void,
                                data.len() - off,
                            )
                        };
                        if n > 0 {
                            off += n as usize;
                        } else {
                            let err = std::io::Error::last_os_error();
                            if err.kind() == std::io::ErrorKind::WouldBlock {
                                guard.clear_ready();
                            } else {
                                return;
                            }
                        }
                    }
                }
            });

            // Reaper task: marks reaped=true BEFORE releasing PID tracking so close()
            // never sends delayed signals to an already-reaped or reused PID.
            let reaper_stop = Arc::clone(&close_notify);
            let reaper_session = Arc::clone(&session);
            let reaper_sessions = Arc::clone(&self.sessions);
            tokio::spawn(async move {
                let _ = child.wait().await;
                reaper_session.reaped.store(true, Ordering::SeqCst);
                reaper_session.closed.store(true, Ordering::SeqCst);
                reaper_sessions.lock().unwrap().remove(&key);
                reaper_stop.notify_waiters();
            });

            Ok(session)
        }

        pub fn get(&self, owner_session_uid: u64, terminal_id: &str) -> Option<Arc<PtySession>> {
            self.sessions
                .lock()
                .unwrap()
                .get(&(owner_session_uid, terminal_id.to_string()))
                .cloned()
        }

        pub fn close(&self, owner_session_uid: u64, terminal_id: &str) -> bool {
            let removed = self
                .sessions
                .lock()
                .unwrap()
                .remove(&(owner_session_uid, terminal_id.to_string()));
            if let Some(sess) = removed {
                sess.close();
                true
            } else {
                false
            }
        }

        pub fn close_for_session(&self, owner_session_uid: u64) {
            let to_close: Vec<Arc<PtySession>> = {
                let mut map = self.sessions.lock().unwrap();
                let keys: Vec<(u64, String)> = map
                    .keys()
                    .filter(|(uid, _)| *uid == owner_session_uid)
                    .cloned()
                    .collect();
                keys.into_iter().filter_map(|k| map.remove(&k)).collect()
            };
            for sess in to_close {
                sess.close();
            }
        }

        pub fn close_all(&self) {
            let to_close: Vec<Arc<PtySession>> = {
                let mut map = self.sessions.lock().unwrap();
                map.drain().map(|(_, s)| s).collect()
            };
            for sess in to_close {
                sess.close();
            }
        }

        pub fn active_count(&self) -> usize {
            self.sessions.lock().unwrap().len()
        }
    }

    fn open_pty_master() -> Result<(RawFd, String), String> {
        let master = unsafe { libc::posix_openpt(libc::O_RDWR | libc::O_NOCTTY) };
        if master < 0 {
            return Err(format!("posix_openpt failed: {}", std::io::Error::last_os_error()));
        }
        // Set FD_CLOEXEC so child processes never inherit an extra PTY master descriptor.
        let fd_flags = unsafe { libc::fcntl(master, libc::F_GETFD) };
        if fd_flags < 0 {
            let err = std::io::Error::last_os_error();
            unsafe { libc::close(master) };
            return Err(format!("fcntl F_GETFD failed: {err}"));
        }
        if unsafe { libc::fcntl(master, libc::F_SETFD, fd_flags | libc::FD_CLOEXEC) } < 0 {
            let err = std::io::Error::last_os_error();
            unsafe { libc::close(master) };
            return Err(format!("fcntl F_SETFD FD_CLOEXEC failed: {err}"));
        }
        if unsafe { libc::grantpt(master) } != 0 {
            let err = std::io::Error::last_os_error();
            unsafe { libc::close(master) };
            return Err(format!("grantpt failed: {err}"));
        }
        if unsafe { libc::unlockpt(master) } != 0 {
            let err = std::io::Error::last_os_error();
            unsafe { libc::close(master) };
            return Err(format!("unlockpt failed: {err}"));
        }
        let path = match lookup_slave_pty_name(master) {
            Ok(p) => p,
            Err(e) => {
                unsafe { libc::close(master) };
                return Err(e);
            }
        };
        Ok((master, path))
    }

    #[cfg(target_os = "macos")]
    fn lookup_slave_pty_name(master: RawFd) -> Result<String, String> {
        let mut buf = [0 as libc::c_char; 128];
        let rc = unsafe { libc::ioctl(master, libc::TIOCPTYGNAME as _, buf.as_mut_ptr()) };
        if rc != 0 {
            return Err(format!(
                "TIOCPTYGNAME failed: {}",
                std::io::Error::last_os_error()
            ));
        }
        let cstr = unsafe { CStr::from_ptr(buf.as_ptr()) };
        Ok(cstr.to_string_lossy().into_owned())
    }

    #[cfg(target_os = "linux")]
    fn lookup_slave_pty_name(master: RawFd) -> Result<String, String> {
        let mut buf = [0 as libc::c_char; 128];
        let rc = unsafe { libc::ptsname_r(master, buf.as_mut_ptr(), buf.len()) };
        if rc != 0 {
            return Err(format!(
                "ptsname_r failed: {}",
                std::io::Error::from_raw_os_error(rc)
            ));
        }
        let cstr = unsafe { CStr::from_ptr(buf.as_ptr()) };
        Ok(cstr.to_string_lossy().into_owned())
    }

    #[cfg(not(any(target_os = "macos", target_os = "linux")))]
    fn lookup_slave_pty_name(master: RawFd) -> Result<String, String> {
        let mut buf = [0 as libc::c_char; 128];
        let rc = unsafe { libc::ptsname_r(master, buf.as_mut_ptr(), buf.len()) };
        if rc != 0 {
            return Err(format!(
                "ptsname_r failed: {}",
                std::io::Error::from_raw_os_error(rc)
            ));
        }
        let cstr = unsafe { CStr::from_ptr(buf.as_ptr()) };
        Ok(cstr.to_string_lossy().into_owned())
    }
}

#[cfg(unix)]
pub use imp::{PtySession, RescuePtyManager};

#[cfg(windows)]
mod imp {
    use std::collections::HashMap;
    use std::process::Stdio;
    use std::sync::atomic::{AtomicBool, Ordering};
    use std::sync::{Arc, Mutex};

    use tokio::io::{AsyncReadExt, AsyncWriteExt};
    use tokio::process::Command;
    use tokio::sync::{Notify, mpsc};
    use uuid::Uuid;

    const CREATE_NO_WINDOW: u32 = 0x0800_0000;

    pub struct PtySession {
        pub terminal_id: String,
        pub owner_session_uid: u64,
        write_tx: mpsc::Sender<Vec<u8>>,
        close_notify: Arc<Notify>,
        closed: AtomicBool,
    }

    impl PtySession {
        pub async fn write(&self, data: Vec<u8>) -> Result<(), String> {
            self.write_tx
                .send(data)
                .await
                .map_err(|_| "terminal closed".to_string())
        }

        pub fn resize(&self, _cols: u16, _rows: u16) -> Result<(), String> {
            Ok(())
        }

        pub fn close(&self) {
            if self.closed.swap(true, Ordering::SeqCst) {
                return;
            }
            self.close_notify.notify_waiters();
        }
    }

    impl Drop for PtySession {
        fn drop(&mut self) {
            self.close();
        }
    }

    type PtySessionMap = Arc<Mutex<HashMap<(u64, String), Arc<PtySession>>>>;

    #[derive(Default)]
    pub struct RescuePtyManager {
        sessions: PtySessionMap,
    }

    impl RescuePtyManager {
        pub fn new() -> Self {
            Self::default()
        }

        pub fn spawn(
            &self,
            owner_session_uid: u64,
            _cols: u16,
            _rows: u16,
            on_output: mpsc::Sender<Vec<u8>>,
        ) -> Result<Arc<PtySession>, String> {
            let mut cmd = Command::new("powershell.exe");
            cmd.args(["-NoLogo", "-NoProfile"])
                .stdin(Stdio::piped())
                .stdout(Stdio::piped())
                .stderr(Stdio::piped())
                .creation_flags(CREATE_NO_WINDOW);

            let mut child = match cmd.spawn() {
                Ok(c) => c,
                Err(_) => {
                    let mut fallback = Command::new("cmd.exe");
                    fallback
                        .stdin(Stdio::piped())
                        .stdout(Stdio::piped())
                        .stderr(Stdio::piped())
                        .creation_flags(CREATE_NO_WINDOW);
                    fallback
                        .spawn()
                        .map_err(|e| format!("failed to spawn Windows shell: {e}"))?
                }
            };

            let mut stdin = child
                .stdin
                .take()
                .ok_or_else(|| "missing child stdin".to_string())?;
            let stdout = child
                .stdout
                .take()
                .ok_or_else(|| "missing child stdout".to_string())?;
            let stderr = child
                .stderr
                .take()
                .ok_or_else(|| "missing child stderr".to_string())?;

            let (write_tx, mut write_rx) = mpsc::channel::<Vec<u8>>(128);
            let close_notify = Arc::new(Notify::new());
            let terminal_id = format!("pty_{}", Uuid::new_v4().simple());

            let session = Arc::new(PtySession {
                terminal_id: terminal_id.clone(),
                owner_session_uid,
                write_tx,
                close_notify: Arc::clone(&close_notify),
                closed: AtomicBool::new(false),
            });

            let key = (owner_session_uid, terminal_id.clone());
            self.sessions
                .lock()
                .unwrap()
                .insert(key.clone(), Arc::clone(&session));

            for mut pipe in [
                Box::new(stdout) as Box<dyn tokio::io::AsyncRead + Unpin + Send>,
                Box::new(stderr) as Box<dyn tokio::io::AsyncRead + Unpin + Send>,
            ] {
                let tx = on_output.clone();
                let stop = Arc::clone(&close_notify);
                tokio::spawn(async move {
                    let mut buf = [0u8; 4096];
                    loop {
                        tokio::select! {
                            _ = stop.notified() => break,
                            res = pipe.read(&mut buf) => match res {
                                Ok(0) | Err(_) => break,
                                Ok(n) => {
                                    if tx.send(buf[..n].to_vec()).await.is_err() {
                                        break;
                                    }
                                }
                            }
                        }
                    }
                });
            }

            let wr_stop = Arc::clone(&close_notify);
            tokio::spawn(async move {
                while let Some(data) = tokio::select! {
                    _ = wr_stop.notified() => None,
                    d = write_rx.recv() => d,
                } {
                    if stdin.write_all(&data).await.is_err() {
                        break;
                    }
                    let _ = stdin.flush().await;
                }
            });

            let reaper_stop = Arc::clone(&close_notify);
            let reaper_session = Arc::clone(&session);
            let reaper_sessions = Arc::clone(&self.sessions);
            tokio::spawn(async move {
                tokio::select! {
                    _ = child.wait() => {}
                    _ = reaper_stop.notified() => {
                        let _ = child.start_kill();
                        let _ = child.wait().await;
                    }
                }
                reaper_session.closed.store(true, Ordering::SeqCst);
                reaper_sessions.lock().unwrap().remove(&key);
                reaper_stop.notify_waiters();
            });

            Ok(session)
        }

        pub fn get(&self, owner_session_uid: u64, terminal_id: &str) -> Option<Arc<PtySession>> {
            self.sessions
                .lock()
                .unwrap()
                .get(&(owner_session_uid, terminal_id.to_string()))
                .cloned()
        }

        pub fn close(&self, owner_session_uid: u64, terminal_id: &str) -> bool {
            let removed = self
                .sessions
                .lock()
                .unwrap()
                .remove(&(owner_session_uid, terminal_id.to_string()));
            if let Some(sess) = removed {
                sess.close();
                true
            } else {
                false
            }
        }

        pub fn close_for_session(&self, owner_session_uid: u64) {
            let to_close: Vec<Arc<PtySession>> = {
                let mut map = self.sessions.lock().unwrap();
                let keys: Vec<(u64, String)> = map
                    .keys()
                    .filter(|(uid, _)| *uid == owner_session_uid)
                    .cloned()
                    .collect();
                keys.into_iter().filter_map(|k| map.remove(&k)).collect()
            };
            for sess in to_close {
                sess.close();
            }
        }

        pub fn close_all(&self) {
            let to_close: Vec<Arc<PtySession>> = {
                let mut map = self.sessions.lock().unwrap();
                map.drain().map(|(_, s)| s).collect()
            };
            for sess in to_close {
                sess.close();
            }
        }

        pub fn active_count(&self) -> usize {
            self.sessions.lock().unwrap().len()
        }
    }
}

#[cfg(windows)]
pub use imp::{PtySession, RescuePtyManager};
