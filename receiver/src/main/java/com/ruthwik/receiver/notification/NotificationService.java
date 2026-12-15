package com.ruthwik.receiver.notification;

import com.fasterxml.jackson.databind.JsonNode;
import com.ruthwik.common.CanonicalJson;
import java.util.Map;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class NotificationService {
  private final NamedParameterJdbcTemplate jdbc;

  public NotificationService(NamedParameterJdbcTemplate jdbc) {
    this.jdbc = jdbc;
  }

  public enum Outcome {
    CREATED,
    DUPLICATE,
    CONFLICT
  }

  @Transactional
  public Outcome accept(String key, JsonNode payload) {
    CanonicalJson.validateKey(key);
    String normalized = CanonicalJson.payload(payload);
    var p = Map.of("key", key, "payload", normalized, "hash", CanonicalJson.hash(normalized));
    var inserted =
        jdbc.queryForList(
            """
   INSERT INTO receiver.notification_inbox(idempotency_key,payload_hash,payload)
   VALUES(:key,:hash,CAST(:payload AS jsonb)) ON CONFLICT(idempotency_key) DO NOTHING RETURNING idempotency_key
   """,
            p,
            String.class);
    Outcome outcome;
    if (!inserted.isEmpty()) outcome = Outcome.CREATED;
    else
      outcome =
          p.get("hash")
                  .equals(
                      jdbc.queryForObject(
                          "SELECT payload_hash FROM receiver.notification_inbox WHERE idempotency_key=:key",
                          p,
                          String.class))
              ? Outcome.DUPLICATE
              : Outcome.CONFLICT;
    jdbc.update(
        "INSERT INTO receiver.delivery_events(idempotency_key,outcome) VALUES(:key,:outcome)",
        Map.of("key", key, "outcome", outcome.name()));
    return outcome;
  }

  @Transactional
  public void auditFailure(String key, String outcome) {
    jdbc.update(
        "INSERT INTO receiver.delivery_events(idempotency_key,outcome) VALUES(:key,:outcome)",
        Map.of("key", key, "outcome", outcome));
  }
}
