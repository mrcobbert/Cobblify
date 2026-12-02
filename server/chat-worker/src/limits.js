// Rate limits. Buckets are plain JSON so they live in the WebSocket attachment and survive
// hibernation.

export const BUCKETS = Object.freeze({
  party: Object.freeze({ cap: 8, perSec: 4 }),
  global: Object.freeze({ cap: 5, perSec: 0.5 }),
  other: Object.freeze({ cap: 10, perSec: 2 }),
});

// More than maxErrors rate errors inside windowMs closes the socket (1008).
export const FLOOD = Object.freeze({ maxErrors: 20, windowMs: 10_000 });

export function freshBuckets(now) {
  return {
    party: { tokens: BUCKETS.party.cap, at: now },
    global: { tokens: BUCKETS.global.cap, at: now },
    other: { tokens: BUCKETS.other.cap, at: now },
  };
}

// Refills are summed from fractional steps, so allow for float rounding at the 1-token edge.
const EPSILON = 1e-9;

/** Refills by elapsed time, then takes one token. Mutates the bucket; true when a token was taken. */
export function take(bucket, spec, now) {
  const elapsed = now - bucket.at;
  if (elapsed > 0) {
    bucket.tokens = Math.min(spec.cap, bucket.tokens + (elapsed / 1000) * spec.perSec);
    bucket.at = now;
  }
  if (bucket.tokens >= 1 - EPSILON) {
    bucket.tokens = Math.max(0, bucket.tokens - 1);
    return true;
  }
  return false;
}

/** Records one rate error. Returns the pruned list and whether this error makes a flood. */
export function noteRateError(list, now) {
  const recent = (Array.isArray(list) ? list : []).filter((t) => now - t < FLOOD.windowMs);
  recent.push(now);
  const flood = recent.length > FLOOD.maxErrors;
  return { list: recent.slice(-(FLOOD.maxErrors + 1)), flood };
}

/**
 * Best-effort, per-isolate limit on WebSocket upgrades per UUID (Amendment 17). Across isolates a
 * ticket holder can still cost one Worker and one DO request per attempt until banned.
 */
export function createUpgradeLimiter({ max = 6, windowMs = 60_000, maxKeys = 10_000 } = {}) {
  const seen = new Map(); // uuid -> recent upgrade times
  return {
    allow(uuid, now) {
      const recent = (seen.get(uuid) ?? []).filter((t) => now - t < windowMs);
      if (recent.length >= max) {
        seen.set(uuid, recent);
        return false;
      }
      recent.push(now);
      seen.delete(uuid); // re-insert so Map order tracks recency
      seen.set(uuid, recent);
      while (seen.size > maxKeys) seen.delete(seen.keys().next().value);
      return true;
    },
    size: () => seen.size,
  };
}
