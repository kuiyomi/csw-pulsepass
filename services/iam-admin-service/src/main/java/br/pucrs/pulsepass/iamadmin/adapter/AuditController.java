package br.pucrs.pulsepass.iamadmin.adapter;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.*;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

@RestController
@RequestMapping("/audit")
public class AuditController {
  private final JdbcTemplate db;

  public AuditController(JdbcTemplate db) {
    this.db = db;
  }

  @GetMapping
  @PreAuthorize("hasRole('ADMIN')")
  public Map<String, Object> list(
      @RequestParam(required = false) UUID ator,
      @RequestParam(required = false) String acao,
      @RequestParam(required = false) Instant de,
      @RequestParam(required = false) Instant ate,
      @RequestParam(defaultValue = "0") int page,
      @RequestParam(defaultValue = "20") int size) {
    if (page < 0 || size < 1 || size > 100) {
      throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Paginação inválida.");
    }
    var where = new StringBuilder(" WHERE 1=1");
    var params = new ArrayList<Object>();
    if (ator != null) {
      where.append(" AND actor = ?");
      params.add(ator);
    }
    if (acao != null && !acao.isBlank()) {
      where.append(" AND action = ?");
      params.add(acao.strip());
    }
    if (de != null) {
      where.append(" AND occurred_at >= ?");
      params.add(Timestamp.from(de));
    }
    if (ate != null) {
      where.append(" AND occurred_at <= ?");
      params.add(Timestamp.from(ate));
    }

    Long total =
        db.queryForObject(
            "SELECT count(*) FROM organizer_audit" + where, Long.class, params.toArray());

    var queryParams = new ArrayList<Object>(params);
    queryParams.add(size);
    queryParams.add((long) page * size);
    var items =
        db.queryForList(
            """
            SELECT request_id AS id, actor AS ator, action AS acao,
                   request_id AS alvo, occurred_at AS instante, reason AS motivo
            FROM organizer_audit
            """
                + where
                + " ORDER BY occurred_at DESC, request_id LIMIT ? OFFSET ?",
            queryParams.toArray());
    return Map.of("itens", items, "pagina", page, "total", total == null ? 0L : total);
  }
}
