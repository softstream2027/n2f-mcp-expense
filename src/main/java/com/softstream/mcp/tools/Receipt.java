package com.softstream.mcp.tools;

import java.util.Base64;

/** Validation d'un justificatif : taille, type reel (signature), nom. Sans dependance. */
public record Receipt(String fileName, String contentType, byte[] bytes) {

  static final int MAX_BYTES = 10 * 1024 * 1024;

  public static Receipt of(String fileName, String base64) {
    if (fileName == null || fileName.isBlank() || base64 == null || base64.isBlank()) {
      throw new IllegalArgumentException("fileName et contentBase64 sont obligatoires.");
    }
    if (base64.length() > MAX_BYTES / 3 * 4 + 8) {
      throw new IllegalArgumentException("Justificatif trop volumineux (10 Mo maximum).");
    }
    byte[] bytes = Base64.getDecoder().decode(base64.strip());
    if (bytes.length > MAX_BYTES) {
      throw new IllegalArgumentException("Justificatif trop volumineux (10 Mo maximum).");
    }
    String safeName = fileName.replaceAll("[\\\\/\\p{Cntrl}]", "_");
    return new Receipt(safeName, detect(bytes), bytes);
  }

  private static String detect(byte[] b) {
    if (starts(b, 0x25, 0x50, 0x44, 0x46)) return "application/pdf";
    if (starts(b, 0xFF, 0xD8, 0xFF)) return "image/jpeg";
    if (starts(b, 0x89, 0x50, 0x4E, 0x47)) return "image/png";
    throw new IllegalArgumentException("Type refuse : seuls PDF, JPEG et PNG sont acceptes.");
  }

  private static boolean starts(byte[] data, int... signature) {
    if (data.length < signature.length) return false;
    for (int i = 0; i < signature.length; i++) {
      if ((data[i] & 0xFF) != signature[i]) return false;
    }
    return true;
  }
}
