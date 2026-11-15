#!/bin/bash
set -e

PRIMARY_HOST="postgres-primary"
PRIMARY_PORT="5432"

if [ ! -f "$PGDATA/PG_VERSION" ]; then
  echo ">>> Initializing replica from primary via pg_basebackup"
  rm -rf "$PGDATA"/*
  until pg_basebackup -h "$PRIMARY_HOST" -p "$PRIMARY_PORT" \
        -U replicator -D "$PGDATA" -Fp -Xs -P -R; do
    echo ">>> pg_basebackup failed, retrying in 2s..."
    sleep 2
  done
  chmod 700 "$PGDATA"
  echo ">>> pg_basebackup complete"
else
  echo ">>> PGDATA already populated, skipping basebackup"
fi

# Ensure the standby signal exists (basebackup -R usually writes it, belt and braces)
touch "$PGDATA/standby.signal"

chown -R postgres:postgres "$PGDATA"
exec gosu postgres postgres -c hot_standby=on
