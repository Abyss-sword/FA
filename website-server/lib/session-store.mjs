/** Single-process bounded store. All removal paths erase sensitive fields, including live references. */
export class SessionStore extends Map {
  constructor({ capacity = 500, idleMs = 30 * 60 * 1000, now = Date.now } = {}) {
    super(); this.capacity = capacity; this.idleMs = idleMs; this.now = now;
  }
  get(id) {
    const session = super.get(id);
    if (!session) return undefined;
    const now = this.now();
    if (session.closed || session.expiresAt <= now || session.lastSeenAt + this.idleMs <= now) {
      this.delete(id); return undefined;
    }
    session.lastSeenAt = now;
    return session;
  }
  set(id, session) {
    this.sweep();
    if (!this.has(id) && this.size >= this.capacity) {
      let oldest;
      for (const [key, value] of this) if (!oldest || value.lastSeenAt < oldest[1].lastSeenAt) oldest = [key, value];
      if (oldest) this.delete(oldest[0]);
    }
    return super.set(id, session);
  }
  delete(id) {
    const session = super.get(id);
    if (session) {
      session.closed = true;
      if (session.tokens) for (const key of Object.keys(session.tokens)) session.tokens[key] = null;
      session.claims = null; session.idClaims = null; session.deviceKey = null;
      session.sid = null;
    }
    return super.delete(id);
  }
  clear() { for (const key of this.keys()) this.delete(key); }
  sweep() {
    const now = this.now();
    for (const [id, session] of this) {
      if (session.expiresAt <= now || session.lastSeenAt + this.idleMs <= now) this.delete(id);
    }
  }
}

/** Called only after JWT signature/issuer checks. Never replace a session's original identity. */
export function assertRefreshIdentity(session, idClaims, accessClaims) {
  if (session.closed || !session.claims || idClaims.sub !== session.claims.sub ||
      accessClaims.sub !== session.claims.sub || !accessClaims.sid ||
      accessClaims.sid !== session.sid || idClaims.sid && idClaims.sid !== session.sid) {
    throw new Error('refresh_identity_changed');
  }
}
