package asso.gestion.accounting;

import java.util.List;

/**
 * Dossier où l'application range, chaque semaine, le classeur complet de la comptabilité
 * ({@link WeeklyExportService}) : un seul dossier, dont une réalisation ne sort jamais. Toute erreur du stockage sort
 * en {@link ExportArchiveException}, dont le message est une phrase écrite pour les administrateurs.
 */
public interface ExportArchive {

    /** Fichier du dossier. */
    record Stored(String id, String name) {}

    /** Le classeur peut être déposé (stockage configuré). */
    boolean enabled();

    /** Chemin du dossier depuis la racine de la bibliothèque, tel qu'il est montré aux administrateurs. */
    String folder();

    /** Nom de la bibliothèque qui contient le dossier. */
    String library();

    /** Dépose un fichier ; le dossier est créé au besoin, un fichier du même nom est remplacé. */
    void put(String fileName, byte[] content);

    /** Fichiers du dossier, sans ses sous-dossiers ; aucun tant qu'il n'existe pas. */
    List<Stored> files();

    /** Retire un fichier obtenu par {@link #files()}. */
    void delete(Stored file);
}
