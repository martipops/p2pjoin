//! `connect`: a loopback port that tunnels to a join code.
//!
//! - One QUIC connection is shared by every local socket (server list ping + game).
//! - Local sockets are admitted up to `--max-local-sockets`; extra ones are closed at once.
//! - Only one dial runs at a time. If it fails, every socket waiting on it fails too, and new
//!   sockets fail fast until a backoff (2 s, doubling to 30 s) has passed, so a dead server never
//!   builds a queue of sockets dialing one after another.
//! - A connection that has carried no stream for `--reuse-idle-secs` is replaced by a fresh dial
//!   rather than reused, because the server may have closed it as idle and the close may still be
//!   in flight. If opening a stream fails anyway, the socket redials once.

use std::{
    net::SocketAddr,
    sync::{
        Arc,
        atomic::{AtomicUsize, Ordering},
    },
    time::{Duration, Instant},
};

use anyhow::{Result, anyhow, bail};
use clap::Args;
use iroh::{Endpoint, EndpointAddr, SecretKey, endpoint::Connection};
use serde_json::json;
use tokio::{
    net::{TcpListener, TcpStream},
    sync::{Mutex, Semaphore},
};
use tracing::{info, warn};

use crate::{ALPN, Common, code::JoinCode, emit, limits::LogLimiter, path_kind, refuse_log, watch_paths};

const FIRST_BACKOFF: Duration = Duration::from_secs(2);
const MAX_BACKOFF: Duration = Duration::from_secs(30);
const REFUSAL_LOG_EVERY: Duration = Duration::from_secs(10);

#[derive(Args)]
pub struct ConnectArgs {
    /// The server's join code (`<id>.<token>`), or `-` to read it from the first line of stdin, which
    /// keeps it out of the process list. The mod always uses `-`.
    pub code: String,
    /// Loopback address Minecraft connects to (port 0 = pick a free one).
    #[arg(long, default_value = "127.0.0.1:0")]
    listen: SocketAddr,
    /// Local sockets served at once; more are closed straight away.
    #[arg(long, default_value_t = 16)]
    max_local_sockets: usize,
    /// Seconds to wait for the server when dialing.
    #[arg(long, default_value_t = 20)]
    dial_timeout_secs: u64,
    /// Seconds without any stream after which the shared connection is redialed instead of reused.
    #[arg(long, default_value_t = 60)]
    reuse_idle_secs: u64,
    /// Testing: the server's address, instead of finding it by discovery.
    #[arg(long, hide = true)]
    direct_addr: Option<SocketAddr>,
    #[command(flatten)]
    pub common: Common,
}

enum Dial {
    Idle,
    Up(Connection),
    Failed { retry_at: Instant, backoff: Duration, message: String },
}

struct Dialer {
    endpoint: Endpoint,
    server: EndpointAddr,
    code: JoinCode,
    timeout: Duration,
    reuse_idle: Duration,
    state: Mutex<Dial>,
    /// Streams piping now (for the reuse-idle rule), and when the last one closed.
    active: AtomicUsize,
    /// Local sockets being served, waiting for a dial or piping. Changed and reported under one
    /// lock, so the `streams` events leave in the order the count changed.
    sockets: std::sync::Mutex<usize>,
    idle_since: std::sync::Mutex<Instant>,
}

pub async fn connect(args: ConnectArgs) -> Result<Endpoint> {
    let code = JoinCode::parse(&args.code)?;
    if !args.listen.ip().is_loopback() {
        bail!("--listen must be a loopback address");
    }
    let endpoint = crate::bind_endpoint(SecretKey::generate(), &args.common, vec![], 0).await?;
    let listener = TcpListener::bind(args.listen).await.map_err(|e| anyhow!("binding the local port: {e}"))?;
    let port = listener.local_addr()?.port();
    info!("listening on 127.0.0.1:{port} for {}", code.id.fmt_short());
    emit(json!({"event": "listening", "port": port}));

    let mut server = EndpointAddr::new(code.id);
    if let Some(addr) = args.direct_addr {
        server = server.with_ip_addr(addr);
    }
    let dialer = Arc::new(Dialer {
        endpoint: endpoint.clone(),
        server,
        code,
        timeout: Duration::from_secs(args.dial_timeout_secs),
        reuse_idle: Duration::from_secs(args.reuse_idle_secs),
        state: Mutex::new(Dial::Idle),
        active: AtomicUsize::new(0),
        sockets: std::sync::Mutex::new(0),
        idle_since: std::sync::Mutex::new(Instant::now()),
    });
    let sockets = Arc::new(Semaphore::new(args.max_local_sockets));
    let log = Arc::new(LogLimiter::new(REFUSAL_LOG_EVERY));
    tokio::spawn(async move {
        loop {
            let (tcp, from) = match listener.accept().await {
                Ok(x) => x,
                Err(e) => {
                    refuse_log!(log, "accept", "accept failed: {e}");
                    tokio::time::sleep(Duration::from_millis(100)).await;
                    continue;
                }
            };
            let Ok(permit) = sockets.clone().try_acquire_owned() else {
                refuse_log!(log, "sockets", "too many local connections, closing one");
                drop(tcp);
                continue;
            };
            let dialer = dialer.clone();
            let counted = SocketCount::new(dialer.clone());
            tokio::spawn(async move {
                let _permit = permit;
                let _counted = counted;
                // Each local socket's outcome, keyed by its port, so the mod can tell a probe's own result
                // apart from any other socket's (reused, redialed or in backoff alike).
                let port = from.port();
                // Two tries: the first may hit a connection the server just closed.
                for attempt in 0..2 {
                    let conn = match dialer.get().await {
                        Ok(c) => c,
                        Err(e) => {
                            warn!("cannot reach the server: {e:#}");
                            emit(json!({"event": "dial", "port": port, "ok": false, "message": format!("{e:#}")}));
                            return;
                        }
                    };
                    match conn.open_bi().await {
                        Ok((send, recv)) => {
                            emit(json!({"event": "dial", "port": port, "ok": true}));
                            dialer.stream_opened();
                            pipe(tcp, send, recv).await;
                            dialer.stream_closed();
                            return;
                        }
                        Err(e) => {
                            warn!("cannot open a stream (attempt {}): {e}", attempt + 1);
                            dialer.forget(&conn).await;
                        }
                    }
                }
                emit(json!({"event": "dial", "port": port, "ok": false, "message": "the connection to the server was lost"}));
            });
        }
    });
    Ok(endpoint)
}

