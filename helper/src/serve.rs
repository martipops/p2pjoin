//! `serve`: admit peers that show the access token, and forward their streams to one TCP target.

use std::{
    net::SocketAddr,
    path::PathBuf,
    sync::{
        Arc,
        atomic::{AtomicUsize, Ordering},
    },
    time::{Duration, Instant},
};

use anyhow::Result;
use clap::Args;
use iroh::{
    Endpoint, SecretKey,
    endpoint::{Connection, IncomingAddr},
};
use serde_json::json;
use tokio::{net::TcpStream, sync::Semaphore};
use tracing::info;

use crate::{
    ALPN, Common,
    code::{self, JoinCode, TOKEN_LEN},
    emit,
    limits::{ActiveConns, Admission, Limits, LogLimiter, TokenBucket, Via},
    path_kind, refuse_log, secret, watch_paths,
};

/// How long `serve` waits for a home relay before printing the code anyway.
const ONLINE_TIMEOUT: Duration = Duration::from_secs(10);
/// How long the startup check of the Minecraft port may take.
const TARGET_PROBE_TIMEOUT: Duration = Duration::from_secs(2);
/// How long to connect to Minecraft for one stream.
const BACKEND_CONNECT_TIMEOUT: Duration = Duration::from_secs(5);
/// At most one refusal log line per reason this often.
const REFUSAL_LOG_EVERY: Duration = Duration::from_secs(10);
/// QUIC close codes the client may show.
const CLOSE_TOO_MANY: u8 = 1;
const CLOSE_ACCESS_DENIED: u8 = 2;
const CLOSE_TOO_SLOW: u8 = 3;
const CLOSE_IDLE: u8 = 4;

#[derive(Args)]
pub struct ServeArgs {
    /// The only address the tunnel forwards to (numeric IP and port).
    #[arg(long, default_value = "127.0.0.1:25565")]
    target: SocketAddr,
    /// The server's secret key (32 bytes). Created on first run; keeps the code's first part stable.
    #[arg(long, required_unless_present = "ephemeral", conflicts_with = "ephemeral")]
    key_file: Option<PathBuf>,
    /// The access token (15 bytes). Created on first run; delete it to get a new code and lock out
    /// everyone holding the old one. Default: `access.token` next to the key file.
    #[arg(long, conflicts_with = "ephemeral")]
    token_file: Option<PathBuf>,
    /// Keep the key and the access token in memory only: a new code every start, and nothing written
    /// to disk. For hosting a singleplayer world; the only way to host on Windows.
    #[arg(long)]
    ephemeral: bool,
    /// UDP port for the iroh endpoint (0 = random). A fixed port helps if you ever forward it.
    #[arg(long, default_value_t = 0)]
    port: u16,
    #[command(flatten)]
    limits: Limits,
    #[command(flatten)]
    pub common: Common,
}

struct Shared {
    target: SocketAddr,
    token: [u8; TOKEN_LEN],
    limits: Limits,
    admission: Admission,
    active: ActiveConns,
    backend: Arc<Semaphore>,
    log: LogLimiter,
}

fn random(len: usize) -> Vec<u8> {
    let mut b = vec![0u8; len];
    secret::getrandom(&mut b);
    b
}

/// The key and token: fresh in memory with `--ephemeral`, otherwise from (or created in) the files.
fn secrets(args: &ServeArgs) -> Result<([u8; 32], [u8; TOKEN_LEN])> {
    let Some(key_file) = args.key_file.as_ref().filter(|_| !args.ephemeral) else {
        return Ok((random(32).try_into().unwrap(), random(TOKEN_LEN).try_into().unwrap()));
    };
    // Secret files aren't ACL-checked on Windows (secret.rs), so stored keys are not offered there.
    if cfg!(windows) {
        anyhow::bail!("a stored server key is not supported on Windows: host on Linux or macOS, or use --ephemeral");
    }
    let key = secret::load_or_create(key_file, 32, || random(32))?.try_into().unwrap();
    let token_path = args.token_file.clone().unwrap_or_else(|| crate::default_token_path(key_file));
    let token = secret::load_or_create(&token_path, TOKEN_LEN, || random(TOKEN_LEN))?.try_into().unwrap();
    Ok((key, token))
}

