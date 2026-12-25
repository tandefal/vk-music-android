//! The way to YouTube. Providers in Russia cut connections that name it, so when neither the plain connection nor the user's
//! VPN opens it, the app sends its own requests through ByeDPI: a local proxy that splits the name so that the provider's
//! filter misses it. Which split works depends on the provider, so the app tries the public list and keeps what worked.
//! Nothing else on the computer goes through it, and no system settings change.

use crate::model::{Error, Result};
use crate::{net, re, settings};
use futures_util::{StreamExt, stream};
use reqwest::{Client, ClientBuilder, Proxy};
use std::os::windows::io::{AsRawHandle, FromRawHandle, OwnedHandle};
use std::path::PathBuf;
use std::process::Stdio;
use std::sync::LazyLock;
use std::time::Duration;
use tokio::process::{Child, Command};
use tokio::sync::Mutex;
use windows::Win32::Foundation::HANDLE;
use windows::Win32::System::JobObjects::*;
use windows::Win32::System::Threading::CREATE_NO_WINDOW;

const PROGRAM: &[u8] = include_bytes!("../byedpi/ciadpi.exe");
const STRATEGIES: &str = include_str!("../byedpi/strategies.list");
const NEW_STRATEGIES: &str = "https://raw.githubusercontent.com/romanvht/ByeByeDPI/master/app/src/main/assets/proxytest_strategies.list";
/// Tried before the list: on 25.12.2026 they opened YouTube at a provider where 56 of its 60 strategies did not.
const FIRST: [&str; 3] = ["-d1 -r-5+se -a1", "-o1 -r-5+se -a1", "-d1 -s1+s -s3+s -s6+s -s9+s -s12+s -s15+s -s20+s -s30+s -a1"];
/// How many strategies are tried at once.
const TOGETHER: usize = 10;
/// Even a good strategy loses about one connection in eight, and a lost one is silent: it is given up soon and made anew.
const PATIENCE: Duration = Duration::from_millis(2500);

struct Way {
    http: Client,
    /// The address of the proxy and its process, which stops when it is dropped.
    proxy: Option<(String, Child)>,
}

pub struct Transport {
    folder: PathBuf,
    way: Mutex<Option<Way>>,
    builder: fn() -> ClientBuilder,
    /// What the proxy is told besides its strategy: only the checks, which have to get past a VPN, say something.
    more: Vec<String>,
}

impl Transport {
    pub fn new(folder: PathBuf) -> Self {
        #[cfg(any(test, feature = "checks"))]
        if let Ok(card) = std::env::var("MUSICHUB_CARD") {
            return Self::past_vpn(folder, card);
        }
        Self { folder, way: Mutex::default(), builder: net::builder, more: vec![] }
    }

    /// The client that reaches YouTube. The first call looks for the way, which can take half a minute.
    pub async fn client(&self) -> Result<Client> {
        let mut way = self.way.lock().await;
        if way.is_none() {
            *way = Some(self.find().await.ok_or_else(|| {
                Error::refusal("YouTube не открывается ни напрямую, ни в обход блокировки. Проверьте интернет или включите VPN")
            })?);
        }
        Ok(way.as_ref().expect("a way").http.clone())
    }

    /// The proxy the sign-in window has to use as well, or None when YouTube opens without one.
    pub async fn proxy(&self) -> Option<String> {
        self.client().await.ok()?;
        self.way.lock().await.as_ref()?.proxy.as_ref().map(|(address, _)| address.clone())
    }

    /// The connection has broken: the next request looks for the way again.
    pub async fn forget(&self) {
        *self.way.lock().await = None;
    }