impl Dialer {
    /// The shared connection, dialing it if needed. Fails fast during backoff.
    async fn get(&self) -> Result<Connection> {
        let mut state = self.state.lock().await;
        match &*state {
            Dial::Up(c) if c.close_reason().is_none() && self.fresh_enough() => return Ok(c.clone()),
            Dial::Up(c) => c.close(0u8.into(), b"redialing"),
            Dial::Failed { retry_at, message, .. } if Instant::now() < *retry_at => {
                bail!("{message} (retrying in {}s)", retry_at.saturating_duration_since(Instant::now()).as_secs() + 1)
            }
            _ => {}
        }
        let backoff = match &*state {
            Dial::Failed { backoff, .. } => (*backoff * 2).min(MAX_BACKOFF),
            _ => FIRST_BACKOFF,
        };
        match tokio::time::timeout(self.timeout, self.dial()).await.unwrap_or_else(|_| Err(anyhow!("timed out"))) {
            Ok(conn) => {
                info!("connected to {} ({})", self.code.id.fmt_short(), path_kind(&conn));
                emit(json!({"event": "connected", "path": path_kind(&conn)}));
                watch_paths(conn.clone(), "server".into());
                *state = Dial::Up(conn.clone());
                Ok(conn)
            }
            Err(e) => {
                let message = format!("{e:#}");
                emit(json!({"event": "error", "fatal": false, "message": message}));
                *state = Dial::Failed { retry_at: Instant::now() + backoff, backoff, message: message.clone() };
                Err(anyhow!(message))
            }
        }
    }

    fn fresh_enough(&self) -> bool {
        self.active.load(Ordering::SeqCst) > 0 || self.idle_since.lock().unwrap().elapsed() < self.reuse_idle
    }

    fn stream_opened(&self) {
        self.active.fetch_add(1, Ordering::SeqCst);
    }

    fn stream_closed(&self) {
        self.active.fetch_sub(1, Ordering::SeqCst);
        *self.idle_since.lock().unwrap() = Instant::now();
    }

    fn sockets_changed(&self, delta: isize) {
        let mut n = self.sockets.lock().unwrap();
        *n = n.saturating_add_signed(delta);
        emit(json!({"event": "streams", "active": *n}));
    }

    /// Drop the shared connection if it is still this one, so the next socket dials afresh.
    async fn forget(&self, conn: &Connection) {
        let mut state = self.state.lock().await;
        if let Dial::Up(c) = &*state
            && c.stable_id() == conn.stable_id()
        {
            *state = Dial::Idle;
        }
    }

    async fn dial(&self) -> Result<Connection> {
        let conn = self.endpoint.connect(self.server.clone(), ALPN).await?;
        let (mut send, mut recv) = conn.open_bi().await?;
        crate::code::send_hello(&mut send, &mut recv, &self.code.token).await?;
        Ok(conn)
    }
}

/// Counts one local socket from accept (before any dial) until its task ends.
struct SocketCount(Arc<Dialer>);

impl SocketCount {
    fn new(d: Arc<Dialer>) -> Self {
        d.sockets_changed(1);
        Self(d)
    }
}

impl Drop for SocketCount {
    fn drop(&mut self) {
        self.0.sockets_changed(-1);
    }
}

pub async fn pipe(tcp: TcpStream, send: iroh::endpoint::SendStream, recv: iroh::endpoint::RecvStream) {
    let _ = tcp.set_nodelay(true);
    let mut tcp = tcp;
    let mut quic = tokio::io::join(recv, send);
    match tokio::io::copy_bidirectional(&mut tcp, &mut quic).await {
        Ok((a, b)) => info!("stream closed ({a} bytes from the local side, {b} from the peer)"),
        Err(e) => info!("stream ended: {e}"),
    }
}
