"""Bounded transactional PostgreSQL store for closed Alpha staging.

A single versioned JSONB state row deliberately serializes mutations.
This is not the final multi-tenant relational schema.
"""
import copy
import os
from contextlib import contextmanager
from threading import RLock, local

from fastapi import HTTPException

def connect(dsn):
    import psycopg
    options={"connect_timeout":10}
    if os.getenv("DEPLOY_TARGET")=="render":
        options.update(sslmode="verify-full",sslrootcert="/etc/ssl/certs/ca-certificates.crt",channel_binding="require")
    return psycopg.connect(dsn,**options)

class State:
    def __init__(self, maps):
        self.maps = maps
        self.mutex = RLock()
        self.thread = local()

    @contextmanager
    def locked(self):
        with self.mutex:
            dsn = os.getenv("DATABASE_URL")
            if not dsn or getattr(self.thread, "active", False):
                yield
                return
            import psycopg
            from psycopg.types.json import Jsonb
            old = {k:copy.deepcopy(v) for k,v in self.maps.items()}
            pending = None
            try:
                with connect(dsn) as conn:
                    conn.execute("CREATE TABLE IF NOT EXISTS alpha_state (id INTEGER PRIMARY KEY CHECK (id=1), payload JSONB NOT NULL)")
                    conn.execute("INSERT INTO alpha_state VALUES (1, '{}') ON CONFLICT DO NOTHING")
                    payload = conn.execute("SELECT payload FROM alpha_state WHERE id=1 FOR UPDATE").fetchone()[0]
                    for name, mapping in self.maps.items():
                        mapping.clear()
                        mapping.update(copy.deepcopy(payload.get(name, {})))
                    self.thread.active = True
                    try:
                        yield
                    except HTTPException as exc:
                        # Preserve counters and safety escalations on expected rejection.
                        pending = exc
                    finally:
                        self.thread.active = False
                    updated = {name:dict(mapping) for name,mapping in self.maps.items()}
                    if updated != payload:
                        conn.execute("UPDATE alpha_state SET payload=%s WHERE id=1",(Jsonb(updated),))
            finally:
                for name,mapping in self.maps.items():
                    mapping.clear()
                    mapping.update(old[name])
            if pending is not None:
                raise pending

def reserve_ai(dsn, day, daily, monthly):
    import psycopg
    with connect(dsn) as conn:
        conn.execute("SELECT pg_advisory_xact_lock(22505001)")
        conn.execute("CREATE TABLE IF NOT EXISTS ai_calls (day TEXT PRIMARY KEY, n INTEGER NOT NULL CHECK(n>=0))")
        used=conn.execute("SELECT COALESCE(SUM(n),0) FROM ai_calls WHERE day=%s",(day,)).fetchone()[0]
        month=conn.execute("SELECT COALESCE(SUM(n),0) FROM ai_calls WHERE day LIKE %s",(day[:7]+"%",)).fetchone()[0]
        if used>=daily or month>=monthly:
            return False
        conn.execute("INSERT INTO ai_calls VALUES (%s,1) ON CONFLICT(day) DO UPDATE SET n=ai_calls.n+1",(day,))
        return True
