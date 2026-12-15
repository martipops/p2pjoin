//! End-to-end tests of the helper binary, offline: loopback only, no relay, no discovery.
//! Each test starts real `serve` / `connect` processes and talks to them over TCP and JSON events.

use std::{
    io::{BufRead, BufReader, Read, Write},
    net::{SocketAddr, TcpListener, TcpStream, UdpSocket},
    path::PathBuf,
    process::{Child, ChildStdin, Command, Stdio},
    sync::mpsc,
    thread,
    time::{Duration, Instant},
};

use serde_json::Value;

const BIN: &str = env!("CARGO_BIN_EXE_p2pjoin-helper");
const WAIT: Duration = Duration::from_secs(15);

struct Helper {
    child: Child,
    stdin: Option<ChildStdin>,
    events: mpsc::Receiver<Value>,
    seen: Vec<Value>,
}

impl Helper {
    fn start(args: &[&str]) -> Helper {
        let mut child = Command::new(BIN)
            .args(args)
            .arg("--exit-on-stdin-eof")
            .stdin(Stdio::piped())
            .stdout(Stdio::piped())
            .stderr(Stdio::inherit())
            .spawn()
            .expect("spawn helper");
        let stdout = child.stdout.take().unwrap();
        let (tx, rx) = mpsc::channel();
        thread::spawn(move || {
            for line in BufReader::new(stdout).lines().map_while(Result::ok) {
                if let Ok(v) = serde_json::from_str::<Value>(&line) {
                    let _ = tx.send(v);
                }
            }
        });
        let stdin = child.stdin.take();
        Helper { child, stdin, events: rx, seen: vec![] }
    }

    /// Wait for an event of this type (also searching ones already seen).
    fn wait_for(&mut self, event: &str, within: Duration) -> Value {
        self.try_wait_for(event, within).unwrap_or_else(|| panic!("no {event} event; saw {:?}", self.seen))
    }

    fn try_wait_for(&mut self, event: &str, within: Duration) -> Option<Value> {
        if let Some(v) = self.seen.iter().find(|v| v["event"] == event) {
            return Some(v.clone());
        }
        let deadline = Instant::now() + within;
        while let Some(left) = deadline.checked_duration_since(Instant::now()) {
            match self.events.recv_timeout(left) {
                Ok(v) => {
                    self.seen.push(v.clone());
                    if v["event"] == event {
                        return Some(v);
                    }
                }
                Err(_) => break,
            }
        }
        None
    }

    fn drain(&mut self) {
        while let Ok(v) = self.events.try_recv() {
            self.seen.push(v);
        }
    }

    fn close_stdin(&mut self) {
        self.stdin.take();
    }

    fn sigterm(&self) {
        unsafe { libc::kill(self.child.id() as i32, libc::SIGTERM) };
    }

    /// Wait for exit; returns the exit code and how long it took.
    fn wait_exit(&mut self, within: Duration) -> (i32, Duration) {
        let t = Instant::now();
        while t.elapsed() < within {
            if let Some(status) = self.child.try_wait().unwrap() {
                return (status.code().unwrap_or(-1), t.elapsed());
            }
            thread::sleep(Duration::from_millis(20));
        }
        panic!("helper still running after {within:?}");
    }
}

impl Drop for Helper {
    fn drop(&mut self) {
        let _ = self.child.kill();
        let _ = self.child.wait();
    }
}

fn tmpdir(name: &str) -> PathBuf {
    let d = std::env::temp_dir().join(format!("p2pjoin-it-{name}-{}-{}", std::process::id(), rand_suffix()));
    std::fs::create_dir_all(&d).unwrap();
    use std::os::unix::fs::PermissionsExt;
    std::fs::set_permissions(&d, std::fs::Permissions::from_mode(0o700)).unwrap();
    d
}

fn rand_suffix() -> u64 {
    std::time::SystemTime::now().duration_since(std::time::UNIX_EPOCH).unwrap().as_nanos() as u64 % 1_000_000_007
}

fn free_udp_port() -> u16 {
    UdpSocket::bind("127.0.0.1:0").unwrap().local_addr().unwrap().port()
}

/// A TCP echo server; returns its address.
fn echo_server() -> SocketAddr {
    let l = TcpListener::bind("127.0.0.1:0").unwrap();
    let addr = l.local_addr().unwrap();
    thread::spawn(move || {
        for s in l.incoming().map_while(Result::ok) {
            thread::spawn(move || {
                let mut s = s;
                let mut buf = [0u8; 4096];
                while let Ok(n) = s.read(&mut buf) {
                    if n == 0 || s.write_all(&buf[..n]).is_err() {
                        break;
                    }
                }
            });
        }
    });
    addr
}

