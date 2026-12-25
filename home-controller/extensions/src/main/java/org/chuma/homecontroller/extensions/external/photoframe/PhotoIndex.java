package org.chuma.homecontroller.extensions.external.photoframe;

import java.io.BufferedReader;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;

/**
 * Finds the original of a photo in the index written by photoFrame.py: one line per photo, dayKey TAB time TAB
 * path, sorted by the day key.
 */
public class PhotoIndex {
    public static final String FILE = "index";
    private static final int ID_BYTES = 6;

    private PhotoIndex() {
    }

    /**
     * @return the path of the original, or null when the day has no photo of the id or there is no index
     */
    public static Path find(Path index, String dayKey, String photoId) throws IOException {
        String prefix = dayKey + '\t';
        // one char per byte: the path keeps its bytes, whatever their encoding
        try (BufferedReader reader = Files.newBufferedReader(index, StandardCharsets.ISO_8859_1)) {
            boolean inDay = false;
            String line;
            while ((line = reader.readLine()) != null) {
                if (!line.startsWith(prefix)) {
                    if (inDay) {
                        break;
                    }
                    continue;
                }
                inDay = true;
                int pathStart = line.indexOf('\t', prefix.length()) + 1;
                if (pathStart == 0) {
                    continue;
                }
                byte[] path = line.substring(pathStart).getBytes(StandardCharsets.ISO_8859_1);
                if (photoId.equals(photoId(path))) {
                    return Path.of(new String(path, StandardCharsets.UTF_8));
                }
            }
        } catch (NoSuchFileException e) {
            return null;
        }
        return null;
    }

    /** The id photoFrame.py gives a photo: the start of the SHA-1 of its path. */
    public static String photoId(byte[] path) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-1").digest(path), 0, ID_BYTES);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
