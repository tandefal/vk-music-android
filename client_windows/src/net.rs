use crate::model::{Error, Result};
use reqwest::header::{ACCEPT_ENCODING, LOCATION, RANGE, USER_AGENT};
use reqwest::{Client, ClientBuilder, RequestBuilder, Response, Url, redirect::Policy};
use std::time::Duration;

/// Redirects are followed by hand in [get], where each address is checked.
pub fn builder() -> ClientBuilder {
    Client::builder().redirect(Policy::none()).connect_timeout(Duration::from_secs(6)).read_timeout(Duration::from_secs(12))
}

/// An https link to one of `hosts` or their subdomains, without a login, a fragment or a port of its own.
pub fn allowed(link: &str, hosts: &[&str]) -> Option<Url> {
    let url = Url::parse(link).ok()?;
    let host = url.host_str()?;
    let known = hosts.iter().any(|known| host.strip_suffix(known).is_some_and(|rest| rest.is_empty() || rest.ends_with('.')));
    let plain = url.scheme() == "https" && url.username().is_empty() && url.password().is_none();
    (known && plain && url.fragment().is_none() && url.port().is_none()).then_some(url)
}

pub async fn read(mut response: Response, limit: usize) -> Result<Vec<u8>> {
    let mut body = Vec::new();
    while let Some(chunk) = response.chunk().await? {
        if body.len() + chunk.len() > limit {
            return Err(Error::fault("Ответ сервера слишком большой"));
        }
        body.extend_from_slice(&chunk);
    }
    Ok(body)
}

/// Sends a request made by `ask`. A connection that did not open is tried twice more: nothing has reached the server yet.
pub async fn send(ask: impl Fn() -> RequestBuilder) -> reqwest::Result<Response> {
    for _ in 0..2 {
        match ask().send().await {
            Err(error) if error.is_connect() => {}
            answer => return answer,
        }
    }
    ask().send().await
}

/// A file from `hosts`; a redirect may lead only to them as well.
pub async fn get(http: &Client, url: &Url, hosts: &[&str], agent: &str, range: Option<(u64, u64)>) -> Result<Response> {
    let mut url = url.clone();
    for _ in 0..5 {
        let response = send(|| {
            let request = http.get(url.clone()).header(USER_AGENT, agent).header(ACCEPT_ENCODING, "identity");
            match range {
                Some((from, to)) => request.header(RANGE, format!("bytes={from}-{to}")),
                None => request,
            }
        })
        .await?;
        if !response.status().is_redirection() {
            return Ok(response);
        }
        url = (response.headers().get(LOCATION).and_then(|value| value.to_str().ok()))
            .and_then(|target| url.join(target).ok())
            .and_then(|target| allowed(target.as_str(), hosts))
            .ok_or_else(|| Error::fault("Сервер отправил по неизвестному адресу"))?;
    }
    Err(Error::fault("Слишком много перенаправлений"))
}

#[cfg(test)]
mod tests {
    use super::allowed;

    #[test]
    fn links_only_to_known_hosts() {
        let hosts = ["vkuser.net", "okcdn.ru"];
        assert!(allowed("https://cs1.vkuser.net/a.mp4?x=1", &hosts).is_some());
        assert!(allowed("https://okcdn.ru:443/a", &hosts).is_some());
        for bad in [
            "http://vkuser.net/a",
            "https://evilvkuser.net/a",
            "https://vkuser.net.evil.com/a",
            "https://user@vkuser.net/a",
            "https://vkuser.net:8443/a",
            "https://vkuser.net/a#b",
            "file:///c:/windows",
        ] {
            assert!(allowed(bad, &hosts).is_none(), "{bad}");
        }
    }
}
