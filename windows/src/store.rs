//! Saves cameras to `%APPDATA%\RTSP\cameras.json`, with passwords sealed by the
//! platform cipher. Writes go to a temp file first so a crash can't truncate the list.

use std::path::{Path, PathBuf};

use serde::{Deserialize, Serialize};

use crate::crypto::{CipherError, CredentialCipher};
use crate::model::{Camera, Transport};

#[derive(Debug, thiserror::Error)]
pub enum StoreError {
    #[error("could not read or write the camera list: {0}")]
    Io(#[from] std::io::Error),
    #[error("the camera list is damaged: {0}")]
    Json(#[from] serde_json::Error),
    #[error(transparent)]
    Cipher(#[from] CipherError),
}

#[derive(Serialize, Deserialize)]
struct StoredFile {
    version: u32,
    cameras: Vec<StoredCamera>,
}

#[derive(Serialize, Deserialize)]
struct StoredCamera {
    id: u64,
    name: String,
    url: String,
    #[serde(default)]
    sub_url: Option<String>,
    #[serde(default)]
    username: String,
    /// Base64 of the sealed password, empty when there is none.
    #[serde(default)]
    password_sealed: String,
    #[serde(default)]
    transport: Transport,
    latency_ms: u32,
    auto_reconnect: bool,
    start_muted: bool,
    #[serde(default)]
    favourite: bool,
    #[serde(default)]
    sort_order: u32,
    #[serde(default)]
    remote_url: Option<String>,
    #[serde(default)]
    remote_sub_url: Option<String>,
    #[serde(default)]
    use_remote: bool,
}

pub struct CameraStore {
    path: PathBuf,
    cipher: Box<dyn CredentialCipher>,
}

impl CameraStore {
    pub fn new(path: impl Into<PathBuf>, cipher: Box<dyn CredentialCipher>) -> Self {
        Self {
            path: path.into(),
            cipher,
        }
    }

    /// `%APPDATA%\RTSP\cameras.json` on Windows.
    pub fn default_path() -> PathBuf {
        directories::ProjectDirs::from("uk.co", "aaronburt", "RTSP")
            .map(|d| d.config_dir().join("cameras.json"))
            .unwrap_or_else(|| PathBuf::from("cameras.json"))
    }

    pub fn path(&self) -> &Path {
        &self.path
    }

    pub fn load(&self) -> Result<Vec<Camera>, StoreError> {
        let bytes = match std::fs::read(&self.path) {
            Ok(b) => b,
            Err(e) if e.kind() == std::io::ErrorKind::NotFound => return Ok(Vec::new()),
            Err(e) => return Err(e.into()),
        };
        let file: StoredFile = serde_json::from_slice(&bytes)?;
        file.cameras
            .into_iter()
            .map(|s| {
                let password = if s.password_sealed.is_empty() {
                    String::new()
                } else {
                    self.cipher.open_str(&s.password_sealed)?
                };
                Ok(Camera {
                    id: s.id,
                    name: s.name,
                    url: s.url,
                    sub_url: s.sub_url,
                    username: s.username,
                    password,
                    transport: s.transport,
                    latency_ms: s.latency_ms,
                    auto_reconnect: s.auto_reconnect,
                    start_muted: s.start_muted,
                    favourite: s.favourite,
                    sort_order: s.sort_order,
                    remote_url: s.remote_url,
                    remote_sub_url: s.remote_sub_url,
                    use_remote: s.use_remote,
                })
            })
            .collect()
    }

    pub fn save(&self, cameras: &[Camera]) -> Result<(), StoreError> {
        let stored = cameras
            .iter()
            .map(|c| {
                Ok(StoredCamera {
                    id: c.id,
                    name: c.name.clone(),
                    url: c.url.clone(),
                    sub_url: c.sub_url.clone(),
                    username: c.username.clone(),
                    password_sealed: if c.password.is_empty() {
                        String::new()
                    } else {
                        self.cipher.seal_str(&c.password)?
                    },
                    transport: c.transport,
                    latency_ms: c.latency_ms,
                    auto_reconnect: c.auto_reconnect,
                    start_muted: c.start_muted,
                    favourite: c.favourite,
                    sort_order: c.sort_order,
                    remote_url: c.remote_url.clone(),
                    remote_sub_url: c.remote_sub_url.clone(),
                    use_remote: c.use_remote,
                })
            })
            .collect::<Result<Vec<_>, StoreError>>()?;
        let json = serde_json::to_vec_pretty(&StoredFile {
            version: 1,
            cameras: stored,
        })?;
        if let Some(dir) = self.path.parent() {
            std::fs::create_dir_all(dir)?;
        }
        let tmp = self.path.with_extension("json.tmp");
        std::fs::write(&tmp, json)?;
        std::fs::rename(&tmp, &self.path)?;
        Ok(())
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::crypto::Passthrough;

    /// Reverses bytes so a test can tell sealed from plain.
    struct Reverse;
    impl CredentialCipher for Reverse {
        fn encrypt(&self, p: &[u8]) -> Result<Vec<u8>, CipherError> {
            Ok(p.iter().rev().copied().collect())
        }
        fn decrypt(&self, s: &[u8]) -> Result<Vec<u8>, CipherError> {
            self.encrypt(s)
        }
    }

    fn sample() -> Camera {
        Camera {
            id: 7,
            name: "Front Door".into(),
            url: "rtsp://192.168.1.21/stream1".into(),
            sub_url: Some("rtsp://192.168.1.21/stream2".into()),
            username: "admin".into(),
            password: "secret-pass".into(),
            transport: Transport::Tcp,
            latency_ms: 300,
            auto_reconnect: true,
            start_muted: false,
            favourite: true,
            sort_order: 3,
            remote_url: Some("rtsp://example.net:8554/door".into()),
            remote_sub_url: None,
            use_remote: true,
        }
    }

    #[test]
    fn missing_file_is_empty_list() {
        let dir = tempfile::tempdir().unwrap();
        let store = CameraStore::new(dir.path().join("none.json"), Box::new(Passthrough));
        assert!(store.load().unwrap().is_empty());
    }

    #[test]
    fn round_trips_and_never_writes_plain_password() {
        let dir = tempfile::tempdir().unwrap();
        let path = dir.path().join("sub").join("cameras.json");
        let store = CameraStore::new(&path, Box::new(Reverse));
        store.save(&[sample()]).unwrap();
        let raw = std::fs::read_to_string(&path).unwrap();
        assert!(!raw.contains("secret-pass"));
        assert_eq!(store.load().unwrap(), vec![sample()]);
    }
}
