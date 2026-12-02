package br.pucrs.pulsepass.ticket.adapter.out;

import br.pucrs.pulsepass.ticket.application.TicketPdfGenerator;
import br.pucrs.pulsepass.ticket.domain.Ticket;
import com.google.zxing.BarcodeFormat;
import com.google.zxing.EncodeHintType;
import com.google.zxing.WriterException;
import com.google.zxing.client.j2se.MatrixToImageWriter;
import com.google.zxing.common.BitMatrix;
import com.google.zxing.qrcode.QRCodeWriter;
import com.google.zxing.qrcode.decoder.ErrorCorrectionLevel;
import java.awt.Color;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.Map;
import javax.imageio.ImageIO;
import org.openpdf.text.Document;
import org.openpdf.text.DocumentException;
import org.openpdf.text.Element;
import org.openpdf.text.Font;
import org.openpdf.text.FontFactory;
import org.openpdf.text.Image;
import org.openpdf.text.PageSize;
import org.openpdf.text.Paragraph;
import org.openpdf.text.Phrase;
import org.openpdf.text.pdf.PdfPCell;
import org.openpdf.text.pdf.PdfPTable;
import org.openpdf.text.pdf.PdfWriter;
import org.springframework.stereotype.Component;

/** Gerador de PDF do ingresso usando OpenPDF e ZXing para o QR Code do token assinado. */
@Component
public class OpenPdfTicketGenerator implements TicketPdfGenerator {
  private static final DateTimeFormatter EVENT_TIME_FORMAT =
      DateTimeFormatter.ofPattern("dd/MM/yyyy HH:mm 'UTC'").withZone(ZoneOffset.UTC);

  @Override
  public byte[] generate(Ticket ticket) {
    try (var out = new ByteArrayOutputStream()) {
      Document doc = new Document(PageSize.A4, 36, 36, 36, 36);
      PdfWriter.getInstance(doc, out);
      doc.open();

      Font brandFont = FontFactory.getFont(FontFactory.HELVETICA_BOLD, 12, new Color(91, 33, 182));
      Font titleFont = FontFactory.getFont(FontFactory.HELVETICA_BOLD, 20, new Color(17, 24, 39));
      Font labelFont = FontFactory.getFont(FontFactory.HELVETICA_BOLD, 10, new Color(75, 85, 99));
      Font valueFont = FontFactory.getFont(FontFactory.HELVETICA, 12, new Color(17, 24, 39));
      Font monoFont = FontFactory.getFont(FontFactory.COURIER, 9, new Color(55, 65, 81));

      Paragraph brand = new Paragraph("PULSEPASS • INGRESSO DIGITAL", brandFont);
      brand.setSpacingAfter(6);
      doc.add(brand);

      String evento = nonBlank(ticket.eventoNome(), "Evento PulsePass");
      Paragraph eventTitle = new Paragraph(evento, titleFont);
      eventTitle.setSpacingAfter(14);
      doc.add(eventTitle);

      PdfPTable card = new PdfPTable(new float[] {2.2f, 1.3f});
      card.setWidthPercentage(100);

      PdfPCell detailsCell = new PdfPCell();
      detailsCell.setPadding(14);
      detailsCell.setBorderColor(new Color(209, 213, 219));

      addField(
          detailsCell,
          "Data e Hora",
          ticket.dataHora() == null ? "-" : EVENT_TIME_FORMAT.format(ticket.dataHora()),
          labelFont,
          valueFont);
      addField(detailsCell, "Local", nonBlank(ticket.localEvento(), "-"), labelFont, valueFont);
      addField(detailsCell, "Setor", nonBlank(ticket.setorNome(), "-"), labelFont, valueFont);
      addField(
          detailsCell,
          "Assento",
          "Fileira "
              + nonBlank(ticket.fileira(), "-")
              + "  |  Numero "
              + (ticket.numero() == null ? "-" : ticket.numero()),
          labelFont,
          valueFont);
      addField(detailsCell, "Titular", nonBlank(ticket.titularEmail(), "-"), labelFont, valueFont);
      addField(detailsCell, "Codigo curto", ticket.shortCode(), labelFont, valueFont);
      addField(
          detailsCell,
          "Emissao (UTC)",
          DateTimeFormatter.ISO_INSTANT.format(ticket.emitidoEm()),
          labelFont,
          monoFont);

      PdfPCell qrCell = new PdfPCell();
      qrCell.setPadding(14);
      qrCell.setHorizontalAlignment(Element.ALIGN_CENTER);
      qrCell.setVerticalAlignment(Element.ALIGN_MIDDLE);
      qrCell.setBorderColor(new Color(209, 213, 219));

      Image qrImage = Image.getInstance(renderQrPng(ticket.token(), 200));
      qrImage.scaleToFit(155, 155);
      qrImage.setAlignment(Element.ALIGN_CENTER);
      qrCell.addElement(qrImage);

      Paragraph qrCaption =
          new Paragraph("Apresente este QR Code na entrada\n" + ticket.shortCode(), labelFont);
      qrCaption.setAlignment(Element.ALIGN_CENTER);
      qrCaption.setSpacingBefore(8);
      qrCell.addElement(qrCaption);

      card.addCell(detailsCell);
      card.addCell(qrCell);
      doc.add(card);

      doc.close();
      return out.toByteArray();
    } catch (DocumentException | IOException | WriterException ex) {
      throw new IllegalStateException("Falha ao gerar PDF do ingresso " + ticket.id(), ex);
    }
  }

  private static void addField(
      PdfPCell cell, String label, String value, Font labelFont, Font valueFont) {
    Paragraph p = new Paragraph();
    p.setSpacingAfter(7);
    p.add(new Phrase(label + "\n", labelFont));
    p.add(new Phrase(value, valueFont));
    cell.addElement(p);
  }

  private static byte[] renderQrPng(String content, int size) throws WriterException, IOException {
    var hints =
        Map.of(EncodeHintType.ERROR_CORRECTION, ErrorCorrectionLevel.M, EncodeHintType.MARGIN, 1);
    BitMatrix matrix = new QRCodeWriter().encode(content, BarcodeFormat.QR_CODE, size, size, hints);
    var buffered = MatrixToImageWriter.toBufferedImage(matrix);
    try (var pngOut = new ByteArrayOutputStream()) {
      ImageIO.write(buffered, "PNG", pngOut);
      return pngOut.toByteArray();
    }
  }

  private static String nonBlank(String value, String fallback) {
    return value == null || value.isBlank() ? fallback : value;
  }
}
