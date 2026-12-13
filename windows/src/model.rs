//! Cameras and the rules shared with the Android app.

use serde::{Deserialize, Serialize};
use url::Url;

#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize, Deserialize, Default)]
pub enum Transport {
    Auto,
    #[default]
    Tcp,
    Udp,
}

impl Transport {
    pub const ALL: [Transport; 3] = [Transport::Auto, Transport::Tcp, Transport::Udp];

    pub fn label(self) -> &'static str {
        match self {
            Transport::Auto => "Auto",
            Transport::Tcp => "TCP",
            Transport::Udp => "UDP",
        }
    }
}

/// A camera as the app uses it, with its password in the clear in memory only.
#[derive(Debug, Clone, PartialEq)]
pub struct Camera {
    pub id: u64,
    pub name: String,
    pub url: String,
    pub sub_url: Option<String>,
    pub username: String,
    pub password: String,
    pub transport: Transport,
    pub latency_ms: u32,
    pub auto_reconnect: bool,
    pub start_muted: bool,
    pub favourite: bool,
    pub sort_order: u32,
    /// Away-from-home address, used when `use_remote` is on.
    pub remote_url: Option<String>,
    pub remote_sub_url: Option<String>,
    pub use_remote: bool,
}

impl Camera {
    pub const DEFAULT_LATENCY_MS: u32 = 200;

    /// Host shown under the camera name, without credentials or path.
    pub fn host(&self) -> String {
        Url::parse(&self.url)
            .ok()
            .and_then(|u| u.host_str().map(str::to_owned))
            .unwrap_or_default()
    }

    pub fn is_remote(&self) -> bool {
        self.use_remote && self.remote_url.as_deref().is_some_and(|u| !u.trim().is_empty())
    }

    /// Main stream address for the current network: Remote when chosen, else Home.
    pub fn active_url(&self) -> &str {
        if self.is_remote() {
            self.remote_url.as_deref().unwrap_or(&self.url)
        } else {
            &self.url
        }
    }

    pub fn active_sub_url(&self) -> Option<&str> {
        if self.is_remote() {
            self.remote_sub_url.as_deref()
        } else {
            self.sub_url.as_deref()
        }
    }

    /// The URL to play, with the stored credentials put back in.
    #[allow(dead_code)] // used by the player in the next step
    pub fn playback_url(&self, sub: bool) -> String {
        let base = if sub {
            self.active_sub_url().unwrap_or(self.active_url())
        } else {
            self.active_url()
        };
        with_credentials(base, &self.username, &self.password)
    }
}

/// Splits `rtsp://user:pass@host/path` into the bare URL and its credentials,
/// the same way the Android form moves them into their own fields.
pub fn split_credentials(input: &str) -> (String, Option<String>, Option<String>) {
    let trimmed = input.trim();
    let Ok(mut url) = Url::parse(trimmed) else {
        return (trimmed.to_owned(), None, None);
    };
    let user = (!url.username().is_empty()).then(|| decode(url.username()));
    let pass = url.password().map(decode);
    if user.is_none() && pass.is_none() {
        return (trimmed.to_owned(), None, None);
    }
    let _ = url.set_username("");
    let _ = url.set_password(None);
    (url.to_string(), user, pass)
}

#[allow(dead_code)]
pub fn with_credentials(base: &str, user: &str, pass: &str) -> String {
    if user.is_empty() && pass.is_empty() {
        return base.to_owned();
    }
    match Url::parse(base) {
        Ok(mut url) => {
            let _ = url.set_username(user);
            let _ = url.set_password((!pass.is_empty()).then_some(pass));
            url.to_string()
        }
        Err(_) => base.to_owned(),
    }
}

fn decode(s: &str) -> String {
    percent_decode(s)
}

fn percent_decode(s: &str) -> String {
    let bytes = s.as_bytes();
    let mut out = Vec::with_capacity(bytes.len());
    let mut i = 0;
    while i < bytes.len() {
        if bytes[i] == b'%'
            && i + 2 < bytes.len()
            && let (Some(hi), Some(lo)) = (hex(bytes[i + 1]), hex(bytes[i + 2]))
        {
            out.push(hi << 4 | lo);
            i += 3;
            continue;
        }
        out.push(bytes[i]);
        i += 1;
    }
    String::from_utf8_lossy(&out).into_owned()
}

fn hex(b: u8) -> Option<u8> {
    (b as char).to_digit(16).map(|d| d as u8)
}

