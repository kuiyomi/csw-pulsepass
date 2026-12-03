package br.pucrs.pulsepass.ticket.adapter.out;

import static org.junit.jupiter.api.Assertions.*;

import br.pucrs.pulsepass.ticket.domain.Ticket;
import com.google.zxing.BinaryBitmap;
import com.google.zxing.MultiFormatReader;
import com.google.zxing.client.j2se.BufferedImageLuminanceSource;
import com.google.zxing.common.HybridBinarizer;
import java.awt.image.BufferedImage;
import java.time.Instant;
import java.time.format.DateTimeFormatter;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.openpdf.text.pdf.PRStream;
import org.openpdf.text.pdf.PdfName;
import org.openpdf.text.pdf.PdfObject;
import org.openpdf.text.pdf.PdfReader;
import org.openpdf.text.pdf.parser.PdfTextExtractor;

class OpenPdfTicketGeneratorTest {
  @Test
  void generatesReadablePdfWithTicketDetailsTimestampAndDecodableQrToken() throws Exception {
    Ticket ticket =
        Ticket.issue(
            UUID.randomUUID(),
            UUID.randomUUID(),
            UUID.randomUUID(),
            UUID.randomUUID(),
            "Rock in PUCRS",
            Instant.parse("2026-12-20T21:00:00Z"),
            "Estadio Beira-Rio",
            "Pista Premium",
            "B",
            42,
            "ana@pulsepass.test",
            Instant.parse("2026-12-02T20:15:30.123Z"),
            "unit-test-secret-key-2026");

    byte[] pdfBytes = new OpenPdfTicketGenerator().generate(ticket);
    assertTrue(pdfBytes.length > 500);

    try (PdfReader reader = new PdfReader(pdfBytes)) {
      assertEquals(1, reader.getNumberOfPages());
      String text = new PdfTextExtractor(reader).getTextFromPage(1);
      assertTrue(text.contains("Rock in PUCRS"), "PDF deve conter o nome do evento");
      assertTrue(text.contains("Estadio Beira-Rio"), "PDF deve conter o local");
      assertTrue(text.contains("Pista Premium"), "PDF deve conter o setor");
      assertTrue(text.contains("Fileira B"), "PDF deve conter a fileira");
      assertTrue(text.contains("42"), "PDF deve conter o número do assento");
      assertTrue(text.contains("ana@pulsepass.test"), "PDF deve conter o titular");
      assertTrue(text.contains(ticket.shortCode()), "PDF deve conter o código curto");
      assertTrue(
          text.contains(DateTimeFormatter.ISO_INSTANT.format(ticket.emitidoEm())),
          "PDF deve conter o carimbo de tempo da emissão em UTC ISO");

      String decodedQr = decodeFirstImageQr(reader);
      assertEquals(ticket.token(), decodedQr);
    }
  }

  static String decodeFirstImageQr(PdfReader reader) throws Exception {
    for (int i = 1; i < reader.getXrefSize(); i++) {
      PdfObject obj = reader.getPdfObject(i);
      if (!(obj instanceof PRStream stream)) {
        continue;
      }
      if (!PdfName.IMAGE.equals(stream.getAsName(PdfName.SUBTYPE))) {
        continue;
      }
      int width = stream.getAsNumber(PdfName.WIDTH).intValue();
      int height = stream.getAsNumber(PdfName.HEIGHT).intValue();
      byte[] raw = PdfReader.getStreamBytes(stream);
      BufferedImage img = toGrayscaleImage(width, height, raw);
      var bitmap = new BinaryBitmap(new HybridBinarizer(new BufferedImageLuminanceSource(img)));
      return new MultiFormatReader().decode(bitmap).getText();
    }
    throw new AssertionError("Nenhuma imagem de QR Code encontrada no PDF");
  }

  private static BufferedImage toGrayscaleImage(int width, int height, byte[] raw) {
    BufferedImage img = new BufferedImage(width, height, BufferedImage.TYPE_INT_RGB);
    int bpp = raw.length / (width * height);
    if (bpp == 0) {
      // 1-bit packed monochrome image
      int rowBytes = (width + 7) / 8;
      for (int y = 0; y < height; y++) {
        for (int x = 0; x < width; x++) {
          int b = raw[y * rowBytes + (x / 8)] & 0xFF;
          boolean white = ((b >> (7 - (x % 8))) & 1) == 1;
          img.setRGB(x, y, white ? 0xFFFFFF : 0x000000);
        }
      }
      return img;
    }
    for (int y = 0; y < height; y++) {
      for (int x = 0; x < width; x++) {
        int idx = (y * width + x) * bpp;
        int r = raw[idx] & 0xFF;
        int g = bpp >= 3 ? raw[idx + 1] & 0xFF : r;
        int b = bpp >= 3 ? raw[idx + 2] & 0xFF : r;
        img.setRGB(x, y, (r << 16) | (g << 8) | b);
      }
    }
    return img;
  }
}
