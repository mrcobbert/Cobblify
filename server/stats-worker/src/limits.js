/**
 * Per-address limits. Every player's build carries the same token, so the token cannot tell one caller
 * from another; the address Cloudflare reports can. The bindings are optional (wrangler.owner.toml):
 * a Worker deployed without them has no limits.
 */

/**
 * The caller's address as a limit key. One IPv6 connection owns many addresses, up to a whole /48 for some
 * homes and servers, so only that part counts.
 */
export function clientKey(request) {
  const ip = request.headers.get("CF-Connecting-IP") || "";
  if (!ip.includes(":")) return ip;
  const [head, tail] = ip.toLowerCase().split("::");
  const left = head ? head.split(":") : [];
  const right = tail ? tail.split(":") : [];
  const gap = tail === undefined ? 0 : Math.max(0, 8 - left.length - right.length);
  return [...left, ...Array(gap).fill("0"), ...right].slice(0, 3).join(":");
}

/** True when this caller has used up `limiter`. A missing or failing limiter never blocks anyone. */
export async function overLimit(limiter, client) {
  if (!limiter || !client) return false;
  try {
    return !(await limiter.limit({ key: client })).success;
  } catch (_) {
    return false;
  }
}