    async fn find(&self) -> Option<Way> {
        let kept = self.folder.join("youtube-strategy.txt");
        let known = std::fs::read_to_string(&kept).ok().and_then(|line| strategies(&line).into_iter().next());
        // Together, as a blocked connection says nothing for seconds.
        let plain = async { Some(self.check((self.builder)().build().ok()?, None).await?) };
        let last = async { self.through(known.as_deref()?).await };
        tokio::pin!(plain, last);
        let first = tokio::select! {
            Some(way) = &mut plain => Some(way),
            Some(way) = &mut last => Some(way),
            else => None,
        };
        if first.is_some() {
            return first;
        }
        let list = self.folder.join("youtube-strategies.txt");
        let own = std::fs::read_to_string(&list).unwrap_or_else(|_| STRATEGIES.into());
        let first = FIRST.map(str::to_owned).into_iter();
        let found = match self.sweep(first.chain(strategies(&own)).collect()).await {
            Some(found) => Some(found),
            None => {
                let fresh = self.new_strategies().await.filter(|fresh| *fresh != own)?;
                let found = self.sweep(strategies(&fresh)).await;
                let _ = settings::replace(&list, fresh.as_bytes());
                found
            }
        };
        let (strategy, way) = found?;
        let _ = settings::replace(&kept, strategy.as_bytes());
        Some(way)
    }

    async fn sweep(&self, strategies: Vec<String>) -> Option<(String, Way)> {
        let tries = strategies.into_iter().map(|strategy| async move { self.through(&strategy).await.map(|way| (strategy, way)) });
        let mut tries = std::pin::pin!(stream::iter(tries).buffer_unordered(TOGETHER).filter_map(std::future::ready));
        tries.next().await
    }

    async fn new_strategies(&self) -> Option<String> {
        let response = net::builder().build().ok()?.get(NEW_STRATEGIES).send().await.ok().filter(|response| response.status() == 200)?;
        String::from_utf8(net::read(response, 128 * 1024).await.ok()?).ok()
    }

    async fn through(&self, strategy: &str) -> Option<Way> {
        let program = self.folder.join("ciadpi.exe");
        if std::fs::read(&program).ok().is_none_or(|body| body != PROGRAM) {
            std::fs::write(&program, PROGRAM).ok()?;
        }
        let port = std::net::TcpListener::bind("127.0.0.1:0").ok()?.local_addr().ok()?.port();
        let mut proxy = Command::new(program);
        proxy.args(["-i", "127.0.0.1", "-p", &port.to_string(), "-U"]).args(&self.more).args(strategy.split(' '));
        let proxy = proxy.stdin(Stdio::null()).stdout(Stdio::null()).stderr(Stdio::null()).creation_flags(CREATE_NO_WINDOW.0).kill_on_drop(true).spawn().ok()?;
        end_with_app(&proxy);
        for _ in 0..40 {
            if tokio::net::TcpStream::connect(("127.0.0.1", port)).await.is_ok() {
                break;
            }
            tokio::time::sleep(Duration::from_millis(25)).await;
        }
        let address = format!("socks5://127.0.0.1:{port}");
        let http = (self.builder)().connect_timeout(PATIENCE).proxy(Proxy::all(&address).ok()?).build().ok()?;
        self.check(http, Some((address, proxy))).await
    }

    /// The site and the audio are on different servers, and a filter may miss only one of them.
    async fn check(&self, http: Client, proxy: Option<(String, Child)>) -> Option<Way> {
        let opens = async |link: &str| {
            for _ in 0..2 {
                if http.get(link).timeout(PATIENCE).send().await.is_ok_and(|response| response.status() == 204) {
                    return Some(());
                }
            }
            None
        };
        let site = opens("https://www.youtube.com/generate_204");
        tokio::try_join!(async { site.await.ok_or(()) }, async { opens("https://redirector.googlevideo.com/generate_204").await.ok_or(()) }).ok()?;
        Some(Way { http, proxy })
    }
}

