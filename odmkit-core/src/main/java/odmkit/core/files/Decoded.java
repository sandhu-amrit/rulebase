package odmkit.core.files;

import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.Charset;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** File bytes decoded to text: BOM first, then the XML declaration's encoding, then UTF-8, then windows-1252. */
public record Decoded(String text, String encoding, boolean lossy) {
  private static final Pattern DECLARED =
      Pattern.compile("<\\?xml[^>]*encoding=[\"']([\\w.-]+)[\"']", Pattern.CASE_INSENSITIVE);
  private static final Charset WINDOWS_1252 = Charset.forName("windows-1252");

  public static Decoded of(byte[] bytes) {
    if (bytes.length >= 3 && (bytes[0] & 0xff) == 0xef && (bytes[1] & 0xff) == 0xbb && (bytes[2] & 0xff) == 0xbf)
      return new Decoded(new String(bytes, 3, bytes.length - 3, StandardCharsets.UTF_8), "utf-8", false);
    if (bytes.length >= 2 && (bytes[0] & 0xff) == 0xff && (bytes[1] & 0xff) == 0xfe)
      return new Decoded(new String(bytes, 2, bytes.length - 2, StandardCharsets.UTF_16LE), "utf-16le", false);
    if (bytes.length >= 2 && (bytes[0] & 0xff) == 0xfe && (bytes[1] & 0xff) == 0xff)
      return new Decoded(new String(bytes, 2, bytes.length - 2, StandardCharsets.UTF_16BE), "utf-16be", false);
    String head = new String(bytes, 0, Math.min(200, bytes.length), StandardCharsets.ISO_8859_1);
    Matcher m = DECLARED.matcher(head);
    String declared = m.find() ? m.group(1).toLowerCase(Locale.ROOT) : null;
    if (declared != null && !declared.equals("utf-8") && !declared.equals("utf8")) {
      Charset charset = whatwg(declared);
      if (charset != null) return new Decoded(new String(bytes, charset), declared, false);
    }
    try {
      String text =
          StandardCharsets.UTF_8
              .newDecoder()
              .onMalformedInput(CodingErrorAction.REPORT)
              .onUnmappableCharacter(CodingErrorAction.REPORT)
              .decode(ByteBuffer.wrap(bytes))
              .toString();
      return new Decoded(text, "utf-8", false);
    } catch (CharacterCodingException e) {
      return new Decoded(new String(bytes, WINDOWS_1252), "windows-1252", declared == null);
    }
  }

  /** The WHATWG encoding standard (what TextDecoder follows) maps the Latin-1 labels to windows-1252. */
  private static Charset whatwg(String label) {
    switch (label) {
      case "iso-8859-1":
      case "iso8859-1":
      case "latin1":
      case "l1":
      case "us-ascii":
      case "ascii":
      case "cp1252":
      case "windows-1252":
        return WINDOWS_1252;
      default:
        try {
          return Charset.forName(label);
        } catch (RuntimeException e) {
          return null;
        }
    }
  }
}
