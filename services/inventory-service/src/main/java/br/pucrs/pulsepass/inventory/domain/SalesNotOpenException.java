package br.pucrs.pulsepass.inventory.domain;

public class SalesNotOpenException extends RuntimeException {
  public SalesNotOpenException() {
    super("As vendas para este evento ainda não foram abertas.");
  }

  public String tipo() {
    return "VENDAS_NAO_ABERTAS";
  }
}
