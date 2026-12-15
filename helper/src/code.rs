//! Join codes and the admission handshake.
//!
//! A join code is `<endpoint id>.<access token>`: the server's iroh public key (32 bytes) and a random
//! access token (15 bytes), each in lowercase base32 (52 and 24 characters). Each part is a valid
//! DNS label (at most 63 characters), so Minecraft's address field accepts the whole code.
//!
//! The endpoint id lets the client find and authenticate the server (QUIC/TLS checks the key). The
//! token lets the server admit only people who were given the code: the first stream on every
//! connection must carry it, and the server forwards nothing until it does. Rotating the token
//! (deleting the token file) gives a new code and locks out every old one.

use anyhow::{Context, Result, bail};
use iroh::EndpointId;

pub const TOKEN_LEN: usize = 15;
/// What the client sends on its first stream: magic, version, token.
const MAGIC: &[u8; 4] = b"P2PJ";
const VERSION: u8 = 1;
pub const HELLO_LEN: usize = MAGIC.len() + 1 + TOKEN_LEN;
/// The server's one-byte answer when the token is right.
pub const ACCEPTED: u8 = 0x01;

#[derive(Clone, Debug, PartialEq, Eq)]
pub struct JoinCode {
    pub id: EndpointId,
    pub token: [u8; TOKEN_LEN],
}

fn b32(bytes: &[u8]) -> String {
    data_encoding::BASE32_NOPAD.encode(bytes).to_ascii_lowercase()
}

fn unb32(s: &str) -> Result<Vec<u8>> {
    data_encoding::BASE32_NOPAD.decode(s.to_ascii_uppercase().as_bytes()).context("not base32")
}

impl JoinCode {
    pub fn encode(&self) -> String {
        format!("{}.{}", b32(self.id.as_bytes()), b32(&self.token))
    }

    /// Parse `<id>.<token>`, optionally followed by `.p2p`. Whitespace is ignored.
    pub fn parse(code: &str) -> Result<Self> {
        let clean: String = code.chars().filter(|c| !c.is_whitespace()).collect::<String>().to_ascii_lowercase();
        let clean = clean.strip_suffix(".p2p").unwrap_or(&clean);
        let Some((id, token)) = clean.split_once('.') else {
            bail!("a join code has two parts separated by a dot");
        };
        if id.len() != 52 || token.len() != 24 {
            bail!("a join code is 52 characters, a dot, then 24 characters");
        }
        let id: [u8; 32] = unb32(id)?.try_into().map_err(|_| anyhow::anyhow!("bad id length"))?;
        let token: [u8; TOKEN_LEN] = unb32(token)?.try_into().map_err(|_| anyhow::anyhow!("bad token length"))?;
        Ok(Self { id: EndpointId::from_bytes(&id).context("the code's key is not valid")?, token })
    }
}

/// Client side: send the hello on a fresh stream and wait for the server to accept.
pub async fn send_hello(
    send: &mut iroh::endpoint::SendStream,
    recv: &mut iroh::endpoint::RecvStream,
    token: &[u8; TOKEN_LEN],
) -> Result<()> {
    let mut hello = Vec::with_capacity(HELLO_LEN);
    hello.extend_from_slice(MAGIC);
    hello.push(VERSION);
    hello.extend_from_slice(token);
    send.write_all(&hello).await?;
    send.finish()?;
    let mut answer = [0u8; 1];
    recv.read_exact(&mut answer).await.context("the server refused the join code")?;
    if answer[0] != ACCEPTED {
        bail!("the server refused the join code");
    }
    Ok(())
}

/// Server side: read the hello from the first stream and check the token in constant time.
pub async fn check_hello(recv: &mut iroh::endpoint::RecvStream, expected: &[u8; TOKEN_LEN]) -> Result<()> {
    let mut hello = [0u8; HELLO_LEN];
    recv.read_exact(&mut hello).await.context("no hello")?;
    if &hello[..4] != MAGIC || hello[4] != VERSION {
        bail!("not a p2pjoin hello");
    }
    if !constant_time_eq(&hello[5..], expected) {
        bail!("wrong access token");
    }
    Ok(())
}

pub fn constant_time_eq(a: &[u8], b: &[u8]) -> bool {
    if a.len() != b.len() {
        return false;
    }
    a.iter().zip(b).fold(0u8, |acc, (x, y)| acc | (x ^ y)) == 0
}

#[cfg(test)]
mod tests {
    use super::*;

    fn sample() -> JoinCode {
        JoinCode { id: iroh::SecretKey::generate().public(), token: [9u8; TOKEN_LEN] }
    }

    #[test]
    fn round_trip_and_label_lengths() {
        let c = sample();
        let s = c.encode();
        assert_eq!(s.len(), 52 + 1 + 24);
        assert!(s.split('.').all(|label| label.len() <= 63));
        assert_eq!(JoinCode::parse(&s).unwrap(), c);
        assert_eq!(JoinCode::parse(&format!("  {}.P2P ", s.to_uppercase())).unwrap(), c);
    }

    #[test]
    fn rejects_bad_codes() {
        let s = sample().encode();
        assert!(JoinCode::parse(&s[..52]).is_err(), "id without token");
        assert!(JoinCode::parse(&s.replace('.', "")).is_err());
        assert!(JoinCode::parse(&format!("{}a", s)).is_err());
        assert!(JoinCode::parse(&s.replacen(|c: char| c.is_ascii_lowercase(), "1", 1)).is_err(), "1 is not base32");
    }

    #[test]
    fn constant_time_eq_works() {
        assert!(constant_time_eq(b"abc", b"abc"));
        assert!(!constant_time_eq(b"abc", b"abd"));
        assert!(!constant_time_eq(b"abc", b"ab"));
    }
}