struct Server {
    helper: Helper,
    code: String,
    udp: u16,
}

fn start_server(name: &str, target: SocketAddr, extra: &[&str]) -> Server {
    let dir = tmpdir(name);
    let udp = free_udp_port();
    let key = dir.join("server.key");
    let (t, k, p) = (target.to_string(), key.to_str().unwrap().to_string(), udp.to_string());
    let mut args = vec!["serve", "--offline-test", "--target", &t, "--key-file", &k, "--port", &p];
    args.extend_from_slice(extra);
    let mut helper = Helper::start(&args);
    let ready = helper.wait_for("ready", WAIT);
    let code = ready["code"].as_str().unwrap().to_string();
    Server { helper, code, udp }
}

fn start_client(code: &str, udp: u16, extra: &[&str]) -> (Helper, u16) {
    let direct = format!("127.0.0.1:{udp}");
    let mut args = vec!["connect", code, "--offline-test", "--direct-addr", &direct];
    args.extend_from_slice(extra);
    let mut h = Helper::start(&args);
    let port = h.wait_for("listening", WAIT)["port"].as_u64().unwrap() as u16;
    (h, port)
}

fn echo_once(port: u16, msg: &[u8]) -> std::io::Result<Vec<u8>> {
    let mut s = TcpStream::connect(("127.0.0.1", port))?;
    s.set_read_timeout(Some(WAIT))?;
    s.write_all(msg)?;
    let mut buf = vec![0u8; msg.len()];
    s.read_exact(&mut buf)?;
    Ok(buf)
}

/// True if the tunnel closed this socket without passing data.
fn closed_without_data(port: u16) -> bool {
    let Ok(mut s) = TcpStream::connect(("127.0.0.1", port)) else { return true };
    s.set_read_timeout(Some(WAIT)).unwrap();
    let _ = s.write_all(b"hello");
    let mut buf = [0u8; 5];
    matches!(s.read(&mut buf), Ok(0) | Err(_))
}

#[test]
fn echo_through_the_tunnel_and_ready_fields() {
    let target = echo_server();
    let mut server = start_server("echo", target, &[]);
    let ready = server.helper.wait_for("ready", WAIT);
    assert_eq!(ready["target_reachable"], true);
    assert_eq!(ready["target"], target.to_string());
    assert_eq!(server.code.len(), 77);
    let (mut client, port) = start_client(&server.code, server.udp, &[]);
    assert_eq!(echo_once(port, b"ping-pong").unwrap(), b"ping-pong");
    server.helper.wait_for("peer_connected", WAIT);
    let fwd = server.helper.wait_for("forward", WAIT);
    assert!(fwd["local_port"].as_u64().unwrap() > 0, "forward reports the local port Minecraft sees");
    assert_eq!(fwd["local_ip"], "127.0.0.1", "and the address it comes from");
    let closed = server.helper.wait_for("forward_closed", WAIT);
    assert_eq!(closed["local_port"], fwd["local_port"], "the stream's end is reported for the same port");
    let dial = client.wait_for("dial", WAIT);
    assert_eq!(dial["ok"], true, "{dial}");
    assert!(dial["port"].as_u64().unwrap() > 0, "keyed by the local socket's port");
}

#[test]
fn ready_says_when_minecraft_is_not_listening() {
    let closed = TcpListener::bind("127.0.0.1:0").unwrap().local_addr().unwrap(); // dropped: nothing listens
    let server = start_server("unreach", closed, &[]);
    let mut h = server.helper;
    assert_eq!(h.wait_for("ready", WAIT)["target_reachable"], false);
}

