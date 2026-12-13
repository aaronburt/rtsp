//! Encrypts camera passwords at rest.
//!
//! On Windows this uses DPAPI (`CryptProtectData`) scoped to the current user,
//! the desktop equivalent of the Android Keystore key the phone app uses.

use base64::Engine;
use base64::engine::general_purpose::STANDARD;

#[derive(Debug, thiserror::Error)]
pub enum CipherError {
    #[cfg_attr(not(windows), allow(dead_code))]
    #[error("could not encrypt the password: {0}")]
    Encrypt(String),
    #[error("could not decrypt the password: {0}")]
    Decrypt(String),
    #[error("stored password is not valid base64")]
    Encoding(#[from] base64::DecodeError),
}

pub trait CredentialCipher: Send + Sync {
    fn encrypt(&self, plain: &[u8]) -> Result<Vec<u8>, CipherError>;
    fn decrypt(&self, sealed: &[u8]) -> Result<Vec<u8>, CipherError>;

    fn seal_str(&self, plain: &str) -> Result<String, CipherError> {
        Ok(STANDARD.encode(self.encrypt(plain.as_bytes())?))
    }

    fn open_str(&self, sealed: &str) -> Result<String, CipherError> {
        let bytes = self.decrypt(&STANDARD.decode(sealed)?)?;
        String::from_utf8(bytes).map_err(|e| CipherError::Decrypt(e.to_string()))
    }
}

/// The cipher for this platform.
pub fn platform_cipher() -> Box<dyn CredentialCipher> {
    #[cfg(windows)]
    {
        Box::new(dpapi::Dpapi)
    }
    #[cfg(not(windows))]
    {
        // Development builds on other systems only. Release builds target Windows.
        Box::new(Passthrough)
    }
}

/// Stores bytes unchanged. Used in tests and non-Windows development builds.
#[cfg_attr(windows, allow(dead_code))]
pub struct Passthrough;

impl CredentialCipher for Passthrough {
    fn encrypt(&self, plain: &[u8]) -> Result<Vec<u8>, CipherError> {
        Ok(plain.to_vec())
    }
    fn decrypt(&self, sealed: &[u8]) -> Result<Vec<u8>, CipherError> {
        Ok(sealed.to_vec())
    }
}

#[cfg(windows)]
mod dpapi {
    use super::{CipherError, CredentialCipher};
    use windows::Win32::Foundation::{HLOCAL, LocalFree};
    use windows::Win32::Security::Cryptography::{
        CRYPT_INTEGER_BLOB, CRYPTPROTECT_UI_FORBIDDEN, CryptProtectData, CryptUnprotectData,
    };
    use windows::core::PCWSTR;

    const ENTROPY: &[u8] = b"uk.co.aaronburt.rtsp.windows/credentials";

    pub struct Dpapi;

    fn blob(bytes: &[u8]) -> CRYPT_INTEGER_BLOB {
        CRYPT_INTEGER_BLOB {
            cbData: bytes.len() as u32,
            pbData: bytes.as_ptr() as *mut u8,
        }
    }

    /// Copies DPAPI's output and frees it with LocalFree.
    unsafe fn take(out: CRYPT_INTEGER_BLOB) -> Vec<u8> {
        let v = unsafe { std::slice::from_raw_parts(out.pbData, out.cbData as usize) }.to_vec();
        unsafe { LocalFree(Some(HLOCAL(out.pbData as _))) };
        v
    }

    impl CredentialCipher for Dpapi {
        fn encrypt(&self, plain: &[u8]) -> Result<Vec<u8>, CipherError> {
            let input = blob(plain);
            let entropy = blob(ENTROPY);
            let mut out = CRYPT_INTEGER_BLOB::default();
            unsafe {
                CryptProtectData(
                    &input,
                    PCWSTR::null(),
                    Some(&entropy),
                    None,
                    None,
                    CRYPTPROTECT_UI_FORBIDDEN,
                    &mut out,
                )
                .map_err(|e| CipherError::Encrypt(e.to_string()))?;
                Ok(take(out))
            }
        }

        fn decrypt(&self, sealed: &[u8]) -> Result<Vec<u8>, CipherError> {
            let input = blob(sealed);
            let entropy = blob(ENTROPY);
            let mut out = CRYPT_INTEGER_BLOB::default();
            unsafe {
                CryptUnprotectData(
                    &input,
                    None,
                    Some(&entropy),
                    None,
                    None,
                    CRYPTPROTECT_UI_FORBIDDEN,
                    &mut out,
                )
                .map_err(|e| CipherError::Decrypt(e.to_string()))?;
                Ok(take(out))
            }
        }
    }

    #[cfg(test)]
    mod tests {
        use super::*;

        #[test]
        fn round_trips_through_dpapi() {
            let c = Dpapi;
            let sealed = c.seal_str("hunter2").unwrap();
            assert!(!sealed.contains("hunter2"));
            assert_eq!(c.open_str(&sealed).unwrap(), "hunter2");
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn passthrough_round_trips() {
        let sealed = Passthrough.seal_str("p@ss").unwrap();
        assert_eq!(Passthrough.open_str(&sealed).unwrap(), "p@ss");
    }

    #[test]
    fn rejects_bad_base64() {
        assert!(matches!(Passthrough.open_str("***"), Err(CipherError::Encoding(_))));
    }
}