pub async fn serve(args: ServeArgs) -> Result<Endpoint> {
    let (key, token) = secrets(&args)?;
    let endpoint = crate::bind_endpoint(SecretKey::from_bytes(&key), &args.common, vec![ALPN.to_vec()], args.port).await?;
    let online = if args.common.offline_test {
        true
    } else {
        let ok = tokio::time::timeout(ONLINE_TIMEOUT, endpoint.online()).await.is_ok();
        if !ok {
            tracing::warn!("no relay connection yet; direct connections may still work");
        }
        ok
    };
    let reachable = probe_target(args.target).await;
    if !reachable {
        tracing::warn!("nothing is listening on {} yet; players will not get through", args.target);
    }
    let code = JoinCode { id: endpoint.id(), token }.encode();
    info!("join code ready (endpoint {})", endpoint.id().fmt_short());
    emit(json!({
        "event": "ready",
        "code": code,
        "online": online,
        "target": args.target.to_string(),
        "target_reachable": reachable,
        "port": endpoint.bound_sockets().first().map(|s| s.port()),
    }));

    let shared = Arc::new(Shared {
        target: args.target,
        token,
        admission: Admission::new(&args.limits),
        active: ActiveConns::new(args.limits.max_conns, args.limits.max_conns_per_peer),
        backend: Arc::new(Semaphore::new(args.limits.max_backend)),
        log: LogLimiter::new(REFUSAL_LOG_EVERY),
        limits: args.limits,
    });
    let ep = endpoint.clone();
    tokio::spawn(async move {
        while let Some(incoming) = ep.accept().await {
            let s = shared.clone();
            let (via, source) = match incoming.remote_addr() {
                IncomingAddr::Ip(addr) => (Via::Direct, addr.ip().to_canonical().to_string()),
                // The relay says which peer it forwards: budget per peer id, not per relay.
                // Keyed by the peer id alone, so one identity has one budget across every relay.
                IncomingAddr::Relay { endpoint_id, .. } => (Via::Relay, format!("peer {endpoint_id} (relayed)")),
                // Unknown future transports share the relay class: one pool, no per-IP budget.
                _ => (Via::Relay, "other".to_string()),
            };
            let pending_slot = match s.admission.check(via, &source) {
                Ok(slot) => slot,
                Err(why) => {
                    match why {
                        "source-rate" => refuse_log!(s.log, "source-rate", "refusing handshakes from {source}: over its rate"),
                        "pending" => refuse_log!(s.log, "pending", "refusing a handshake from {source}: too many pending"),
                        _ => refuse_log!(s.log, "rate", "refusing a handshake from {source}: over the {via:?} accept rate"),
                    }
                    incoming.refuse();
                    continue;
                }
            };
            tokio::spawn(async move {
                let deadline = Instant::now() + s.limits.admission_timeout();
                let conn = match tokio::time::timeout_at(deadline.into(), incoming).await {
                    Ok(Ok(c)) => c,
                    Ok(Err(e)) => {
                        refuse_log!(s.log, "handshake", "handshake from {source} failed: {e}");
                        return;
                    }
                    Err(_) => {
                        refuse_log!(s.log, "slow", "handshake from {source} timed out");
                        return;
                    }
                };
                let Some(mut send) = admit(&conn, &s, deadline, &source).await else {
                    return;
                };
                drop(pending_slot);
                let peer = conn.remote_id();
                let short = peer.fmt_short().to_string();
                let Some(_active_slot) = s.active.acquire(peer) else {
                    refuse_log!(s.log, "full", "{short}: too many connections, closing");
                    conn.close(CLOSE_TOO_MANY.into(), b"too many connections");
                    return;
                };
                if send.write_all(&[code::ACCEPTED]).await.is_err() || send.finish().is_err() {
                    return;
                }
                info!("{short}: admitted ({})", path_kind(&conn));
                emit(json!({"event": "peer_connected", "peer": short}));
                watch_paths(conn.clone(), short.clone());
                let why = serve_streams(&conn, &s, &short).await;
                info!("{short}: disconnected ({why})");
                emit(json!({"event": "peer_disconnected", "peer": short, "reason": why}));
            });
        }
    });
    Ok(endpoint)
}

