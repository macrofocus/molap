#!/usr/bin/env bash
# Copyright (c) 2026 Macrofocus GmbH
# Author: Luc Girardin <luc.girardin@macrofocus.com>
# SPDX-License-Identifier: Apache-2.0

# A private PostgreSQL server for the db-benchmark (benchmark/db-benchmark/README.md): the binaries of PG_BIN
# (by default those of Postgres.app's version 19 where it is installed, else those `pg_config --bindir` names, as on a
# Linux with the packages of PostgreSQL), its data in build/db-benchmark/pgdata, on port 5499 (PG_PORT), so that no
# other server (such as one on 5432) is touched.
#
#   benchmark/db-benchmark/postgres/pg.sh init|start|stop|status|psql
#
# Settings for an analytical workload held in memory on a machine of 128 GB and 20 cores: big shared buffers and work
# memory, parallel query on up to 16 workers per query; the rest PostgreSQL's defaults (JIT on). The cluster is
# initialised with the C locale, so that text compares bytewise, as in the data frame libraries.
set -euo pipefail
here="$(cd "$(dirname "$0")" && pwd)"
root="$(cd "$here/../../.." && pwd)"
if [[ -z "${PG_BIN:-}" ]]; then
  PG_BIN=/Applications/Postgres.app/Contents/Versions/19/bin
  [[ ! -x "$PG_BIN/pg_ctl" ]] && command -v pg_config > /dev/null && PG_BIN="$(pg_config --bindir)"
fi
PG_PORT="${PG_PORT:-5499}"
PGDATA="${PGDATA_DIR:-$root/build/db-benchmark/pgdata}"
[[ "$PG_PORT" == 5432 ]] && { echo "pg.sh: refusing port 5432 (another server's)"; exit 1; }

case "${1:-}" in
  init)
    [[ -d "$PGDATA" ]] && { echo "pg.sh: $PGDATA exists"; exit 0; }
    "$PG_BIN/initdb" -D "$PGDATA" -U postgres --auth=trust --locale=C --encoding=UTF8 >/dev/null
    cat >> "$PGDATA/postgresql.conf" <<CONF
# db-benchmark (benchmark/db-benchmark/postgres/pg.sh)
port = $PG_PORT
listen_addresses = 'localhost'
unix_socket_directories = '$PGDATA'
shared_buffers = 16GB
work_mem = 2GB
maintenance_work_mem = 4GB
effective_cache_size = 64GB
max_worker_processes = 24
max_parallel_workers = 20
max_parallel_workers_per_gather = 16
max_parallel_maintenance_workers = 8
synchronous_commit = off
max_wal_size = 16GB
CONF
    echo "pg.sh: initialised $PGDATA (port $PG_PORT)"
    ;;
  start)
    if "$PG_BIN/pg_ctl" -D "$PGDATA" status >/dev/null 2>&1; then
      echo "pg.sh: already running on port $PG_PORT"
    else
      "$PG_BIN/pg_ctl" -D "$PGDATA" -l "$PGDATA/server.log" -w start >/dev/null
      echo "pg.sh: started on port $PG_PORT"
    fi
    ;;
  stop)
    "$PG_BIN/pg_ctl" -D "$PGDATA" -m fast -w stop >/dev/null 2>&1 && echo "pg.sh: stopped" || echo "pg.sh: not running"
    ;;
  status)
    "$PG_BIN/pg_ctl" -D "$PGDATA" status
    ;;
  psql)
    shift
    exec "$PG_BIN/psql" -h localhost -p "$PG_PORT" -U postgres "$@"
    ;;
  *)
    echo "usage: pg.sh init|start|stop|status|psql"; exit 2
    ;;
esac