pub fn is_rtsp_url(s: &str) -> bool {
    Url::parse(s.trim())
        .map(|u| matches!(u.scheme(), "rtsp" | "rtsps") && u.host_str().is_some())
        .unwrap_or(false)
}

#[derive(Debug, Clone, Copy, PartialEq, Eq, Default)]
pub enum Filter {
    #[default]
    All,
    Offline,
    Favourites,
}

/// Cameras shown on the list for a filter and search query, in list order.
pub fn visible<'a>(
    cameras: &'a [Camera],
    filter: Filter,
    query: &str,
    is_offline: impl Fn(u64) -> bool,
) -> Vec<&'a Camera> {
    let q = query.trim().to_lowercase();
    let mut out: Vec<&Camera> = cameras
        .iter()
        .filter(|c| match filter {
            Filter::All => true,
            Filter::Offline => is_offline(c.id),
            Filter::Favourites => c.favourite,
        })
        .filter(|c| q.is_empty() || c.name.to_lowercase().contains(&q))
        .collect();
    out.sort_by_key(|c| (c.sort_order, c.id));
    out
}

#[cfg(test)]
mod tests {
    use super::*;

    fn cam(id: u64, name: &str, fav: bool, order: u32) -> Camera {
        Camera {
            id,
            name: name.into(),
            url: format!("rtsp://10.0.0.{id}/s"),
            sub_url: None,
            username: String::new(),
            password: String::new(),
            transport: Transport::Auto,
            latency_ms: 200,
            auto_reconnect: true,
            start_muted: true,
            favourite: fav,
            sort_order: order,
            remote_url: None,
            remote_sub_url: None,
            use_remote: false,
        }
    }

    #[test]
    fn splits_credentials_out_of_url() {
        let (url, u, p) = split_credentials("rtsp://admin:p%40ss%C3%A9@192.168.1.20:554/stream1");
        assert_eq!(url, "rtsp://192.168.1.20:554/stream1");
        assert_eq!(u.as_deref(), Some("admin"));
        assert_eq!(p.as_deref(), Some("p@ssé"));
    }

    #[test]
    fn leaves_plain_url_alone() {
        let (url, u, p) = split_credentials(" rtsp://cam.local/live ");
        assert_eq!(url, "rtsp://cam.local/live");
        assert!(u.is_none() && p.is_none());
    }

    #[test]
    fn puts_credentials_back_for_playback() {
        let mut c = cam(1, "Door", false, 0);
        c.username = "admin".into();
        c.password = "p@ss".into();
        assert_eq!(c.playback_url(false), "rtsp://admin:p%40ss@10.0.0.1/s");
    }

    #[test]
    fn sub_falls_back_to_main() {
        let c = cam(2, "Door", false, 0);
        assert_eq!(c.playback_url(true), c.playback_url(false));
    }

    #[test]
    fn remote_url_is_used_only_when_chosen_and_set() {
        let mut c = cam(3, "Door", false, 0);
        c.remote_url = Some("rtsp://home.example.net:8554/s".into());
        assert_eq!(c.active_url(), "rtsp://10.0.0.3/s");
        c.use_remote = true;
        assert_eq!(c.active_url(), "rtsp://home.example.net:8554/s");
        assert_eq!(c.playback_url(true), "rtsp://home.example.net:8554/s");
        c.remote_url = Some("  ".into());
        assert_eq!(c.active_url(), "rtsp://10.0.0.3/s");
    }

    #[test]
    fn validates_rtsp_urls() {
        assert!(is_rtsp_url("rtsp://10.0.0.1/s"));
        assert!(!is_rtsp_url("http://10.0.0.1/s"));
        assert!(!is_rtsp_url("rtsp://"));
    }

    #[test]
    fn filters_and_searches_in_list_order() {
        let cams = vec![
            cam(1, "Garage", false, 2),
            cam(2, "Front Door", true, 0),
            cam(3, "Driveway", false, 1),
        ];
        let names = |v: Vec<&Camera>| v.iter().map(|c| c.name.clone()).collect::<Vec<_>>();
        assert_eq!(
            names(visible(&cams, Filter::All, "", |_| false)),
            ["Front Door", "Driveway", "Garage"]
        );
        assert_eq!(names(visible(&cams, Filter::Favourites, "", |_| false)), ["Front Door"]);
        assert_eq!(names(visible(&cams, Filter::Offline, "", |id| id == 1)), ["Garage"]);
        assert_eq!(names(visible(&cams, Filter::All, "dr", |_| false)), ["Driveway"]);
    }
}