/// Check the hello on the first stream before `deadline`. Closes the connection on failure.
async fn admit(conn: &Connection, s: &Shared, deadline: Instant, source: &str) -> Option<iroh::endpoint::SendStream> {
    let hello = tokio::time::timeout_at(deadline.into(), async {
        let (send, mut recv) = conn.accept_bi().await?;
        code::check_hello(&mut recv, &s.token).await?;
        anyhow::Ok(send)
    })
    .await;
    match hello {
        Ok(Ok(send)) => Some(send),
        Ok(Err(e)) => {
            refuse_log!(s.log, "denied", "denied {} from {source}: {e:#}", conn.remote_id().fmt_short());
            conn.close(CLOSE_ACCESS_DENIED.into(), b"access denied");
            None
        }
        Err(_) => {
            refuse_log!(s.log, "slow", "{} from {source} did not show a token in time", conn.remote_id().fmt_short());
            conn.close(CLOSE_TOO_SLOW.into(), b"too slow");
            None
        }
    }
}

/// Each bi-stream on an admitted connection becomes one TCP connection to the target.
/// Returns why the connection ended.
async fn serve_streams(conn: &Connection, s: &Arc<Shared>, who: &str) -> &'static str {
    let streams = TokenBucket::per_minute(s.limits.streams_per_minute, s.limits.stream_burst);
    let open = Arc::new(Semaphore::new(s.limits.max_streams_per_conn));
    let active = Arc::new(AtomicUsize::new(0));
    let last_activity = Arc::new(std::sync::Mutex::new(Instant::now()));
    let idle = s.limits.idle_timeout();
    loop {
        let wait = if active.load(Ordering::SeqCst) == 0 {
            (*last_activity.lock().unwrap() + idle).saturating_duration_since(Instant::now())
        } else {
            idle
        };
        let (send, recv) = tokio::select! {
            r = conn.accept_bi() => match r {
                Ok(x) => x,
                Err(_) => return "closed",
            },
            _ = tokio::time::sleep(wait.max(Duration::from_millis(50))) => {
                let idle_for = last_activity.lock().unwrap().elapsed();
                if active.load(Ordering::SeqCst) == 0 && idle_for >= idle {
                    conn.close(CLOSE_IDLE.into(), b"idle");
                    return "idle";
                }
                continue;
            }
        };
        if !streams.try_take() {
            refuse_log!(s.log, "streams", "{who}: streams over the rate limit, dropping one");
            continue;
        }
        let Ok(permit) = open.clone().try_acquire_owned() else {
            refuse_log!(s.log, "open", "{who}: too many open streams, dropping one");
            continue;
        };
        let Ok(backend) = s.backend.clone().try_acquire_owned() else {
            refuse_log!(s.log, "backend", "{who}: server-wide stream budget used up, dropping one");
            continue;
        };
        *last_activity.lock().unwrap() = Instant::now();
        active.fetch_add(1, Ordering::SeqCst);
        let (who, target, active, last_activity) = (who.to_string(), s.target, active.clone(), last_activity.clone());
        tokio::spawn(async move {
            let _permits = (permit, backend);
            match tokio::time::timeout(BACKEND_CONNECT_TIMEOUT, TcpStream::connect(target)).await {
                Ok(Ok(tcp)) => {
                    // Minecraft sees this local port as the player's address; log it so an admin can
                    // match a login line to a peer.
                    let local = tcp.local_addr().ok();
                    if let Some(local) = local {
                        info!("{who}: forwarding as {local}");
                        emit(json!({"event": "forward", "peer": who, "local_port": local.port(), "local_ip": local.ip().to_string()}));
                    }
                    crate::connect::pipe(tcp, send, recv).await;
                    if let Some(local) = local {
                        emit(json!({"event": "forward_closed", "peer": who, "local_port": local.port()}));
                    }
                }
                Ok(Err(e)) => tracing::warn!("{who}: cannot reach {target}: {e}"),
                Err(_) => tracing::warn!("{who}: timed out reaching {target}"),
            }
            *last_activity.lock().unwrap() = Instant::now();
            active.fetch_sub(1, Ordering::SeqCst);
        });
    }
}

async fn probe_target(target: SocketAddr) -> bool {
    matches!(tokio::time::timeout(TARGET_PROBE_TIMEOUT, TcpStream::connect(target)).await, Ok(Ok(_)))
}
