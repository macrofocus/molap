// Copyright (c) 2026 Macrofocus GmbH
// Author: Luc Girardin <luc.girardin@macrofocus.com>
// SPDX-License-Identifier: Apache-2.0

use std::ffi::{CStr, CString, c_char};
use std::fmt;

/// An error of MOLAP (its message, as `molap_last_error` gives it), or of the arguments before they reach it.
#[derive(Debug, Clone, PartialEq, Eq)]
#[non_exhaustive]
pub enum Error {
    /// MOLAP refused the operation: an unknown column, an expression that does not parse, a file that cannot be read…
    Molap(String),
    /// A string passed to MOLAP contains a NUL byte.
    Nul(String),
    /// Columns of different lengths, too many rows for the library…
    Shape(String),
}

pub type Result<T, E = Error> = std::result::Result<T, E>;

impl fmt::Display for Error {
    fn fmt(&self, f: &mut fmt::Formatter<'_>) -> fmt::Result {
        match self {
            Error::Molap(message) => f.write_str(message),
            Error::Nul(s) => write!(f, "a string passed to MOLAP contains a NUL byte: {s:?}"),
            Error::Shape(message) => f.write_str(message),
        }
    }
}

impl std::error::Error for Error {}

/// The last error of MOLAP on this thread.
pub(crate) fn last_error() -> Error {
    // SAFETY: the message is owned by the library and valid until the next error on this thread; it is copied at once.
    let message = unsafe {
        let p = molap_sys::molap_last_error();
        if p.is_null() {
            "unknown error of MOLAP".to_string()
        } else {
            CStr::from_ptr(p).to_string_lossy().into_owned()
        }
    };
    Error::Molap(message)
}

/// A status of the C library (0, or -1 on error) as a result.
pub(crate) fn check(status: i32) -> Result<()> {
    if status < 0 { Err(last_error()) } else { Ok(()) }
}

pub(crate) fn c_string(s: &str) -> Result<CString> {
    CString::new(s).map_err(|_| Error::Nul(s.to_string()))
}

/// The C strings of `names` and the array of their pointers (valid while the first is alive).
pub(crate) struct CStrings {
    _owned: Vec<CString>,
    pointers: Vec<*const c_char>,
}

impl CStrings {
    pub(crate) fn new<I, S>(names: I) -> Result<Self>
    where
        I: IntoIterator<Item = S>,
        S: AsRef<str>,
    {
        let owned = names.into_iter().map(|s| c_string(s.as_ref())).collect::<Result<Vec<_>>>()?;
        let pointers = owned.iter().map(|s| s.as_ptr()).collect();
        Ok(CStrings { _owned: owned, pointers })
    }

    pub(crate) fn ptr(&self) -> *const *const c_char {
        if self.pointers.is_empty() { std::ptr::null() } else { self.pointers.as_ptr() }
    }

    pub(crate) fn len(&self) -> i32 {
        self.pointers.len() as i32
    }
}

/// The string at `p` (malloc'ed by the library), released; `None` if `p` is NULL.
///
/// # Safety
/// `p` is NULL or a NUL-terminated string returned by the library, not released yet.
pub(crate) unsafe fn take_string(p: *mut c_char) -> Option<String> {
    if p.is_null() {
        return None;
    }
    // SAFETY: see above; released once, here.
    unsafe {
        let s = CStr::from_ptr(p).to_string_lossy().into_owned();
        molap_sys::molap_string_free(p);
        Some(s)
    }
}
