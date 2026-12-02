package br.pucrs.pulsepass.ticket.adapter.in;

import br.pucrs.pulsepass.ticket.application.TicketService;
import br.pucrs.pulsepass.ticket.application.TicketService.PdfResult;
import br.pucrs.pulsepass.ticket.application.TicketService.TicketNotFoundException;
import br.pucrs.pulsepass.ticket.application.TicketService.TicketSummary;
import br.pucrs.pulsepass.ticket.application.TicketService.ValidationResult;
import br.pucrs.pulsepass.ticket.domain.InvalidTicketTokenException;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/tickets")
public class TicketController {
  public record ValidateRequest(String token) {}

  private final TicketService service;

  public TicketController(TicketService service) {
    this.service = service;
  }

  @GetMapping
  @PreAuthorize("hasRole('CLIENTE')")
  public List<TicketSummary> list(@AuthenticationPrincipal Jwt jwt) {
    return service.listForUser(UUID.fromString(jwt.getSubject()));
  }

  @GetMapping("/{id}/pdf")
  @PreAuthorize("hasRole('CLIENTE')")
  public ResponseEntity<?> downloadPdf(@PathVariable UUID id, @AuthenticationPrincipal Jwt jwt) {
    PdfResult result = service.getPdfForOwner(id, UUID.fromString(jwt.getSubject()));
    if (result instanceof PdfResult.Ready ready) {
      return ResponseEntity.ok()
          .contentType(MediaType.APPLICATION_PDF)
          .header(HttpHeaders.CONTENT_DISPOSITION, "inline; filename=\"ingresso-" + id + ".pdf\"")
          .body(ready.content());
    }
    var problem =
        ProblemDetail.forStatusAndDetail(
            HttpStatus.CONFLICT, "PDF do ingresso ainda está sendo gerado.");
    return ResponseEntity.status(HttpStatus.CONFLICT)
        .header(HttpHeaders.RETRY_AFTER, "2")
        .contentType(MediaType.APPLICATION_PROBLEM_JSON)
        .body(problem);
  }

  @PostMapping("/validate")
  @PreAuthorize("hasRole('OPERADOR')")
  public ResponseEntity<Map<String, Object>> validate(@RequestBody ValidateRequest request) {
    ValidationResult result = service.validate(request == null ? null : request.token());
    if (result instanceof ValidationResult.Valid v) {
      var body = new LinkedHashMap<String, Object>();
      body.put("valido", true);
      body.put("ingressoId", v.ingressoId());
      body.put("evento", v.evento());
      body.put("setor", v.setor());
      body.put("fileira", v.fileira());
      body.put("numero", v.numero());
      return ResponseEntity.ok(body);
    }
    var used = (ValidationResult.AlreadyUsed) result;
    var body = new LinkedHashMap<String, Object>();
    body.put("valido", false);
    body.put("motivo", "JA_UTILIZADO");
    body.put("utilizadoEm", used.utilizadoEm());
    return ResponseEntity.status(HttpStatus.CONFLICT).body(body);
  }

  @ExceptionHandler(InvalidTicketTokenException.class)
  public ResponseEntity<ProblemDetail> invalidToken(InvalidTicketTokenException ex) {
    var problem =
        ProblemDetail.forStatusAndDetail(HttpStatus.UNPROCESSABLE_ENTITY, ex.getMessage());
    return ResponseEntity.status(HttpStatus.UNPROCESSABLE_ENTITY)
        .contentType(MediaType.APPLICATION_PROBLEM_JSON)
        .body(problem);
  }

  @ExceptionHandler(TicketNotFoundException.class)
  public ResponseEntity<ProblemDetail> notFound(TicketNotFoundException ex) {
    var problem = ProblemDetail.forStatusAndDetail(HttpStatus.NOT_FOUND, ex.getMessage());
    return ResponseEntity.status(HttpStatus.NOT_FOUND)
        .contentType(MediaType.APPLICATION_PROBLEM_JSON)
        .body(problem);
  }
}