#[test]
fn wrong_token_is_denied_and_nothing_is_forwarded() {
    let target = echo_server();
    let mut server = start_server("token", target, &[]);
    let (id, token) = server.code.split_once('.').unwrap();
    let flipped = if token.starts_with('a') { "b" } else { "a" };
    let bad = format!("{id}.{flipped}{}", &token[1..]);
    let (mut client, port) = start_client(&bad, server.udp, &["--dial-timeout-secs", "5"]);
    assert!(closed_without_data(port));
    let err = client.wait_for("error", WAIT);
    assert!(err["message"].as_str().unwrap().contains("refused"), "{err}");
    let dial = client.wait_for("dial", WAIT);
    assert_eq!(dial["ok"], false, "{dial}");
    assert!(dial["message"].as_str().unwrap().contains("refused"), "{dial}");
    // A second socket during the backoff fails fast, and still gets its own outcome.
    assert!(closed_without_data(port));
    let deadline = Instant::now() + WAIT;
    while client.seen.iter().filter(|v| v["event"] == "dial").count() < 2 && Instant::now() < deadline {
        let _ = client.try_wait_for("never", Duration::from_millis(200));
    }
    let dials: Vec<_> = client.seen.iter().filter(|v| v["event"] == "dial").collect();
    assert_eq!(dials.len(), 2, "{dials:?}");
    assert_eq!(dials[1]["ok"], false);
    assert_ne!(dials[0]["port"], dials[1]["port"]);
    thread::sleep(Duration::from_millis(300));
    server.helper.drain();
    assert!(!server.helper.seen.iter().any(|v| v["event"] == "peer_connected" || v["event"] == "forward"));
}

#[test]
fn rotating_the_token_locks_out_the_old_code() {
    let target = echo_server();
    let dir = tmpdir("rotate");
    let key = dir.join("server.key");
    let k = key.to_str().unwrap();
    let udp = free_udp_port().to_string();
    let t = target.to_string();
    let args = ["serve", "--offline-test", "--target", &t, "--key-file", k, "--port", &udp];
    let mut first = Helper::start(&args);
    let old = first.wait_for("ready", WAIT)["code"].as_str().unwrap().to_string();
    first.close_stdin();
    first.wait_exit(WAIT);
    let mut again = Helper::start(&args);
    assert_eq!(again.wait_for("ready", WAIT)["code"], old.as_str(), "same code across restarts");
    again.close_stdin();
    again.wait_exit(WAIT);
    std::fs::remove_file(dir.join("access.token")).unwrap();
    let mut rotated = Helper::start(&args);
    let new = rotated.wait_for("ready", WAIT)["code"].as_str().unwrap().to_string();
    assert_ne!(new, old);
    assert_eq!(new.split('.').next(), old.split('.').next(), "same endpoint id, new token");
    let (_c, port) = start_client(&old, udp.parse().unwrap(), &["--dial-timeout-secs", "5"]);
    assert!(closed_without_data(port), "old code no longer gets in");
}

#[test]
fn backend_budget_drops_extra_streams() {
    let target = echo_server();
    let server = start_server("backend", target, &["--max-backend", "1"]);
    let (_client, port) = start_client(&server.code, server.udp, &[]);
    let mut first = TcpStream::connect(("127.0.0.1", port)).unwrap();
    first.set_read_timeout(Some(WAIT)).unwrap();
    first.write_all(b"x").unwrap();
    let mut b = [0u8; 1];
    first.read_exact(&mut b).unwrap(); // the first stream holds the only backend slot
    assert!(closed_without_data(port), "a second stream is dropped while the budget is used");
    drop(first);
    thread::sleep(Duration::from_millis(300));
    assert_eq!(echo_once(port, b"ok").unwrap(), b"ok", "the slot comes back");
}

#[test]
fn local_socket_cap_closes_extra_sockets() {
    let target = echo_server();
    let server = start_server("sockets", target, &[]);
    let (_client, port) = start_client(&server.code, server.udp, &["--max-local-sockets", "1"]);
    let mut first = TcpStream::connect(("127.0.0.1", port)).unwrap();
    first.set_read_timeout(Some(WAIT)).unwrap();
    first.write_all(b"x").unwrap();
    let mut b = [0u8; 1];
    first.read_exact(&mut b).unwrap();
    assert!(closed_without_data(port));
}

#[test]
fn idle_connections_are_closed() {
    let target = echo_server();
    let mut server = start_server("idle", target, &["--idle-timeout-secs", "1"]);
    let (_client, port) = start_client(&server.code, server.udp, &["--reuse-idle-secs", "0"]);
    assert_eq!(echo_once(port, b"a").unwrap(), b"a");
    let gone = server.helper.wait_for("peer_disconnected", Duration::from_secs(5));
    assert_eq!(gone["reason"], "idle");
    // The client redials on demand.
    assert_eq!(echo_once(port, b"b").unwrap(), b"b");
}

