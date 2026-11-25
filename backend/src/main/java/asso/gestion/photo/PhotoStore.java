package asso.gestion.photo;

import java.io.InputStream;
import java.io.OutputStream;
import java.time.Instant;
import java.util.List;

/**
 * Stockage des fichiers de la galerie. Les dossiers sont relatifs au dossier des photos (ex.
 * {@code ["2026-2027", "Fête des fleurs"]}) : une réalisation ne lit ni n'écrit jamais ailleurs.
 * Toute erreur sort en {@link PhotoStoreException}.
 */
public interface PhotoStore {

    /** Vignette du fil (environ 400 px) ou vue de la visionneuse (environ 1 600 px), en JPEG. */
    enum ThumbSize { SMALL, LARGE }

    record Stored(String itemId, String name, long size) {}

    /** Fichier trouvé par la relecture ; {@code folders} : dossiers qui le contiennent, depuis le dossier des photos. */
    record Found(String itemId, String name, long size, List<String> folders, String modifiedBy, Instant modifiedAt) {}

    boolean enabled();

    /** Dépose un fichier ; les dossiers sont créés au besoin, un nom déjà pris est renommé par le stockage. */
    Stored put(List<String> folders, String fileName, String contentType, InputStream content, long size);

    /** Remplace le contenu d'un fichier (le stockage en garde la version précédente). */
    Stored replace(String itemId, String contentType, InputStream content, long size);

    /** Déplace un fichier ; rend son nom, changé par le stockage si le dossier de destination en a déjà un du même nom. */
    String move(String itemId, List<String> folders);

    /** Renomme un fichier (son extension suit son contenu après une retouche) ; rend le nom obtenu, un nom déjà pris étant renommé. */
    String rename(String itemId, String fileName);

    /** Supprime un fichier ; un fichier déjà absent n'est pas une erreur. */
    void delete(String itemId);

    /** Le fichier existe encore (vrai aussi s'il a été déplacé dans un autre dossier). */
    boolean exists(String itemId);

    void thumbnail(String itemId, ThumbSize size, OutputStream out);

    default void content(String itemId, OutputStream out) {
        content(itemId, 0, null, out);
    }

    /** Octets {@code from} à {@code to} compris du fichier ({@code to} absent : jusqu'à la fin), pour la lecture d'une vidéo. */
    void content(String itemId, long from, Long to, OutputStream out);

    /** Fichiers présents sous le dossier des photos, {@code max} au plus. */
    List<Found> scan(int max);
}
