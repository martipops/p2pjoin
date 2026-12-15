//! Abuse limits for `serve`.
//!
//! The endpoint id is public (it is how peers find the server), so anyone can start a QUIC
//! handshake. What we bound:
//! - **Before admission** (no valid access token yet): handshakes plus the token check must finish
//!   within `admission_timeout`. Direct peers and relayed peers are separate classes, each with its
//!   own pending pool and accept rate, so a flood of one cannot starve the other. Within the direct
//!   class each IP has its own rate bucket and pending cap, checked *before* the shared rate, so one
//!   source spends only its own budget (see [`Admission`]).
//! - **After admission**: peers at once, connections per peer id, streams per connection (open and
//!   per minute), and an aggregate budget of TCP connections to Minecraft across all peers.
//!   A connection with no open stream for `idle_timeout` is closed; the client reconnects on demand.
//! - Refusal logs are throttled so a flood cannot fill the server log.

use std::{
    collections::HashMap,
    hash::Hash,
    sync::{Arc, Mutex},
    time::{Duration, Instant},
};

use clap::Args;
use iroh::EndpointId;

#[derive(Args, Clone, Debug)]
pub struct Limits {
    /// Direct handshakes accepted per minute, all IPs together (CPU guard).
    #[arg(long, default_value_t = 120)]
    pub accepts_per_minute: u32,
    /// Burst of direct handshakes above that rate.
    #[arg(long, default_value_t = 30)]
    pub accept_burst: u32,
    /// Direct handshakes accepted per minute from one IP. Checked before the shared rate.
    #[arg(long, default_value_t = 12)]
    pub accepts_per_minute_per_ip: u32,
    /// Burst from one IP.
    #[arg(long, default_value_t = 4)]
    pub accept_burst_per_ip: u32,
    /// Direct handshakes that have not shown a valid access token yet, at once.
    #[arg(long, default_value_t = 16)]
    pub max_pending: usize,
    /// Of those, at most this many from one IP.
    #[arg(long, default_value_t = 4)]
    pub max_pending_per_source: usize,
    /// Relayed handshakes accepted per minute (all relayed peers arrive via the relay's address).
    #[arg(long, default_value_t = 60)]
    pub relay_accepts_per_minute: u32,
    /// Burst of relayed handshakes.
    #[arg(long, default_value_t = 20)]
    pub relay_accept_burst: u32,
    /// Relayed handshakes pending at once, a pool separate from direct ones. Each relayed peer id
    /// also gets the per-IP rate and pending cap (`--accepts-per-minute-per-ip`,
    /// `--max-pending-per-source`), checked first.
    #[arg(long, default_value_t = 16)]
    pub max_pending_relay: usize,
    /// Seconds a new connection gets to finish the handshake and show the access token.
    #[arg(long, default_value_t = 10)]
    pub admission_timeout_secs: u64,
    /// Admitted peers connected at once.
    #[arg(long, default_value_t = 32)]
    pub max_conns: usize,
    /// Admitted connections at once from one peer id.
    #[arg(long, default_value_t = 2)]
    pub max_conns_per_peer: usize,
    /// New streams (TCP connections to Minecraft) per minute on one connection.
    #[arg(long, default_value_t = 30)]
    pub streams_per_minute: u32,
    /// Burst of streams above that rate (the server list pings a few at once).
    #[arg(long, default_value_t = 10)]
    pub stream_burst: u32,
    /// Streams open at once on one connection.
    #[arg(long, default_value_t = 4)]
    pub max_streams_per_conn: usize,
    /// TCP connections to Minecraft open at once, all peers together.
    #[arg(long, default_value_t = 48)]
    pub max_backend: usize,
    /// Seconds an admitted connection may sit with no open stream before it is closed.
    #[arg(long, default_value_t = 600)]
    pub idle_timeout_secs: u64,
}

impl Limits {
    pub fn admission_timeout(&self) -> Duration {
        Duration::from_secs(self.admission_timeout_secs)
    }
    pub fn idle_timeout(&self) -> Duration {
        Duration::from_secs(self.idle_timeout_secs)
    }
}

/// A plain token bucket: `burst` tokens, refilled at `rate` per minute.
pub struct TokenBucket {
    state: Mutex<(f64, Instant)>,
    per_sec: f64,
    burst: f64,
}

impl TokenBucket {
    pub fn per_minute(rate: u32, burst: u32) -> Self {
        let burst = f64::from(burst.max(1));
        Self { state: Mutex::new((burst, Instant::now())), per_sec: f64::from(rate) / 60.0, burst }
    }