#[test]
fn silent_peers_time_out_and_pending_is_capped_per_source() {
    let target = echo_server();
    let mut server = start_server(
        "pending",
        target,
        &["--admission-timeout-secs", "2", "--max-pending-per-source", "1"],
    );
    let rt = tokio::runtime::Runtime::new().unwrap();
    let code = server.code.clone();
    let udp = server.udp;
    rt.block_on(async move {
        let id: iroh::EndpointId = {
            let b = data_encoding::BASE32_NOPAD.decode(code[..52].to_ascii_uppercase().as_bytes()).unwrap();
            iroh::EndpointId::from_bytes(&b.try_into().unwrap()).unwrap()
        };
        let addr = iroh::EndpointAddr::new(id).with_ip_addr(([127, 0, 0, 1], udp).into());
        let ep = iroh::Endpoint::builder(iroh::endpoint::presets::Minimal)
            .bind_addr(SocketAddr::from(([127, 0, 0, 1], 0)))
            .unwrap()
            .bind()
            .await
            .unwrap();
        // A peer that finishes the QUIC handshake but never shows a token.
        let silent = ep.connect(addr.clone(), b"p2pjoin/mc-tcp/2").await.unwrap();
        // While it is pending, a second handshake from the same source is refused.
        let second = tokio::time::timeout(Duration::from_secs(5), ep.connect(addr.clone(), b"p2pjoin/mc-tcp/2")).await;
        assert!(matches!(second, Ok(Err(_))), "second pending handshake from one source should be refused");
        let t = Instant::now();
        let reason = tokio::time::timeout(Duration::from_secs(6), silent.closed()).await.expect("closed by the server");
        assert!(t.elapsed() < Duration::from_secs(4), "closed after the admission timeout");
        assert!(format!("{reason:?}").contains("too slow"), "{reason:?}");
    });
    server.helper.drain();
    assert!(!server.helper.seen.iter().any(|v| v["event"] == "peer_connected"));
}

/// What the process list shows as a process's arguments: /proc on Linux, `ps` elsewhere (macOS).
fn process_args(pid: u32) -> String {
    #[cfg(target_os = "linux")]
    {
        let raw = std::fs::read(format!("/proc/{pid}/cmdline")).unwrap();
        String::from_utf8_lossy(&raw).replace('\0', " ")
    }
    #[cfg(not(target_os = "linux"))]
    {
        let out = std::process::Command::new("ps").args(["-o", "args=", "-p", &pid.to_string()]).output().unwrap();
        assert!(out.status.success(), "ps failed");
        String::from_utf8_lossy(&out.stdout).into_owned()
    }
}

/// A raw iroh endpoint bound to `ip` (any 127.x.y.z works on Linux), to play a peer from a
/// chosen source address.
async fn raw_endpoint(ip: [u8; 4]) -> iroh::Endpoint {
    iroh::Endpoint::builder(iroh::endpoint::presets::Minimal)
        .bind_addr(SocketAddr::from((ip, 0)))
        .unwrap()
        .bind()
        .await
        .unwrap()
}

fn server_addr(code: &str, udp: u16) -> iroh::EndpointAddr {
    let b = data_encoding::BASE32_NOPAD.decode(code[..52].to_ascii_uppercase().as_bytes()).unwrap();
    let id = iroh::EndpointId::from_bytes(&b.try_into().unwrap()).unwrap();
    iroh::EndpointAddr::new(id).with_ip_addr(([127, 0, 0, 1], udp).into())
}

#[test]
fn the_code_can_come_on_stdin_and_stays_out_of_the_process_list() {
    let target = echo_server();
    let mut server = start_server("stdin-code", target, &[]);
    let direct = format!("127.0.0.1:{}", server.udp);
    let mut client = Helper::start(&["connect", "-", "--offline-test", "--direct-addr", &direct]);
    {
        let stdin = client.stdin.as_mut().unwrap();
        writeln!(stdin, "{}", server.code).unwrap();
        stdin.flush().unwrap();
    }
    let port = client.wait_for("listening", WAIT)["port"].as_u64().unwrap() as u16;
    assert_eq!(echo_once(port, b"secret-free").unwrap(), b"secret-free");
    let args = process_args(client.child.id());
    assert!(args.contains("connect"), "read the helper's arguments: {args:?}");
    let token = &server.code[53..];
    assert!(!args.contains(token), "token in the process arguments");
    server.helper.wait_for("peer_connected", WAIT);
}

#[test]
fn no_code_on_stdin_is_a_fatal_error() {
    let mut client = Helper::start(&["connect", "-", "--offline-test"]);
    client.close_stdin();
    let e = client.wait_for("error", WAIT);
    assert_eq!(e["fatal"], true);
    assert_eq!(client.wait_exit(WAIT).0, 1);
}

