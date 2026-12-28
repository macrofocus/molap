Security Policy
===============

## Reporting a vulnerability

Please do not open a public issue. Report it privately, in one of two ways:

- on GitHub, with [Report a vulnerability](https://github.com/macrofocus/molap/security/advisories/new), which only you
  and the maintainers can read;
- by email to [info@macrofocus.com](mailto:info@macrofocus.com), with "MOLAP security" in the subject.

Tell us the version and module of MOLAP, the target (JVM, JavaScript, WebAssembly, native) or the language of the
binding, what an attacker can do, and how to reproduce it: the file, the query or a few lines of code.

We confirm that we received the report, tell you whether we can reproduce it, and agree with you on when to publish it.
When the fix is released, we publish a security advisory that names you, unless you prefer otherwise. MOLAP is
maintained by a small team: if you have no answer after a week, please write again.

If the flaw is in a library that MOLAP uses, such as Apache POI or a JDBC driver, report it to that project. Tell us too
if MOLAP makes it worse or has to be updated. Flaws in the geometry library, KTS, go to
[its own repository](https://github.com/macrofocus/kts/security).

## Supported versions

Security fixes go into the latest release only. There are no fixes for older versions, so an update may bring other
changes too: [Versions and compatibility](README.md#versions-and-compatibility) says which releases may break the API.

## What counts as a vulnerability

Examples of what to report privately:

- reading a file makes MOLAP open another file or a network connection that the file names, or run code;
- an expression, or a query over frames (`SqlContext`), reaches files, the network or code;
- `JdbcDrivers` keeps a downloaded driver whose checksum is not the one in its manifest, the list of the drivers, or
  accepts a signed manifest whose signature is wrong;
- a password appears in a log or a message where MOLAP should have left it out;
- a file or a query corrupts memory through the C library or a binding;
- a published package is not the one we built.

A wrong result, or an exception on a malformed file, is an ordinary bug: please open an
[issue](https://github.com/macrofocus/molap/issues). So is a crash, or excessive use of memory or time, on a crafted file
or query, unless you think that publishing it would put users at risk. If in doubt, report it privately.

## What your application has to do

**Files from people you do not trust.** MOLAP sets no general limit on memory, time or nesting, and a small compressed
file can become a very large frame. Limit the size of the files, and read them in a process whose memory and time are
limited. Malformed files can throw exceptions of many types.

**URLs.** MOLAP opens the URLs it is given, `http:` included, and follows redirects. A server that takes URLs from its
users has to check them first, and to block its access to internal addresses, as an accepted URL can redirect there.

**Databases.** The text of a query runs as it is, with the rights of the connection.

- Pass values as parameters, never by pasting them into the text.
- For queries written by others, use a database user who can only read what they may see. `SqlChecks` is a backstop, not
  a protection. DuckDB and SQLite have no users, and a query runs with the rights of your application: do not run the
  queries of others on them.
- `SslMode.Required` encrypts the connection but does not check the certificate of the server. `SslMode.Verified` does.
  Both work for PostgreSQL, MySQL, MariaDB, SQL Server and the databases that use their drivers. For any other database
  they are ignored: set the options of its driver instead.
- `JdbcDrivers.register` and `JdbcDrivers.addFiles` trust what they are given, and a driver runs with all the rights of
  your application. Keep the folder of the drivers writable by its user alone.
- Do not write a password into a JDBC URL: the URL may appear in error messages.

**The C library.** It cannot check the pointers, lengths and handles it is given. A wrong length, or a handle used after it
was freed, can corrupt memory.