    pub fn try_take(&self) -> bool {
        let mut s = self.state.lock().unwrap();
        let now = Instant::now();
        s.0 = (s.0 + now.duration_since(s.1).as_secs_f64() * self.per_sec).min(self.burst);
        s.1 = now;
        if s.0 >= 1.0 {
            s.0 -= 1.0;
            true
        } else {
            false
        }
    }
}

/// Token buckets per key (e.g. per source IP), in a bounded map. When the map is full, buckets
/// that have refilled completely (sources gone quiet) are dropped; if none have, a new key is
/// refused rather than growing the map.
pub struct KeyedBuckets {
    map: Mutex<HashMap<String, (f64, Instant)>>,
    per_sec: f64,
    burst: f64,
    max_keys: usize,
}

impl KeyedBuckets {
    pub fn per_minute(rate: u32, burst: u32, max_keys: usize) -> Self {
        Self {
            map: Mutex::new(HashMap::new()),
            per_sec: f64::from(rate) / 60.0,
            burst: f64::from(burst.max(1)),
            max_keys,
        }
    }

    pub fn try_take(&self, key: &str) -> bool {
        let mut m = self.map.lock().unwrap();
        let now = Instant::now();
        let refill = |(tokens, at): (f64, Instant)| (tokens + now.duration_since(at).as_secs_f64() * self.per_sec).min(self.burst);
        if !m.contains_key(key) && m.len() >= self.max_keys {
            m.retain(|_, v| refill(*v) < self.burst);
            if m.len() >= self.max_keys {
                return false;
            }
        }
        let e = m.entry(key.to_string()).or_insert((self.burst, now));
        e.0 = refill(*e);
        e.1 = now;
        if e.0 >= 1.0 {
            e.0 -= 1.0;
            true
        } else {
            false
        }
    }
}

/// How a handshake reached us.
#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum Via {
    /// Straight from this IP.
    Direct,
    /// Through a relay: the source is the relay, shared by everyone using it.
    Relay,
}

/// Sources tracked for per-IP rates at once.
const MAX_TRACKED_SOURCES: usize = 4096;

/// Pre-admission gate. Order matters for fairness: a source's own budget (rate, pending cap) is
/// checked before the shared rate is spent, so one source that keeps knocking uses up only its own
/// allowance. A direct source is an IP; a relayed source is the peer's endpoint id (the relay tells
/// us which peer it is forwarding). Direct and relayed handshakes have separate pools and rates.
/// A peer that makes up a new endpoint id for every attempt gets past its per-peer budget; the
/// shared relay rate and pool still bound it, and it never reaches Minecraft without the token.
pub struct Admission {
    direct_rate: TokenBucket,
    direct_per_ip: KeyedBuckets,
    direct_pending: PendingConns,
    relay_rate: TokenBucket,
    relay_per_peer: KeyedBuckets,
    relay_pending: PendingConns,
}

impl Admission {
    pub fn new(l: &Limits) -> Self {
        Self {
            direct_rate: TokenBucket::per_minute(l.accepts_per_minute, l.accept_burst),
            direct_per_ip: KeyedBuckets::per_minute(l.accepts_per_minute_per_ip, l.accept_burst_per_ip, MAX_TRACKED_SOURCES),
            direct_pending: PendingConns::new(l.max_pending, l.max_pending_per_source),
            relay_rate: TokenBucket::per_minute(l.relay_accepts_per_minute, l.relay_accept_burst),
            relay_per_peer: KeyedBuckets::per_minute(l.accepts_per_minute_per_ip, l.accept_burst_per_ip, MAX_TRACKED_SOURCES),
            relay_pending: PendingConns::new(l.max_pending_relay, l.max_pending_per_source),
        }
    }

    /// A pending slot, held until the peer is admitted or refused; or the refusal reason.
    /// `source` is the IP (direct) or the peer's endpoint id (relayed).
    pub fn check(&self, via: Via, source: &str) -> Result<Slot<String>, &'static str> {
        let (per_source, pending, shared) = match via {
            Via::Direct => (&self.direct_per_ip, &self.direct_pending, &self.direct_rate),
            Via::Relay => (&self.relay_per_peer, &self.relay_pending, &self.relay_rate),
        };
        if !per_source.try_take(source) {
            return Err("source-rate");
        }
        let slot = pending.acquire(source.to_string()).ok_or("pending")?;
        if !shared.try_take() {
            return Err("rate");
        }
        Ok(slot)
    }
}

