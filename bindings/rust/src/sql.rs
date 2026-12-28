// Copyright (c) 2026 Macrofocus GmbH
// Author: Luc Girardin <luc.girardin@macrofocus.com>
// SPDX-License-Identifier: Apache-2.0

//! SQL over frames: [`DataFrame::sql`](crate::DataFrame::sql) for one frame, [`SqlContext`] for several.

use crate::error::{Result, c_string, check, last_error, take_string};
use crate::frame::DataFrame;
use molap_sys as sys;
use std::fmt;
use std::ptr::NonNull;

/// Frames registered under names, to be queried together in SQL: `SELECT` with joins, `WHERE`, `GROUP BY`, `HAVING`,
/// `ORDER BY`, `LIMIT`/`OFFSET`, `UNION`/`EXCEPT`/`INTERSECT`, subqueries in `FROM` and `WITH`.
///
/// The context keeps the frames registered alive: a frame may be dropped after registering it. The context is released
/// when dropped.
///
/// ```
/// use molap::{SqlContext, df};
///
/// let sales = df!("city" => ["Zurich", "Bern", "Zurich"], "units" => [3, 4, 5])?;
/// let mut sql = SqlContext::new()?;
/// sql.register("sales", &sales)?;
/// let units = sql.execute("SELECT city, SUM(units) AS units FROM sales GROUP BY city ORDER BY city")?;
/// assert_eq!(units.column_i64("units")?, [Some(4), Some(8)]);
/// # Ok::<(), molap::Error>(())
/// ```
pub struct SqlContext {
    raw: NonNull<sys::molap_context>,
}

// SAFETY: the context is a Kotlin/Native object of the library, which may be used from any thread (its memory model
// shares objects between threads; its errors are thread-local). It is not Sync: molap.h promises concurrent reading
// for frames only, so a context is used from one thread at a time.
unsafe impl Send for SqlContext {}

impl Drop for SqlContext {
    fn drop(&mut self) {
        // SAFETY: the handle is ours and released once.
        unsafe { sys::molap_context_free(self.raw.as_ptr()) }
    }
}

impl SqlContext {
    /// An empty context.
    pub fn new() -> Result<SqlContext> {
        // SAFETY: the handle returned (NULL on failure) is owned by the result.
        NonNull::new(unsafe { sys::molap_context_new() }).map(|raw| SqlContext { raw }).ok_or_else(last_error)
    }

    /// Registers [frame] as the table [name] (in place of a frame of that name); calls chain:
    /// `sql.register("sales", &sales)?.register("cities", &cities)?`.
    pub fn register(&mut self, name: &str, frame: &DataFrame) -> Result<&mut Self> {
        let name = c_string(name)?;
        // SAFETY: valid handles and C string; the context keeps its own reference to the frame.
        check(unsafe { sys::molap_context_register(self.raw.as_ptr(), name.as_ptr(), frame.raw()) })?;
        Ok(self)
    }

    /// Removes the table [name]: `true` if there was one.
    pub fn unregister(&mut self, name: &str) -> Result<bool> {
        let name = c_string(name)?;
        // SAFETY: a valid handle and C string.
        let status = unsafe { sys::molap_context_unregister(self.raw.as_ptr(), name.as_ptr()) };
        check(status)?;
        Ok(status == 1)
    }

    /// The names of the tables, in the order they were registered.
    pub fn tables(&self) -> Result<Vec<String>> {
        // SAFETY: a valid handle; the string returned is ours.
        let names = unsafe { take_string(sys::molap_context_tables(self.raw.as_ptr())) }.ok_or_else(last_error)?;
        Ok(if names.is_empty() { Vec::new() } else { names.split('\n').map(str::to_string).collect() })
    }

    /// The result of the SQL [query] over the tables registered. An invalid or unsupported query is an
    /// [`Error::Molap`](crate::Error::Molap) whose message says why and where in the query.
    pub fn execute(&self, query: &str) -> Result<DataFrame> {
        let query = c_string(query)?;
        // SAFETY: a valid handle and C string; the frame returned is owned by the result.
        unsafe { DataFrame::from_raw(sys::molap_context_execute(self.raw.as_ptr(), query.as_ptr())) }
    }

    /// The handle, for the C API (still owned by this context).
    pub fn raw(&self) -> *mut sys::molap_context {
        self.raw.as_ptr()
    }
}

impl fmt::Debug for SqlContext {
    fn fmt(&self, f: &mut fmt::Formatter<'_>) -> fmt::Result {
        f.debug_struct("SqlContext").field("tables", &self.tables().unwrap_or_default()).finish()
    }
}

impl DataFrame {
    /// The result of the SQL [query] over this frame, the table `self`:
    /// `sales.sql("SELECT city, SUM(units) AS units FROM self GROUP BY city")`. An invalid or unsupported query is an
    /// [`Error::Molap`](crate::Error::Molap) whose message says why and where in the query.
    pub fn sql(&self, query: &str) -> Result<DataFrame> {
        let query = c_string(query)?;
        // SAFETY: a valid handle and C string; the frame returned is owned by the result.
        unsafe { DataFrame::from_raw(sys::molap_sql(self.raw(), query.as_ptr())) }
    }
}
