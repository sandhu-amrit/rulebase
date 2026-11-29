package odmkit.author;

import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import odmkit.core.files.Decoded;

/**
 * A rule file as text, with what is needed to write it back byte for byte: its encoding, its byte
 * order mark and its line ending. A file whose bytes don't come back exactly from its own text is
 * refused, because odmkit could not then promise that only the edited range changes.
 */
public record TextFile(String text, Charset charset, byte[] bom, String eol) {

  public static final class EncodingError extends RuntimeException {
    private static final long serialVersionUID = 1L;

    EncodingError(String message) {
      super(message);
    }
  }

  public static TextFile read(byte[] bytes, String path) {
    Decoded d = Decoded.of(bytes);
    if (d.lossy()) throw new EncodingError(path + " is neither valid UTF-8 nor declares its encoding; odmkit won't write it");
    Charset charset =
        switch (d.encoding()) {
          case "utf-8" -> StandardCharsets.UTF_8;
          case "utf-16le" -> StandardCharsets.UTF_16LE;
          case "utf-16be" -> StandardCharsets.UTF_16BE;
          case "windows-1252", "iso-8859-1", "iso8859-1", "latin1", "l1", "us-ascii", "ascii", "cp1252" -> Charset.forName("windows-1252");
          default -> Charset.forName(d.encoding());
        };
    byte[] bom = new byte[0];
    if (bytes.length >= 3 && (bytes[0] & 0xff) == 0xef && (bytes[1] & 0xff) == 0xbb && (bytes[2] & 0xff) == 0xbf) bom = Arrays.copyOf(bytes, 3);
    else if (bytes.length >= 2 && ((bytes[0] & 0xff) == 0xff && (bytes[1] & 0xff) == 0xfe || (bytes[0] & 0xff) == 0xfe && (bytes[1] & 0xff) == 0xff))
      bom = Arrays.copyOf(bytes, 2);
    TextFile f = new TextFile(d.text(), charset, bom, eolOf(d.text()));
    if (!Arrays.equals(f.encode(f.text), bytes))
      throw new EncodingError(path + " does not read back to the same bytes in " + d.encoding() + "; odmkit won't write it");
    return f;
  }

  /** The line ending the file uses most; LF for a file with none. */
  static String eolOf(String text) {
    int crlf = 0;
    int lf = 0;
    for (int i = 0; i < text.length(); i++)
      if (text.charAt(i) == '\n') {
        if (i > 0 && text.charAt(i - 1) == '\r') crlf++;
        else lf++;
      }
    return crlf > lf ? "\r\n" : "\n";
  }

  /** The new text as bytes in the file's own encoding. A character the encoding can't hold is refused. */
  public byte[] encode(String newText) {
    if (!charset.newEncoder().canEncode(newText))
      throw new EncodingError("the new text has characters that " + charset.name() + " cannot hold");
    byte[] body = newText.getBytes(charset);
    byte[] out = Arrays.copyOf(bom, bom.length + body.length);
    System.arraycopy(body, 0, out, bom.length, body.length);
    return out;
  }

  /** Text with its line breaks turned into the file's own. */
  public String lines(String s) {
    return s.replace("\r\n", "\n").replace("\r", "\n").replace("\n", eol);
  }
}
