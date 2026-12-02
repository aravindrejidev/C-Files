//! BLAKE3 helpers.

use std::fs::File;
use std::io::{self, Read};
use std::path::Path;

pub use blake3::Hasher;

/// Lower-case hex of a digest.
pub fn hex(h: &blake3::Hash) -> String {
    h.to_hex().to_string()
}

/// Hash a whole file on disk (used by the UI "Checksum" action).
pub fn hash_file(path: &Path) -> io::Result<String> {
    let mut f = File::open(path)?;
    let mut hasher = Hasher::new();
    let mut buf = vec![0u8; 1024 * 1024];
    loop {
        match f.read(&mut buf) {
            Ok(0) => break,
            Ok(n) => {
                hasher.update(&buf[..n]);
            }
            Err(e) if e.kind() == io::ErrorKind::Interrupted => continue,
            Err(e) => return Err(e),
        }
    }
    Ok(hex(&hasher.finalize()))
}