/// Counts holders of a key, in total and per key, with caps on both. Releasing is by drop.
pub struct Counter<K: Eq + Hash + Clone> {
    inner: Arc<Mutex<(usize, HashMap<K, usize>)>>,
    max: usize,
    max_per_key: usize,
}

pub struct Slot<K: Eq + Hash + Clone> {
    inner: Arc<Mutex<(usize, HashMap<K, usize>)>>,
    key: K,
}

impl<K: Eq + Hash + Clone> Counter<K> {
    pub fn new(max: usize, max_per_key: usize) -> Self {
        Self { inner: Default::default(), max, max_per_key }
    }

    pub fn acquire(&self, key: K) -> Option<Slot<K>> {
        let mut g = self.inner.lock().unwrap();
        let per = g.1.get(&key).copied().unwrap_or(0);
        if g.0 >= self.max || per >= self.max_per_key {
            return None;
        }
        g.0 += 1;
        g.1.insert(key.clone(), per + 1);
        Some(Slot { inner: self.inner.clone(), key })
    }

    #[cfg(test)]
    pub fn total(&self) -> usize {
        self.inner.lock().unwrap().0
    }
}

impl<K: Eq + Hash + Clone> Drop for Slot<K> {
    fn drop(&mut self) {
        let mut g = self.inner.lock().unwrap();
        g.0 -= 1;
        if let Some(n) = g.1.get_mut(&self.key) {
            *n -= 1;
            if *n == 0 {
                g.1.remove(&self.key);
            }
        }
    }
}

/// Admitted connections, keyed by peer id.
pub type ActiveConns = Counter<EndpointId>;
/// Pending (not yet admitted) handshakes, keyed by where they come from.
pub type PendingConns = Counter<String>;

/// Lets one log line per reason through every `every`, and says how many were held back.
pub struct LogLimiter {
    every: Duration,
    state: Mutex<HashMap<&'static str, (Instant, u64)>>,
}

impl LogLimiter {
    pub fn new(every: Duration) -> Self {
        Self { every, state: Mutex::new(HashMap::new()) }
    }

    /// `Some(n)` if this event should be logged now, where `n` is how many were suppressed since.
    pub fn allow(&self, reason: &'static str) -> Option<u64> {
        let mut s = self.state.lock().unwrap();
        let now = Instant::now();
        match s.get_mut(reason) {
            Some((last, suppressed)) if now.duration_since(*last) < self.every => {
                *suppressed += 1;
                None
            }
            Some((last, suppressed)) => {
                let n = *suppressed;
                *last = now;
                *suppressed = 0;
                Some(n)
            }
            None => {
                s.insert(reason, (now, 0));
                Some(0)
            }
        }
    }
}

