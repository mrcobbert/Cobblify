/** Backend issue codes for Prism's target, and the lookup of a target by kind. */

export const ISSUE = {
  MISSING_LAUNCHER: "missing_launcher",
  PRISM_NEW_SETUP: "prism_new_setup",
  SETUP_ERROR: "setup_error",
};

export function targetOf(status, kind) {
  return (status.targets ?? []).find((t) => t.kind === kind) ?? null;
}