#[test]
fn socket_counts_arrive_in_order_and_count_waiting_sockets() {
    let target = echo_server();
    let server = start_server("counts", target, &["--max-streams-per-conn", "16"]);
    let (client, port) = start_client(&server.code, server.udp, &[]);
    let threads: Vec<_> = (0..8)
        .map(|i| thread::spawn(move || echo_once(port, format!("m{i}").as_bytes()).unwrap()))
        .collect();
    for t in threads {
        t.join().unwrap();
    }
    // Every socket ends; the last count reported must be 0, and each event moves by exactly one.
    let deadline = Instant::now() + WAIT;
    let mut counts: Vec<i64> = vec![];
    while Instant::now() < deadline {
        if let Ok(v) = client.events.recv_timeout(Duration::from_millis(200)) {
            if v["event"] == "streams" {
                counts.push(v["active"].as_i64().unwrap());
            }
        } else if counts.len() >= 16 && counts.last() == Some(&0) {
            break;
        }
    }
    assert_eq!(counts.len(), 16, "one event per socket opened and closed: {counts:?}");
    assert_eq!(counts.last(), Some(&0), "{counts:?}");
    let mut prev = 0;
    for c in &counts {
        assert_eq!((c - prev).abs(), 1, "out of order: {counts:?}");
        prev = *c;
    }
}

// Needs two source IPs on loopback: Linux routes all of 127.0.0.0/8 to lo, macOS has only 127.0.0.1
// unless aliases are added (ifconfig lo0 alias), so elsewhere it is ignored rather than failing.
#[test]
#[cfg_attr(not(target_os = "linux"), ignore = "needs 127.0.0.2 and 127.0.0.3 on loopback (Linux only by default)")]
fn a_flooding_ip_does_not_lock_out_another_ip() {
    // Shared budget: 3 handshakes, no refill. Per IP: 2. Before the fix, refused attempts from one
    // source still spent the shared budget, so the flood below would lock everyone out.
    let target = echo_server();
    let mut server = start_server(
        "fair",
        target,
        &[
            "--accepts-per-minute", "0", "--accept-burst", "3",
            "--accepts-per-minute-per-ip", "0", "--accept-burst-per-ip", "2",
            "--admission-timeout-secs", "3",
        ],
    );
    let code = server.code.clone();
    let addr = server_addr(&code, server.udp);
    let token = data_encoding::BASE32_NOPAD.decode(code[53..].to_ascii_uppercase().as_bytes()).unwrap();
    let rt = tokio::runtime::Runtime::new().unwrap();
    rt.block_on(async move {
        let noisy = raw_endpoint([127, 0, 0, 2]).await;
        let mut got_in = 0;
        for _ in 0..10 {
            let r = tokio::time::timeout(Duration::from_secs(4), noisy.connect(addr.clone(), b"p2pjoin/mc-tcp/2")).await;
            if let Ok(Ok(c)) = r {
                got_in += 1;
                std::mem::forget(c); // stays pending, silent
            }
        }
        assert!(got_in <= 2, "the noisy IP got {got_in} handshakes, over its own burst");

        let good = raw_endpoint([127, 0, 0, 3]).await;
        let conn = tokio::time::timeout(Duration::from_secs(5), good.connect(addr.clone(), b"p2pjoin/mc-tcp/2"))
            .await
            .expect("handshake in time")
            .expect("another IP is still accepted");
        let (mut send, mut recv) = conn.open_bi().await.unwrap();
        let mut hello = b"P2PJ\x01".to_vec();
        hello.extend_from_slice(&token);
        send.write_all(&hello).await.unwrap();
        send.finish().unwrap();
        let mut answer = [0u8; 1];
        recv.read_exact(&mut answer).await.expect("admitted");
        assert_eq!(answer[0], 0x01);
    });
    server.helper.wait_for("peer_connected", WAIT);
}

#[test]
fn failed_dials_back_off_instead_of_queueing() {
    // A valid code for a server that isn't there.
    let fake = format!("{}.{}", "a".repeat(52), "a".repeat(24));
    let key = iroh::SecretKey::generate().public();
    let id = data_encoding::BASE32_NOPAD.encode(key.as_bytes()).to_ascii_lowercase();
    let code = format!("{id}{}", &fake[52..]);
    let (mut client, port) = start_client(&code, free_udp_port(), &["--dial-timeout-secs", "1"]);
    let t = Instant::now();
    assert!(closed_without_data(port));
    assert!(t.elapsed() < Duration::from_secs(3), "first dial gives up after its timeout");
    client.wait_for("error", WAIT);
    let t = Instant::now();
    for _ in 0..5 {
        assert!(closed_without_data(port));
    }
    assert!(t.elapsed() < Duration::from_millis(1000), "during backoff, sockets fail fast: {:?}", t.elapsed());
}

