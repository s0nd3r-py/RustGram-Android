//! Atomic binary config file persistence matching `TMessagesProj/jni/tgnet/Config.cpp`.
//!
//! File layout is a 4-byte little-endian `u32` payload size followed by `size` raw bytes,
//! protected by a `.bak` swap and `fsync`.

use std::fs::{self, File, OpenOptions};
use std::io::{Read, Seek, SeekFrom, Write};
use std::path::PathBuf;

#[cfg(unix)]
use std::os::unix::fs::PermissionsExt;

use super::buffers::{BuffersStorage, PooledBuffer};

pub struct Config {
    config_path: PathBuf,
    backup_path: PathBuf,
}

impl Config {
    pub fn new(base_dir: &str, file_name: &str) -> Self {
        let mut config_str = base_dir.to_string();
        config_str.push_str(file_name);
        let config_path = PathBuf::from(&config_str);
        let backup_path = PathBuf::from(format!("{config_str}.bak"));

        if backup_path.exists() {
            let _ = fs::remove_file(&config_path);
            let _ = fs::rename(&backup_path, &config_path);
        }

        Self {
            config_path,
            backup_path,
        }
    }

    pub fn config_path(&self) -> &PathBuf {
        &self.config_path
    }

    pub fn read_config(&self) -> Option<PooledBuffer> {
        let mut file = File::open(&self.config_path).ok()?;
        let file_size = file.seek(SeekFrom::End(0)).ok()?;
        if file.seek(SeekFrom::Start(0)).is_err() {
            file = File::open(&self.config_path).ok()?;
        }

        let mut size_bytes = [0u8; 4];
        if file.read_exact(&mut size_bytes).is_err() {
            return None;
        }
        let size = u32::from_le_bytes(size_bytes) as u64;
        if size == 0 || (size as i64) >= (file_size as i64) {
            return None;
        }
        let size_usize = size as usize;
        let mut buffer = BuffersStorage::global().get_free_buffer(size_usize);
        if file.read_exact(buffer.as_remaining_slice_mut()).is_err() {
            return None;
        }
        Some(buffer)
    }

    pub fn write_config(&self, buffer: &NativeByteBufferOrSlice<'_>) -> bool {
        let has_config = self.config_path.exists();
        let has_backup = self.backup_path.exists();
        let mut created_backup = false;

        if has_config {
            if !has_backup {
                if fs::rename(&self.config_path, &self.backup_path).is_err() {
                    return false;
                }
                created_backup = true;
            } else {
                let _ = fs::remove_file(&self.config_path);
            }
        }

        if let Some(parent) = self.config_path.parent() {
            if !parent.as_os_str().is_empty() {
                let _ = fs::create_dir_all(parent);
            }
        }

        let mut file = match OpenOptions::new()
            .create(true)
            .write(true)
            .truncate(true)
            .open(&self.config_path)
        {
            Ok(f) => f,
            Err(_) => return false,
        };

        #[cfg(unix)]
        {
            let _ = fs::set_permissions(&self.config_path, fs::Permissions::from_mode(0o660));
        }

        let payload = buffer.as_slice();
        let size = payload.len() as u32;
        let mut ok = true;
        if file.write_all(&size.to_le_bytes()).is_err() || file.write_all(payload).is_err() {
            ok = false;
        }
        if file.flush().is_err() {
            ok = false;
        }
        if file.sync_all().is_err() {
            ok = false;
        }
        drop(file);

        if !ok {
            let _ = fs::remove_file(&self.config_path);
            return false;
        }
        if created_backup {
            let _ = fs::remove_file(&self.backup_path);
        }
        true
    }
}

pub enum NativeByteBufferOrSlice<'a> {
    Slice(&'a [u8]),
}

impl<'a> NativeByteBufferOrSlice<'a> {
    pub fn as_slice(&self) -> &[u8] {
        match self {
            Self::Slice(s) => s,
        }
    }
}

impl Config {
    pub fn write_buffer(&self, buffer: &super::buffers::NativeByteBuffer) -> bool {
        self.write_config(&NativeByteBufferOrSlice::Slice(buffer.as_written_slice()))
    }
}