/// Log a refusal at most once per interval per reason.
#[macro_export]
macro_rules! refuse_log {
    ($limiter:expr, $reason:literal, $($arg:tt)*) => {
        if let Some(n) = $limiter.allow($reason) {
            if n > 0 {
                tracing::warn!("{} ({} more like this not logged)", format!($($arg)*), n);
            } else {
                tracing::warn!($($arg)*);
            }
        }
    };
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn bucket_allows_burst_then_refuses() {
        let b = TokenBucket::per_minute(0, 3);
        assert!(b.try_take() && b.try_take() && b.try_take());
        assert!(!b.try_take());
    }

    #[test]
    fn per_key_limit_and_release() {
        let a: ActiveConns = Counter::new(10, 1);
        let peer = iroh::SecretKey::generate().public();
        let slot = a.acquire(peer).expect("first");
        assert!(a.acquire(peer).is_none());
        drop(slot);
        assert!(a.acquire(peer).is_some());
    }

    #[test]
    fn pending_caps_total_and_per_source() {
        let p: PendingConns = Counter::new(3, 2);
        let a1 = p.acquire("1.2.3.4".into()).unwrap();
        let _a2 = p.acquire("1.2.3.4".into()).unwrap();
        assert!(p.acquire("1.2.3.4".into()).is_none(), "per-source cap");
        let _b1 = p.acquire("5.6.7.8".into()).unwrap();
        assert!(p.acquire("9.9.9.9".into()).is_none(), "global cap");
        drop(a1);
        let _c = p.acquire("9.9.9.9".into()).expect("room after a release");
        assert_eq!(p.total(), 3);
    }

    fn limits(args: &[&str]) -> Limits {
        use clap::Parser;
        #[derive(Parser)]
        struct T {
            #[command(flatten)]
            l: Limits,
        }
        let mut v = vec!["t"];
        v.extend_from_slice(args);
        T::parse_from(v).l
    }

    #[test]
    fn one_noisy_ip_spends_only_its_own_budget() {
        let a = Admission::new(&limits(&[
            "--accepts-per-minute", "0", "--accept-burst", "3",
            "--accepts-per-minute-per-ip", "0", "--accept-burst-per-ip", "2",
        ]));
        let mut held = vec![];
        for _ in 0..2 {
            held.push(a.check(Via::Direct, "6.6.6.6").expect("within its burst"));
        }
        for _ in 0..50 {
            assert_eq!(a.check(Via::Direct, "6.6.6.6").err(), Some("source-rate"));
        }
        // The shared budget still has one token for someone else.
        assert!(a.check(Via::Direct, "7.7.7.7").is_ok(), "another IP gets in");
    }

    #[test]
    fn pending_cap_is_checked_before_the_shared_rate() {
        let a = Admission::new(&limits(&["--accepts-per-minute", "0", "--accept-burst", "2", "--max-pending-per-source", "1", "--accept-burst-per-ip", "100"]));
        let _held = a.check(Via::Direct, "6.6.6.6").unwrap();
        for _ in 0..20 {
            assert_eq!(a.check(Via::Direct, "6.6.6.6").err(), Some("pending"));
        }
        assert!(a.check(Via::Direct, "7.7.7.7").is_ok(), "refused attempts spent no shared tokens");
    }

    #[test]
    fn relay_and_direct_have_separate_pools_and_rates() {
        let a = Admission::new(&limits(&["--relay-accept-burst", "2", "--relay-accepts-per-minute", "0", "--max-pending-relay", "8"]));
        let _r1 = a.check(Via::Relay, "peer-a").unwrap();
        let _r2 = a.check(Via::Relay, "peer-b").unwrap();
        assert_eq!(a.check(Via::Relay, "peer-c").err(), Some("rate"), "relay flood hits the relay rate");
        assert!(a.check(Via::Direct, "7.7.7.7").is_ok(), "direct peers are unaffected");
        let b = Admission::new(&limits(&["--max-pending-relay", "1"]));
        let _held = b.check(Via::Relay, "peer-a").unwrap();
        assert_eq!(b.check(Via::Relay, "peer-b").err(), Some("pending"), "relay pool is full");
        for i in 0..4 {
            let _ = b.check(Via::Direct, &format!("10.0.0.{i}")).expect("direct pool is separate");
        }
    }

    #[test]
    fn one_noisy_relayed_peer_spends_only_its_own_budget() {
        // Same relay for everyone: the per-peer gate is the endpoint id the relay reports.
        let a = Admission::new(&limits(&[
            "--relay-accepts-per-minute", "0", "--relay-accept-burst", "3",
            "--accepts-per-minute-per-ip", "0", "--accept-burst-per-ip", "2", "--max-pending-per-source", "4",
        ]));
        let mut held = vec![];
        for _ in 0..2 {
            held.push(a.check(Via::Relay, "noisy").expect("within its burst"));
        }
        for _ in 0..50 {
            assert_eq!(a.check(Via::Relay, "noisy").err(), Some("source-rate"));
        }
        assert!(a.check(Via::Relay, "friend").is_ok(), "another relayed peer still gets in");

        // Pending cap per relayed peer, too.
        let b = Admission::new(&limits(&["--max-pending-per-source", "1", "--accept-burst-per-ip", "100"]));
        let _p = b.check(Via::Relay, "noisy").unwrap();
        assert_eq!(b.check(Via::Relay, "noisy").err(), Some("pending"));
        assert!(b.check(Via::Relay, "friend").is_ok());
    }

    #[test]
    fn keyed_buckets_stay_bounded() {
        let k = KeyedBuckets::per_minute(0, 1, 2);
        assert!(k.try_take("a") && k.try_take("b"));
        assert!(!k.try_take("c"), "map full of active sources: new source refused, not grown");
        let k = KeyedBuckets::per_minute(6000, 1, 2); // refills in 10 ms
        assert!(k.try_take("a") && k.try_take("b"));
        std::thread::sleep(Duration::from_millis(30));
        assert!(k.try_take("c"), "quiet sources are pruned to make room");
    }

    #[test]
    fn log_limiter_counts_suppressed() {
        let l = LogLimiter::new(Duration::from_millis(50));
        assert_eq!(l.allow("x"), Some(0));
        assert_eq!(l.allow("x"), None);
        assert_eq!(l.allow("x"), None);
        assert_eq!(l.allow("y"), Some(0), "reasons are separate");
        std::thread::sleep(Duration::from_millis(60));
        assert_eq!(l.allow("x"), Some(2));
    }
}
