//! p2pjoin-helper: a small iroh tunnel for one TCP service (a Minecraft server).
//!
//! `serve` runs next to the server: it opens an iroh endpoint, admits peers that show the access
//! token from the join code, and pipes their streams to the one target TCP port, and nothing else.
//! `connect` runs next to the player: it listens on a loopback port and pipes every local TCP
//! connection over one iroh connection to the server.
//!
//! The mod starts this binary as a child process and reads one JSON object per line from stdout
//! (see `events`). Logs go to stderr. With `--exit-on-stdin-eof` the helper quits when its stdin
//! closes, so it never outlives Minecraft. SIGTERM and Ctrl-C also stop it, at any point,
//! including during startup.

mod code;
mod connect;
mod limits;
mod secret;
mod serve;

use std::{net::SocketAddr, path::PathBuf, time::Duration};

use anyhow::{Context, Result};
use clap::{Args, Parser, Subcommand};
use iroh::{Endpoint, RelayMap, RelayMode, RelayUrl, SecretKey, endpoint::presets};
use serde_json::json;

/// ALPN of the tunnel. A peer speaking anything else is refused in the handshake.
pub const ALPN: &[u8] = b"p2pjoin/mc-tcp/2";
/// How long a clean shutdown may take before we just exit.
const CLOSE_TIMEOUT: Duration = Duration::from_secs(3);

#[derive(Parser)]
#[command(version, about = "iroh P2P tunnel for a Minecraft server")]
struct Cli {
    #[command(subcommand)]
    cmd: Cmd,
}

#[derive(Subcommand)]
enum Cmd {
    /// Expose one local TCP port (the Minecraft server) over iroh.
    Serve(serve::ServeArgs),
    /// Open a loopback port that tunnels to a server's join code.
    Connect(connect::ConnectArgs),
}

#[derive(Args, Clone)]
pub struct Common {
    /// Use this relay instead of n0's public relays (e.g. a self-hosted iroh-relay).
    #[arg(long)]
    relay: Option<RelayUrl>,
    /// Testing: disable direct paths so all traffic goes through the relay.
    #[arg(long)]
    relay_only: bool,
    /// Testing: no relay, no discovery, loopback only (peers are given addresses directly).
    #[arg(long, hide = true)]
    offline_test: bool,
    /// Exit when stdin closes (set by the mod so the helper dies with Minecraft).
    #[arg(long)]
    exit_on_stdin_eof: bool,
}

impl Cmd {
    fn common(&self) -> &Common {
        match self {
            Cmd::Serve(a) => &a.common,
            Cmd::Connect(a) => &a.common,
        }
    }
}

/// One JSON event per line on stdout, for the mod to read.
pub fn emit(value: serde_json::Value) {
    use std::io::Write;
    let mut out = std::io::stdout().lock();
    let _ = writeln!(out, "{value}");
    let _ = out.flush();
}

fn main() {
    tracing_subscriber::fmt()
        .with_writer(std::io::stderr)
        .with_ansi(false)
        .with_env_filter(
            tracing_subscriber::EnvFilter::try_from_default_env()
                .unwrap_or_else(|_| "p2pjoin_helper=info,iroh=warn".into()),
        )
        .init();
    let mut cli = Cli::parse();
    // A join code given as `-` comes on stdin's first line, so it never shows in the process list.
    if let Cmd::Connect(args) = &mut cli.cmd
        && args.code == "-"
    {
        match read_secret_line() {
            Ok(code) => args.code = code,
            Err(e) => {
                emit(json!({"event": "error", "fatal": true, "message": format!("reading the join code from stdin: {e}")}));
                std::process::exit(1);
            }
        }
    }
    let (stop_tx, stop_rx) = tokio::sync::watch::channel(false);
    // Lifetime supervision starts before anything else. Stdin is read on a plain thread: a blocking
    // read cannot be cancelled, and on a Tokio blocking thread it would hold up runtime shutdown.
    if cli.cmd.common().exit_on_stdin_eof {
        std::thread::Builder::new()
            .name("stdin-watch".into())
            .spawn(move || {
                use std::io::Read;
                let mut buf = [0u8; 256];
                let mut stdin = std::io::stdin().lock();
                while let Ok(n) = stdin.read(&mut buf) {
                    if n == 0 {
                        break;
                    }
                }
                let _ = stop_tx.send(true);
            })
            .expect("spawning the stdin watcher");
    } else {
        std::mem::forget(stop_tx);
    }
    let rt = tokio::runtime::Builder::new_multi_thread().enable_all().build().expect("tokio runtime");
    let code = rt.block_on(run(cli.cmd, stop_rx));
    // Exit right away: nothing left is worth waiting for, and the stdin thread may still be blocked.
    std::process::exit(code);
}

/// Longest stdin line accepted for a secret; a join code is 77 characters.
const MAX_SECRET_LINE: u64 = 256;

