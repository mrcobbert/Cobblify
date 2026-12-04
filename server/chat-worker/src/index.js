// Glue only: the Hub Durable Object class around src/hub.js, and the Worker entry around
// src/router.js. Everything testable lives in those modules.

import { DurableObject } from "cloudflare:workers";
import { HubCore, SqlStore, parseOwners } from "./hub.js";
import { route, createRouterState } from "./router.js";
import { lookupProfile } from "./auth.js";

const DEFAULT_MOJANG_API_URL = "https://api.mojang.com";

export class Hub extends DurableObject {
  constructor(ctx, env) {
    super(ctx, env);
    this.core = new HubCore({
      sockets: () => ctx.getWebSockets(),
      store: new SqlStore(ctx.storage.sql),
      owners: () => parseOwners(env.OWNER_UUIDS),
      lookupProfile: (name) => lookupProfile({ base: env.MOJANG_API_URL || DEFAULT_MOJANG_API_URL, name }),
    });
  }

  async fetch(request) {
    return this.core.handleUpgrade(request, {
      newPair: () => {
        const pair = new WebSocketPair();
        return [pair[0], pair[1]];
      },
      accept: (ws) => this.ctx.acceptWebSocket(ws),
      switching: (client) => new Response(null, { status: 101, webSocket: client }),
    });
  }

  /** RPC from /auth/finish; `name` is the name Mojang signed for `uuid` (a banned player's row takes it). */
  async isBanned(uuid, name) {
    return this.core.isBanned(uuid, name);
  }

  async webSocketMessage(ws, message) {
    await this.core.message(ws, message);
  }

  async webSocketClose(ws, code) {
    this.core.closed(ws);
    // Complete the closing handshake. 1005/1006 are reserved and cannot be sent.
    try {
      ws.close(code >= 1000 && code <= 4999 && code !== 1005 && code !== 1006 ? code : 1000, "closed");
    } catch {
      // already closed
    }
  }

  async webSocketError(ws) {
    this.core.closed(ws);
  }
}

const state = createRouterState();

export default {
  fetch(request, env) {
    return route(request, env, state);
  },
};