/// The lines of the public list that say only how to split; nothing in them can name a file, a host or a port.
fn strategies(list: &str) -> Vec<String> {
    let known = re!(concat!(
        r"^-(?:[sdoqfOr]-?\d{1,4}(?::\d{1,2}:\d{1,3})?(?:\+[shnemr]{1,5})?",
        r"|n\{sni\}|t\d{1,2}|a\d{1,2}|m[0-4]|A[a-z_,]{1,30}|Q[a-z,]{1,12}|Qmsize=\d{1,4}|M[hdr,]{1,8}|K[thui,]{1,8}|e[A-Za-z0-9]|[SYF])$"
    ));
    let read = |line: &str| {
        let mut parts: Vec<String> = Vec::new();
        for part in line.split_whitespace() {
            // A value may stand apart from its letter.
            match parts.last_mut() {
                Some(last) if last.len() == 2 && !part.starts_with('-') => last.push_str(part),
                _ => parts.push(part.to_owned()),
            }
        }
        let fits = !parts.is_empty() && parts.len() <= 96 && parts.iter().all(|part| known.is_match(part));
        // The false name for the filter to see.
        fits.then(|| parts.join(" ").replace("{sni}", "www.google.com"))
    };
    list.lines().filter_map(|line| read(line.trim())).take(150).collect()
}

/// Windows stops the proxy even when the app crashes: it belongs to a job that ends with the last handle to it.
fn end_with_app(proxy: &Child) {
    static JOB: LazyLock<Option<OwnedHandle>> = LazyLock::new(|| {
        let mut limits = JOBOBJECT_EXTENDED_LIMIT_INFORMATION::default();
        limits.BasicLimitInformation.LimitFlags = JOB_OBJECT_LIMIT_KILL_ON_JOB_CLOSE;
        // SAFETY: `limits` is the structure this class of information asks for and outlives the call.
        unsafe {
            let job = CreateJobObjectW(None, None).ok()?;
            let size = size_of_val(&limits) as u32;
            SetInformationJobObject(job, JobObjectExtendedLimitInformation, (&raw const limits).cast(), size).ok()?;
            Some(OwnedHandle::from_raw_handle(job.0))
        }
    });
    if let (Some(job), Some(process)) = (&*JOB, proxy.raw_handle()) {
        // SAFETY: both handles are open.
        let _ = unsafe { AssignProcessToJobObject(HANDLE(job.as_raw_handle()), HANDLE(process)) };
    }
}

#[cfg(any(test, feature = "checks"))]
impl Transport {
    /// Goes out through the network card with the address `card` and finds the servers by itself, past a VPN with its own names.
    fn past_vpn(folder: PathBuf, card: String) -> Self {
        use reqwest::dns::{Addrs, Name, Resolve, Resolving};
        struct Names;
        impl Resolve for Names {
            fn resolve(&self, name: Name) -> Resolving {
                Box::pin(async move {
                    let link = format!("https://dns.google/resolve?type=A&name={}", name.as_str());
                    let answer = net::builder().build()?.get(link).send().await?.bytes().await?;
                    let answer: serde_json::Value = serde_json::from_slice(&answer)?;
                    let found = crate::model::items(&answer["Answer"]).iter().filter_map(|record| record["data"].as_str()?.parse().ok());
                    let found: Vec<_> = found.map(|address: std::net::IpAddr| std::net::SocketAddr::new(address, 0)).collect();
                    Ok(Box::new(found.into_iter()) as Addrs)
                })
            }
        }
        Self { builder: || net::builder().dns_resolver(std::sync::Arc::new(Names)), more: vec!["-I".into(), card], folder, way: Mutex::default() }
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn takes_only_harmless_strategies() {
        assert_eq!(strategies("-o1 -r-5+se -a1"), ["-o1 -r-5+se -a1"]);
        assert_eq!(strategies("-n {sni} -Qr -s 1:3:2+sm -S"), ["-nwww.google.com -Qr -s1:3:2+sm -S"]);
        for bad in ["-H file.txt", "-l C:\\secret", "-p 80", "-i 0.0.0.0", "-s1 & calc", "-E", "-y dump", "", "# note", "-I 1.2.3.4"] {
            assert!(strategies(bad).is_empty(), "{bad}");
        }
        assert!(strategies(STRATEGIES).len() > 50, "the list in the app is readable");
    }
}