/// One line from stdin, at most `MAX_SECRET_LINE` bytes. Reads byte by byte so nothing past the
/// line is consumed. Before the runtime exists, so SIGTERM still has its default action here.
fn read_secret_line() -> std::io::Result<String> {
    use std::io::Read;
    let mut line = Vec::new();
    let mut stdin = std::io::stdin().lock().take(MAX_SECRET_LINE);
    let mut b = [0u8; 1];
    loop {
        if stdin.read(&mut b)? == 0 {
            return Err(std::io::Error::new(std::io::ErrorKind::UnexpectedEof, "no line"));
        }
        if b[0] == b'\n' {
            break;
        }
        line.push(b[0]);
    }
    String::from_utf8(line)
        .map(|s| s.trim().to_string())
        .map_err(|_| std::io::Error::new(std::io::ErrorKind::InvalidData, "not UTF-8"))
}

async fn run(cmd: Cmd, stop_rx: tokio::sync::watch::Receiver<bool>) -> i32 {
    let shutdown = shutdown_signal(stop_rx);
    tokio::pin!(shutdown);
    let started = async {
        match cmd {
            Cmd::Serve(args) => serve::serve(args).await,
            Cmd::Connect(args) => connect::connect(args).await,
        }
    };
    let endpoint = tokio::select! {
        r = started => match r {
            Ok(ep) => ep,
            Err(err) => {
                tracing::error!("{err:#}");
                emit(json!({"event": "error", "fatal": true, "message": format!("{err:#}")}));
                return 1;
            }
        },
        _ = &mut shutdown => {
            tracing::info!("stopped during startup");
            emit(json!({"event": "stopping"}));
            return 0;
        }
    };
    shutdown.await;
    tracing::info!("shutting down");
    emit(json!({"event": "stopping"}));
    let _ = tokio::time::timeout(CLOSE_TIMEOUT, endpoint.close()).await;
    0
}

async fn shutdown_signal(mut stop_rx: tokio::sync::watch::Receiver<bool>) {
    #[cfg(unix)]
    let mut term = tokio::signal::unix::signal(tokio::signal::unix::SignalKind::terminate()).ok();
    #[cfg(unix)]
    let terminate = async {
        match term.as_mut() {
            Some(s) => {
                s.recv().await;
            }
            None => std::future::pending::<()>().await,
        }
    };
    #[cfg(not(unix))]
    let terminate = std::future::pending::<()>();
    let stdin_closed = async {
        while !*stop_rx.borrow() {
            if stop_rx.changed().await.is_err() {
                std::future::pending::<()>().await;
            }
        }
    };
    tokio::select! {
        _ = tokio::signal::ctrl_c() => {}
        _ = stdin_closed => {}
        _ = terminate => {}
    }
}

pub async fn bind_endpoint(
    secret: SecretKey,
    common: &Common,
    alpns: Vec<Vec<u8>>,
    port: u16,
) -> Result<Endpoint> {
    if common.offline_test {
        return Endpoint::builder(presets::Minimal)
            .secret_key(secret)
            .alpns(alpns)
            .bind_addr(SocketAddr::from(([127, 0, 0, 1], port)))?
            .bind()
            .await
            .context("binding the iroh endpoint");
    }
    let mut builder = Endpoint::builder(presets::N0).secret_key(secret).alpns(alpns);
    if let Some(url) = &common.relay {
        builder = builder.relay_mode(RelayMode::Custom(RelayMap::from(url.clone())));
    }
    if common.relay_only {
        builder = builder.clear_ip_transports();
    } else if port != 0 {
        builder = builder.bind_addr(SocketAddr::from(([0, 0, 0, 0], port)))?;
    }
    builder.bind().await.context("binding the iroh endpoint")
}

/// Describe which path a connection is using right now.
pub fn path_kind(conn: &iroh::endpoint::Connection) -> &'static str {
    let paths = conn.paths();
    match paths.iter().find(|p| p.is_selected()) {
        Some(p) if p.is_relay() => "relay",
        Some(_) => "direct",
        None => "unknown",
    }
}

fn selected_rtt_ms(conn: &iroh::endpoint::Connection) -> Option<u64> {
    conn.paths().iter().find(|p| p.is_selected()).map(|p| p.rtt().as_millis() as u64)
}

/// Report path changes (relay -> direct after hole punching) for the life of a connection.
pub fn watch_paths(conn: iroh::endpoint::Connection, who: String) {
    tokio::spawn(async move {
        let mut last = "";
        loop {
            let kind = path_kind(&conn);
            if kind != last {
                let rtt = selected_rtt_ms(&conn);
                tracing::info!("{who}: path is now {kind} (rtt {rtt:?} ms)");
                emit(json!({"event": "path", "peer": who, "path": kind, "rtt_ms": rtt}));
                last = kind;
            }
            tokio::select! {
                _ = conn.closed() => return,
                _ = tokio::time::sleep(Duration::from_secs(1)) => {}
            }
        }
    });
}

/// Where `serve` keeps its secrets by default: next to each other.
pub fn default_token_path(key_file: &std::path::Path) -> PathBuf {
    key_file.with_file_name("access.token")
}
