package com.softstream.mcp.axelor;

import org.springaicommunity.mcp.annotation.McpMeta;

/** Identité de l'utilisateur, transmise par l'agent dans _meta (jamais fournie par le LLM). */
public record UserCtx(long userId, String jsessionId, String csrf) {

  public static UserCtx from(McpMeta meta) {
    Object uid = meta.get("userId");
    Object sid = meta.get("jsessionId");
    Object csrf = meta.get("csrf");
    if (uid == null || sid == null) {
      throw new IllegalStateException("Contexte utilisateur absent");
    }
    long id = uid instanceof Number n ? n.longValue() : Long.parseLong(uid.toString());
    return new UserCtx(id, sid.toString(), csrf == null ? "" : csrf.toString());
  }
}