#[test]
fn stdin_eof_stops_and_releases_ports() {
    let target = echo_server();
    let mut server = start_server("eof", target, &[]);
    let (mut client, port) = start_client(&server.code, server.udp, &[]);
    client.close_stdin();
    let (code, took) = client.wait_exit(WAIT);
    assert_eq!(code, 0);
    assert!(took < Duration::from_secs(4), "{took:?}");
    TcpListener::bind(("127.0.0.1", port)).expect("client port released");
    server.helper.close_stdin();
    assert_eq!(server.helper.wait_exit(WAIT).0, 0);
    UdpSocket::bind(("127.0.0.1", server.udp)).expect("server UDP port released");
}

#[test]
fn sigterm_stops_even_with_stdin_open() {
    let target = echo_server();
    let mut server = start_server("term", target, &[]);
    let (mut client, port) = start_client(&server.code, server.udp, &[]);
    client.sigterm();
    let (code, took) = client.wait_exit(WAIT);
    assert_eq!(code, 0);
    assert!(took < Duration::from_secs(4), "{took:?}");
    TcpListener::bind(("127.0.0.1", port)).expect("client port released");
    server.helper.sigterm();
    let (code, took) = server.helper.wait_exit(WAIT);
    assert_eq!(code, 0);
    assert!(took < Duration::from_secs(4), "{took:?}");
    UdpSocket::bind(("127.0.0.1", server.udp)).expect("server UDP port released");
}

#[test]
fn sigterm_during_startup_stops_quickly() {
    // Not offline: waits up to 10 s for an unreachable relay, so it is still starting up.
    let dir = tmpdir("startup");
    let key = dir.join("server.key");
    let mut h = Helper::start(&[
        "serve",
        "--key-file",
        key.to_str().unwrap(),
        "--relay",
        "http://127.0.0.1:9/",
        "--target",
        "127.0.0.1:9",
    ]);
    thread::sleep(Duration::from_millis(800));
    assert!(h.try_wait_for("ready", Duration::ZERO).is_none(), "still starting");
    h.sigterm();
    let (code, took) = h.wait_exit(WAIT);
    assert_eq!(code, 0);
    assert!(took < Duration::from_secs(3), "{took:?}");
}

#[test]
fn bad_arguments_fail_with_a_fatal_event() {
    let mut h = Helper::start(&["connect", "not-a-code"]);
    let e = h.wait_for("error", WAIT);
    assert_eq!(e["fatal"], true);
    assert_eq!(h.wait_exit(WAIT).0, 1);
    let code = format!("{}.{}", "a".repeat(52), "a".repeat(24));
    let mut h = Helper::start(&["connect", &code, "--listen", "0.0.0.0:0"]);
    assert!(h.wait_for("error", WAIT)["message"].as_str().unwrap().contains("loopback"));
}

/// `--ephemeral`: works without a key file, and gives a new code (id and token) every start.
#[test]
fn ephemeral_needs_no_key_file_and_gives_a_new_code_each_start() {
    let target = echo_server();
    let dir = tmpdir("ephemeral");
    let t = target.to_string();
    let mut codes = vec![];
    for _ in 0..2 {
        let udp = free_udp_port().to_string();
        let mut h = Helper::start(&["serve", "--offline-test", "--ephemeral", "--target", &t, "--port", &udp]);
        let ready = h.wait_for("ready", WAIT);
        let code = ready["code"].as_str().unwrap().to_string();
        assert_eq!(code.len(), 77);
        if codes.is_empty() {
            let (_client, port) = start_client(&code, udp.parse().unwrap(), &[]);
            assert_eq!(echo_once(port, b"eph").unwrap(), b"eph");
        }
        codes.push(code);
        h.close_stdin();
        h.wait_exit(WAIT);
    }
    assert_ne!(codes[0].split('.').next(), codes[1].split('.').next(), "a new endpoint id");
    assert_ne!(codes[0].split('.').nth(1), codes[1].split('.').nth(1), "a new token");
    let out = Command::new(BIN)
        .args(["serve", "--ephemeral", "--key-file", dir.join("k").to_str().unwrap()])
        .output()
        .unwrap();
    assert!(!out.status.success(), "--ephemeral and --key-file together are refused");
}
